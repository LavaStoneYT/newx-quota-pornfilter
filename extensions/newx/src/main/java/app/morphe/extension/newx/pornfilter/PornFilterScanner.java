package app.morphe.extension.newx.pornfilter;

import android.graphics.Bitmap;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Asynchronous scanning pipeline for the porn-trigger filter. Scans run as items load, on a
 * small bounded executor (concurrency cap of two), each network call using short timeouts.
 * Media verdicts are cached per URL, post verdicts are the maximum over their components, and
 * failures back off with a persisted attempt counter so unscannable posts stay hidden (fail
 * closed) while retries remain possible.
 */
final class PornFilterScanner {

    private static final String TAG = "NewXPornFilterScanner";
    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_IMAGE_BYTES = 5 << 20;
    private static final int MAX_VIDEO_BYTES = 8 << 20;
    private static final int IMAGE_MAX_DIMENSION = 768;
    private static final int IMAGE_JPEG_QUALITY = 70;

    private static final Object LOCK = new Object();
    private static volatile PornFilterScanner instance;

    private final ExecutorService executor =
            Executors.newFixedThreadPool(2, new ThreadFactory() {
                private final AtomicInteger counter = new AtomicInteger();

                @Override
                public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "newx-pornfilter-scan-"
                            + counter.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }
            });
    private final Set<String> queued = new HashSet<>();

    static PornFilterScanner shared() {
        PornFilterScanner local = instance;
        if (local != null) return local;
        synchronized (LOCK) {
            if (instance == null) instance = new PornFilterScanner();
            return instance;
        }
    }

    private PornFilterScanner() {
    }

    static final class ScanInput {
        final String postId;
        final String text;
        final List<PornFilterMediaCollector.MediaRef> media;

        ScanInput(String postId, String text, List<PornFilterMediaCollector.MediaRef> media) {
            this.postId = postId;
            this.text = text;
            this.media = media;
        }
    }

    void enqueue(ScanInput input) {
        if (input == null || input.postId == null) return;
        PornFilterVerdictStore verdicts = PornFilterVerdictStore.shared();
        if (verdicts.postVerdict(input.postId) != null) return;
        if (!verdicts.scanAllowed(input.postId, MAX_ATTEMPTS)) return;
        boolean hasContent = (input.text != null && !input.text.trim().isEmpty())
                || (input.media != null && !input.media.isEmpty());
        if (!hasContent) {
            // Nothing to scan; treat as clean so placeholders do not stick forever.
            verdicts.putPostVerdict(input.postId, 0d);
            return;
        }
        synchronized (LOCK) {
            if (!queued.add(input.postId)) return;
        }
        executor.submit(() -> {
            try {
                scan(input);
            } catch (Throwable error) {
                Log.e(TAG, "scan crashed", error);
            } finally {
                synchronized (LOCK) {
                    queued.remove(input.postId);
                }
            }
        });
    }

    private void scan(ScanInput input) {
        PornFilterVerdictStore verdicts = PornFilterVerdictStore.shared();
        PornFilterSettings settings = PornFilterSettings.current();
        AtomicReference<Double> overall = new AtomicReference<>(0d);
        boolean anyComponent = false;
        boolean anyFailure = false;

        String text = input.text == null ? "" : input.text.trim();
        if (!text.isEmpty()) {
            anyComponent = true;
            Double pYes = scanText(settings, text);
            if (pYes == null) {
                anyFailure = true;
            } else {
                overall.set(Math.max(overall.get(), pYes));
            }
        }

        if (input.media != null) {
            for (PornFilterMediaCollector.MediaRef ref : input.media) {
                anyComponent = true;
                Double cached = verdicts.mediaVerdict(ref.url);
                if (cached != null) {
                    overall.set(Math.max(overall.get(), cached));
                    continue;
                }
                Double pYes = scanMedia(settings, text, ref);
                if (pYes == null) {
                    anyFailure = true;
                    continue;
                }
                verdicts.putMediaVerdict(ref.url, pYes);
                overall.set(Math.max(overall.get(), pYes));
            }
        }

        if (!anyComponent) {
            verdicts.putPostVerdict(input.postId, 0d);
            return;
        }
        if (anyFailure) {
            // Fail closed: no verdict is recorded, the post stays hidden, and a bounded retry
            // with backoff remains possible.
            verdicts.recordScanFailure(input.postId);
            Log.w(TAG, "scan failed for post " + input.postId + "; staying hidden");
            return;
        }
        verdicts.clearScanFailures(input.postId);
        verdicts.putPostVerdict(input.postId, overall.get());
    }

    /** Text component: gemini-decision-1 primary, clef fallback. */
    private Double scanText(PornFilterSettings settings, String text) {
        List<PornFilterHttp.Block> blocks = new ArrayList<>();
        blocks.add(PornFilterHttp.Block.text(contextFor(text)));
        if (settings.geminiUsable()) {
            Double pYes = PornFilterHttp.geminiDecide(settings.geminiKey(), blocks);
            if (pYes != null) return pYes;
        }
        if (settings.clefUsable()) {
            return PornFilterHttp.clefDecide(
                    settings.cloudflareAccount(),
                    settings.cloudflareToken(),
                    "@cf/cloudflare/clef",
                    blocks);
        }
        return null;
    }

    /** Image or video component: clef-omni for video/GIF, gemini-then-clef for images. */
    private Double scanMedia(PornFilterSettings settings, String text, PornFilterMediaCollector.MediaRef ref) {
        boolean videoLike = ref.videoLike && isVideoMime(ref.contentTypeHint);
        if (videoLike) {
            if (!settings.clefUsable()) {
                Log.w(TAG, "video media requires the Cloudflare clef-omni configuration");
                return null;
            }
            byte[] bytes = PornFilterHttp.download(ref.url, MAX_VIDEO_BYTES);
            if (bytes == null) return null;
            String mime = ref.contentTypeHint != null && ref.contentTypeHint.contains("/")
                    ? ref.contentTypeHint
                    : "video/mp4";
            return PornFilterHttp.clefDecide(
                    settings.cloudflareAccount(),
                    settings.cloudflareToken(),
                    "@cf/cloudflare/clef-omni",
                    blocksFor(text, bytes, mime));
        }
        byte[] bytes = PornFilterHttp.download(ref.url, MAX_IMAGE_BYTES);
        if (bytes == null) return null;
        if (settings.geminiUsable()) {
            byte[] normalized = downscale(bytes);
            Double pYes = PornFilterHttp.geminiDecide(
                    settings.geminiKey(),
                    blocksFor(text, normalized, "image/jpeg"));
            if (pYes != null) return pYes;
        }
        if (settings.clefUsable()) {
            return PornFilterHttp.clefDecide(
                    settings.cloudflareAccount(),
                    settings.cloudflareToken(),
                    "@cf/cloudflare/clef",
                    blocksFor(text, downscale(bytes), "image/jpeg"));
        }
        return null;
    }

    private static boolean isVideoMime(String hint) {
        if (hint == null) return false;
        String mime = hint.toLowerCase();
        return mime.contains("mp4") || mime.contains("webm") || mime.contains("video");
    }

    private static List<PornFilterHttp.Block> blocksFor(String text, byte[] data, String mime) {
        List<PornFilterHttp.Block> blocks = new ArrayList<>();
        if (text != null && !text.isEmpty()) {
            blocks.add(PornFilterHttp.Block.text(contextFor(text)));
        }
        blocks.add(mime.startsWith("video")
                ? PornFilterHttp.Block.video(data, mime)
                : PornFilterHttp.Block.image(data, mime));
        return blocks;
    }

    private static String contextFor(String text) {
        return "X post text: " + text;
    }

    /** Downscales image bytes to bounded dimensions and re-encodes as JPEG. */
    private static byte[] downscale(byte[] source) {
        try {
            Bitmap bitmap = android.graphics.BitmapFactory.decodeByteArray(source, 0, source.length);
            if (bitmap == null) return source;
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            int max = Math.max(width, height);
            if (max <= IMAGE_MAX_DIMENSION) {
                java.io.ByteArrayOutputStream jpeg = new java.io.ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, jpeg);
                return jpeg.toByteArray();
            }
            float scale = IMAGE_MAX_DIMENSION / (float) max;
            Bitmap scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    Math.max(1, Math.round(width * scale)),
                    Math.max(1, Math.round(height * scale)),
                    true);
            java.io.ByteArrayOutputStream jpeg = new java.io.ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, jpeg);
            return jpeg.toByteArray();
        } catch (Throwable error) {
            Log.e(TAG, "image downscale failed", error);
            return source;
        }
    }

}
