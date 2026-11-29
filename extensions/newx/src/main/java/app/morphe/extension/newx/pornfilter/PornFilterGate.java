package app.morphe.extension.newx.pornfilter;

import android.util.Log;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.timeline.NewXTimelineGates;

/**
 * Porn-trigger filter gate. Applies per-post verdicts to every post reachable in the
 * filtered items tree before display:
 *
 * <ul>
 *   <li>Posts whose text (including the quoted/reposted post's text) carries an
 *       unambiguous local trigger ({@link PornFilterLocalRules}) are hidden instantly and
 *       deterministically, without any network call.</li>
 *   <li>Posts whose cached P(yes) is at or above the configured threshold are hidden.</li>
 *   <li>Posts that have not been scanned yet, and posts whose scan keeps failing, are hidden
 *       (fail closed) while an asynchronous scan runs.</li>
 * </ul>
 *
 * <p>Hidden posts get X's native blurred-media interstitial ("Hidden by filter" placeholder,
 * no preview, no autoplay); X's own "View" action on the interstitial reveals the post for the
 * current surface. Only interstitials this gate set are ever cleared again — a clean verdict
 * unblurs a post on the next timeline pass, while X's own sensitive-media gating is left
 * untouched. Scanning runs asynchronously as items load (see {@link PornFilterScanner}); the
 * raw max-question P(yes) is cached persistently per post and per media URL, so threshold
 * changes never trigger rescans.
 */
public final class PornFilterGate {

    static final String ENABLED_KEY = "newx.content.porn_filter.enabled";
    static final String THRESHOLD_KEY = "newx.content.porn_filter.threshold";

    private static final String TAG = "NewXPornFilter";
    private static final Object LOCK = new Object();
    private static final Set<String> HIDDEN_IDS = new HashSet<>();
    /** Post ids whose interstitial this gate set (and may therefore clear again). */
    private static final Set<String> GATED_BY_US = ConcurrentHashMap.newKeySet();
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
                String text = NewXTimelineGates.modelPostText(post);
                PornFilterMediaCollector.Collected collected =
                        PornFilterMediaCollector.collect(post);
                String combinedText = combinedText(text, collected.quotedText);
                boolean localTrigger = PornFilterLocalRules.hasTrigger(combinedText);

                Double pYes = verdicts.postVerdict(id);
                if (!localTrigger && pYes != null && pYes < threshold) {
                    ungatePost(post, id);
                    return; // scanned and clean
                }
                // Hidden: local trigger, verdict at/above threshold, or not yet scanned
                // (fail closed).
                hidden.add(id);
                gatePost(post, id);
                if (localTrigger) {
                    // Deterministic trigger; record a verdict so no scan is ever spent on it.
                    verdicts.putPostVerdict(id, 1d);
                    return;
                }
                if (pYes == null) {
                    scanner.enqueue(new PornFilterScanner.ScanInput(
                            id,
                            text,
                            collected.quotedText,
                            collected.media));
                }
            } catch (Throwable error) {
                Log.e(TAG, "failed to gate post", error);
            }
        });

        synchronized (LOCK) {
            HIDDEN_IDS.clear();
            HIDDEN_IDS.addAll(hidden);
        }
        return filteredItems;
    }

    /** Whether the given post id is currently hidden by this gate (used by the quota counter). */
    public static boolean isIdHidden(String id) {
        if (id == null) return false;
        synchronized (LOCK) {
            return HIDDEN_IDS.contains(id);
        }
    }

    private static String combinedText(String text, String quotedText) {
        boolean hasText = text != null && !text.trim().isEmpty();
        boolean hasQuoted = quotedText != null && !quotedText.trim().isEmpty();
        if (hasText && hasQuoted) return text + "\n" + quotedText;
        if (hasQuoted) return quotedText;
        return text;
    }

    /**
     * Sets the blurred-media interstitial unless the post already carries one. The id is
     * remembered so a later clean verdict can clear exactly the gate this method applied;
     * interstitials X itself set (or that stick from an earlier object) are never cleared.
     */
    private static void gatePost(Object postItem, String id) {
        Object contextual = PornFilterModelBridges.getContextualPost(postItem);
        if (contextual == null) return;
        Object existing = PornFilterModelBridges.getPostInterstitial(contextual);
        if (existing != null) return;
        Object interstitial = PornFilterModelBridges.createBlurInterstitial();
        if (interstitial == null) return;
        PornFilterModelBridges.setPostInterstitial(contextual, interstitial);
        GATED_BY_US.add(id);
    }

    /** Clears this gate's interstitial after a clean verdict; X's own gating is preserved. */
    private static void ungatePost(Object postItem, String id) {
        if (!GATED_BY_US.remove(id)) return;
        Object contextual = PornFilterModelBridges.getContextualPost(postItem);
        if (contextual == null) return;
        Object current = PornFilterModelBridges.getPostInterstitial(contextual);
        if (current == null) return;
        PornFilterModelBridges.setPostInterstitial(contextual, null);
    }
}
