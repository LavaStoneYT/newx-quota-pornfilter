package app.morphe.extension.newx.pornfilter;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.newx.timeline.NewXTimelineGates;

/**
 * Collects the scannable components of a timeline post: the post text, the text of the
 * reposted/quoted canonical post, and every media entity's URL (image URL, or GIF/video
 * variant URLs, preferring MP4 variants). Uses only the patch-time resolved bridges; when a
 * bridge is inert (patch not applied) the corresponding component is simply missing.
 */
final class PornFilterMediaCollector {

    private static final String TAG = "NewXPornFilterMedia";

    private PornFilterMediaCollector() {
    }

    /** Everything collected from one timeline post for scanning. */
    static final class Collected {
        final List<MediaRef> media = new ArrayList<>();
        String quotedText;

        boolean hasContent() {
            return quotedText != null && !quotedText.trim().isEmpty() || !media.isEmpty();
        }
    }

    static Collected collect(Object postItem) {
        Collected collected = new Collected();
        collectFrom(postItem, collected);
        return collected;
    }

    private static void collectFrom(Object postItem, Collected collected) {
        try {
            Object mediaList = PornFilterModelBridges.getPostMediaList(postItem);
            if (mediaList instanceof Iterable<?> entities) {
                for (Object media : entities) {
                    collectMedia(media, collected.media);
                }
            } else if (mediaList != null) {
                collectMedia(mediaList, collected.media);
            }
            Object repostedCanonical = PornFilterModelBridges.getRepostedCanonical(postItem);
            if (repostedCanonical != null) {
                Object media = PornFilterModelBridges.getCanonicalMedia(repostedCanonical);
                if (media instanceof Iterable<?> entities) {
                    for (Object entity : entities) {
                        collectMedia(entity, collected.media);
                    }
                } else if (media != null) {
                    collectMedia(media, collected.media);
                }
                String quotedText = PornFilterModelBridges.getCanonicalText(repostedCanonical);
                if (quotedText != null && !quotedText.trim().isEmpty()) {
                    collected.quotedText = quotedText;
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "media collection failed", error);
        }
    }

    private static void collectMedia(Object media, List<MediaRef> refs) {
        if (media == null) return;
        try {
            if (PornFilterModelBridges.isImageMedia(media)) {
                String url = PornFilterModelBridges.getImageUrl(media);
                if (url != null && !url.isEmpty()) refs.add(MediaRef.image(url));
                return;
            }
            if (PornFilterModelBridges.isGifMedia(media)) {
                Object variants = PornFilterModelBridges.getGifVariants(media);
                addVariants(variants, refs, true);
                return;
            }
            if (PornFilterModelBridges.isVideoMedia(media)) {
                Object variants = PornFilterModelBridges.getVideoVariants(media);
                addVariants(variants, refs, false);
            }
        } catch (Throwable error) {
            Log.e(TAG, "media entity collection failed", error);
        }
    }

    private static void addVariants(Object variants, List<MediaRef> refs, boolean gif) {
        if (!(variants instanceof Iterable<?> list)) return;
        MediaRef mp4 = null;
        MediaRef fallback = null;
        for (Object variant : list) {
            if (variant == null) continue;
            String url = PornFilterModelBridges.getVariantUrl(variant);
            if (url == null || url.isEmpty()) continue;
            String contentType = PornFilterModelBridges.getVariantContentType(variant);
            MediaRef ref = gif
                    ? MediaRef.gifVariant(url, contentType)
                    : MediaRef.video(url, contentType);
            if (contentType != null && contentType.toLowerCase().contains("mp4")) {
                if (mp4 == null) mp4 = ref;
            } else if (fallback == null) {
                fallback = ref;
            }
        }
        // MP4 variants are scanned as video; otherwise the first variant is scanned as an
        // image/animated GIF (limitation: raw GIF fallbacks are scanned as images).
        MediaRef chosen = mp4 != null ? mp4 : fallback;
        if (chosen != null && !refs.contains(chosen)) {
            refs.add(chosen);
        }
    }

    /** One scannable media attachment. */
    static final class MediaRef {
        final String url;
        final String contentTypeHint;
        final boolean videoLike;

        private MediaRef(String url, String contentTypeHint, boolean videoLike) {
            this.url = url;
            this.contentTypeHint = contentTypeHint;
            this.videoLike = videoLike;
        }

        static MediaRef image(String url) {
            return new MediaRef(url, "image/jpeg", false);
        }

        static MediaRef gifVariant(String url, String contentType) {
            boolean mp4 = contentType != null && contentType.toLowerCase().contains("mp4");
            return new MediaRef(url, contentType, mp4);
        }

        static MediaRef video(String url, String contentType) {
            return new MediaRef(url, contentType, true);
        }
    }
}
