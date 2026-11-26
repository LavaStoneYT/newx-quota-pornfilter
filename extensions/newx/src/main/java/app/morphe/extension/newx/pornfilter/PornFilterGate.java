package app.morphe.extension.newx.pornfilter;

import android.util.Log;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.timeline.NewXTimelineGates;

/**
 * Porn-trigger filter gate. Applies per-post verdicts from the persistent verdict store before
 * display: posts whose P(yes) is at or above the configured threshold, posts that have not been
 * scanned yet, and posts whose scan keeps failing are hidden behind X's native blurred-media
 * interstitial ("Hidden by filter" placeholder, no preview, no autoplay). X's own "View" action on
 * that interstitial reveals the post for the current surface.
 *
 * <p>Scanning happens asynchronously as items load (see {@link PornFilterScanner}); clean
 * verdicts unhide the post on the next timeline pass. The raw P(yes) is cached persistently per
 * post and per media URL, so threshold changes never trigger rescans.
 */
public final class PornFilterGate {

    static final String ENABLED_KEY = "newx.content.porn_filter.enabled";
    static final String THRESHOLD_KEY = "newx.content.porn_filter.threshold";

    private static final String TAG = "NewXPornFilter";
    private static final Object LOCK = new Object();
    private static final AtomicReference<Set<String>> HIDDEN_IDS = new AtomicReference<>(Collections.emptySet());
    private static volatile long lastConfiguredCheck;
    private static volatile boolean lastConfigured;

    private PornFilterGate() {
    }

    public static boolean isConfigured() {
        long now = System.currentTimeMillis();
        if (now - lastConfiguredCheck < 2_000) return lastConfigured;
        lastConfiguredCheck = now;
        boolean configured = computeConfigured();
        lastConfigured = configured;
        return configured;
    }

    private static boolean computeConfigured() {
        try {
            if (!SettingsRegistry.isRegistered(ENABLED_KEY)) return false;
            if (!SettingsRegistry.getBooleanOrDefault(ENABLED_KEY, false)) return false;
            PornFilterSettings settings = PornFilterSettings.current();
            return settings.geminiUsable() || settings.clefUsable();
        } catch (Throwable error) {
            Log.e(TAG, "failed to read porn filter configuration", error);
            return false;
        }
    }

    /** Applies verdicts to every post reachable in the filtered items tree. */
    public static Object apply(Object filteredItems) {
        if (!(filteredItems instanceof Iterable<?> iterable)) return filteredItems;
        Set<String> hidden = new HashSet<>();
        PornFilterSettings settings = PornFilterSettings.current();
        double threshold = settings.threshold();
        PornFilterVerdictStore verdicts = PornFilterVerdictStore.shared();
        PornFilterScanner scanner = PornFilterScanner.shared();

        NewXTimelineGates.forEachPost(iterable, post -> {
            try {
                String id = NewXTimelineGates.postIdString(post);
                if (id == null) return;
                Double pYes = verdicts.postVerdict(id);
                if (pYes != null && pYes < threshold) {
                    return; // scanned and clean
                }
                // Hidden: verdict at/above threshold, or not yet scanned (fail closed).
                hidden.add(id);
                gatePost(post);
                if (pYes == null) {
                    scanner.enqueue(new PornFilterScanner.ScanInput(
                            id,
                            NewXTimelineGates.modelPostText(post),
                            PornFilterMediaCollector.collect(post)));
                }
            } catch (Throwable error) {
                Log.e(TAG, "failed to gate post", error);
            }
        });

        synchronized (LOCK) {
            HIDDEN_IDS.set(hidden);
        }
        return filteredItems;
    }

    /** Whether the given post id is currently hidden by this gate (used by the quota counter). */
    public static boolean isIdHidden(String id) {
        return id != null && HIDDEN_IDS.get().contains(id);
    }

    private static void gatePost(Object postItem) {
        Object contextual = PornFilterModelBridges.getContextualPost(postItem);
        if (contextual == null) return;
        Object interstitial = PornFilterModelBridges.createBlurInterstitial();
        if (interstitial == null) return;
        PornFilterModelBridges.setPostInterstitial(contextual, interstitial);
    }
}
