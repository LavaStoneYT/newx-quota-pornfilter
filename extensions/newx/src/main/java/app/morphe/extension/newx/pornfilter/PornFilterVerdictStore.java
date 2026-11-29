package app.morphe.extension.newx.pornfilter;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import app.morphe.extension.shared.Utils;

/**
 * Persistent verdict cache for the porn-trigger filter. Raw max-question P(yes) values are
 * stored per post id and per media URL so threshold changes never require rescans, and
 * failed scans keep a bounded attempt counter with a next-retry timestamp for backoff.
 *
 * <p>The blob is versioned: bumping {@link #KEY_BLOB} discards verdicts computed under an
 * older decision-question set, so every post is re-scanned once after the questions change.
 */
final class PornFilterVerdictStore {

    private static final String PREFS_NAME = "newx_pornfilter_verdicts";
    /**
     * v2: verdicts from the multi-question decision set (explicit / nudity / suggestive /
     * promo, max-aggregated). v1 verdicts used the single broad question and must not be
     * reused as-is.
     */
    private static final String KEY_BLOB = "blob_v2";
    private static final int MAX_POST_VERDICTS = 3000;
    private static final int MAX_MEDIA_VERDICTS = 3000;

    private static final Object LOCK = new Object();
    private static volatile PornFilterVerdictStore instance;

    private final JSONObject posts = new JSONObject();
    private final JSONObject media = new JSONObject();
    private final JSONObject attempts = new JSONObject();

    static PornFilterVerdictStore shared() {
        PornFilterVerdictStore local = instance;
        if (local != null) return local;
        synchronized (LOCK) {
            if (instance == null) instance = new PornFilterVerdictStore();
            return instance;
        }
    }

    private PornFilterVerdictStore() {
        SharedPreferences preferences = prefs();
        if (preferences == null) return;
        try {
            JSONObject blob = new JSONObject(preferences.getString(KEY_BLOB, "{}"));
            copyKeys(blob.optJSONObject("posts"), posts);
            copyKeys(blob.optJSONObject("media"), media);
            copyKeys(blob.optJSONObject("attempts"), attempts);
        } catch (JSONException ignored) {
        }
    }

    private static void copyKeys(JSONObject source, JSONObject target) {
        if (source == null) return;
        for (java.util.Iterator<String> it = source.keys(); it.hasNext(); ) {
            String key = it.next();
            Object value = source.opt(key);
            if (value == null) continue;
            try {
                target.putOpt(key, value);
            } catch (JSONException ignored) {
            }
        }
    }

    private static SharedPreferences prefs() {
        Context context = Utils.getContext();
        if (context == null) return null;
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    Double postVerdict(String postId) {
        synchronized (LOCK) {
            if (!posts.has(postId)) return null;
            double value = posts.optDouble(postId, Double.NaN);
            if (Double.isNaN(value)) return null;
            return value;
        }
    }

    Double mediaVerdict(String mediaKey) {
        synchronized (LOCK) {
            if (!media.has(mediaKey)) return null;
            double value = media.optDouble(mediaKey);
            return Double.isNaN(value) ? null : value;
        }
    }

    void putPostVerdict(String postId, double pYes) {
        synchronized (LOCK) {
            try {
                posts.put(postId, round(pYes));
            } catch (JSONException ignored) {
            }
            prune(posts, MAX_POST_VERDICTS);
            persist();
        }
    }

    void putMediaVerdict(String mediaKey, double pYes) {
        synchronized (LOCK) {
            try {
                media.put(mediaKey, round(pYes));
            } catch (JSONException ignored) {
            }
            prune(media, MAX_MEDIA_VERDICTS);
            persist();
        }
    }

    /** Whether a scan may start now for the given post given prior failures. */
    boolean scanAllowed(String postId, int maxAttempts) {
        synchronized (LOCK) {
            if (!attempts.has(postId)) return true;
            JSONObject entry = attempts.optJSONObject(postId);
            if (entry == null) return true;
            int count = entry.optInt("n", 0);
            long next = entry.optLong("next", 0L);
            return count < maxAttempts && System.currentTimeMillis() >= next;
        }
    }

    void recordScanFailure(String postId) {
        synchronized (LOCK) {
            try {
                JSONObject entry = attempts.optJSONObject(postId);
                if (entry == null) entry = new JSONObject();
                int count = entry.optInt("n", 0) + 1;
                long backoffMs = (1L << Math.min(count, 6)) * 15_000L;
                entry.put("n", count);
                entry.put("next", System.currentTimeMillis() + backoffMs);
                attempts.put(postId, entry);
            } catch (JSONException ignored) {
            }
            persist();
        }
    }

    void clearScanFailures(String postId) {
        synchronized (LOCK) {
            attempts.remove(postId);
            persist();
        }
    }

    private static double round(double value) {
        return Math.round(value * 10_000d) / 10_000d;
    }

    private static void prune(JSONObject object, int maxEntries) {
        if (object.length() <= maxEntries) return;
        // Drop the oldest inserted keys; JSONObject retains insertion order.
        java.util.List<String> keys = keysOf(object);
        for (int i = 0; i < keys.size() - maxEntries; i++) {
            object.remove(keys.get(i));
        }
    }

    private static java.util.List<String> keysOf(JSONObject object) {
        java.util.List<String> keys = new java.util.ArrayList<>();
        for (java.util.Iterator<String> it = object.keys(); it.hasNext(); ) {
            keys.add(it.next());
        }
        return keys;
    }

    private void persist() {
        SharedPreferences preferences = prefs();
        if (preferences == null) return;
        try {
            JSONObject blob = new JSONObject();
            blob.put("posts", posts);
            blob.put("media", media);
            blob.put("attempts", attempts);
            preferences.edit().putString(KEY_BLOB, blob.toString()).apply();
        } catch (JSONException ignored) {
        }
    }

    /** Test hook: clears the cache. */
    void resetForTesting() {
        synchronized (LOCK) {
            removeKeys(posts);
            removeKeys(media);
            removeKeys(attempts);
            persist();
        }
    }

    private static void removeKeys(JSONObject object) {
        for (String key : keysOf(object)) {
            object.remove(key);
        }
    }
}
