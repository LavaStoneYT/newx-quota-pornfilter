package app.morphe.extension.newx.timeline;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.morphe.extension.shared.Utils;

/**
 * Persistent daily quota counters. Stores the local date, per-scope counters, per-scope seen
 * post-id sets and the date the home end-card animation last played. The date is compared with
 * today's local date on every read, so counters reset naturally after local midnight without
 * timers or background work.
 */
final class DailyQuotaStore {

    private static final String PREFS_NAME = "newx_daily_quota";
    private static final String KEY_DATE = "date";
    private static final String KEY_COUNTS = "counts";
    private static final String KEY_SEEN = "seen";
    private static final String KEY_ANIM_DATE = "anim_date";
    private static final int MAX_SEEN_IDS = 4000;

    private static final Object LOCK = new Object();
    private static volatile DailyQuotaStore instance;

    private String date;
    private final java.util.HashMap<String, Integer> counts = new java.util.HashMap<>();
    private final java.util.HashMap<String, Set<String>> seen = new java.util.HashMap<>();
    private String animDate = "";

    static DailyQuotaStore shared() {
        DailyQuotaStore local = instance;
        if (local != null) return local;
        synchronized (LOCK) {
            if (instance == null) instance = new DailyQuotaStore();
            return instance;
        }
    }

    private DailyQuotaStore() {
        load();
    }

    private static SharedPreferences prefs() {
        Context context = Utils.getContext();
        if (context == null) return null;
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void load() {
        SharedPreferences preferences = prefs();
        if (preferences == null) return;
        String today = today();
        String storedDate = preferences.getString(KEY_DATE, "");
        if (!today.equals(storedDate)) {
            // New local day (or first run): counters and seen sets reset.
            date = today;
            preferences.edit().clear().putString(KEY_DATE, today).apply();
            return;
        }
        date = storedDate;
        animDate = preferences.getString(KEY_ANIM_DATE, "");
        try {
            JSONObject countsJson = new JSONObject(preferences.getString(KEY_COUNTS, "{}"));
            for (java.util.Iterator<String> it = countsJson.keys(); it.hasNext(); ) {
                String scope = it.next();
                counts.put(scope, countsJson.getInt(scope));
            }
            JSONObject seenJson = new JSONObject(preferences.getString(KEY_SEEN, "{}"));
            for (java.util.Iterator<String> it = seenJson.keys(); it.hasNext(); ) {
                String scope = it.next();
                JSONArray ids = seenJson.getJSONArray(scope);
                Set<String> set = new HashSet<>();
                for (int i = 0; i < ids.length() && set.size() < MAX_SEEN_IDS; i++) {
                    set.add(ids.getString(i));
                }
                seen.put(scope, set);
            }
        } catch (JSONException ignored) {
            counts.clear();
            seen.clear();
        }
    }

    private static String today() {
        return LocalDate.now().toString();
    }

    int count(String scope) {
        synchronized (LOCK) {
            Integer value = counts.get(scope);
            return value == null ? 0 : value;
        }
    }

    boolean seen(String scope, String id) {
        synchronized (LOCK) {
            Set<String> set = seen.get(scope);
            return set != null && set.contains(id);
        }
    }

    void addSeen(String scope, List<String> ids) {
        synchronized (LOCK) {
            int before = count(scope);
            Set<String> set = seen.computeIfAbsent(scope, key -> new HashSet<>());
            int added = 0;
            for (String id : ids) {
                if (set.size() >= MAX_SEEN_IDS) break;
                if (set.add(id)) added++;
            }
            if (added > 0) counts.put(scope, before + added);
            persist();
        }
    }

    void markEndReached(String scope) {
        // Kept for diagnostics and future use; the counters themselves gate the behavior.
    }

    /** Returns whether the home end-card animation should run; records that it played today. */
    boolean playAnimationOnceToday(String scope) {
        synchronized (LOCK) {
            String today = today();
            if (!today.equals(animDate)) {
                animDate = today;
                persist();
                return true;
            }
            return false;
        }
    }

    private void persist() {
        SharedPreferences preferences = prefs();
        if (preferences == null) return;
        try {
            JSONObject countsJson = new JSONObject();
            for (java.util.Map.Entry<String, Integer> entry : counts.entrySet()) {
                countsJson.put(entry.getKey(), entry.getValue());
            }
            JSONObject seenJson = new JSONObject();
            for (java.util.Map.Entry<String, Set<String>> entry : seen.entrySet()) {
                seenJson.put(entry.getKey(), new JSONArray(new ArrayList<>(entry.getValue())));
            }
            preferences.edit()
                    .putString(KEY_DATE, date)
                    .putString(KEY_COUNTS, countsJson.toString())
                    .putString(KEY_SEEN, seenJson.toString())
                    .putString(KEY_ANIM_DATE, animDate)
                    .apply();
        } catch (JSONException ignored) {
            // Persistence failures keep the in-memory state; counting simply restarts next load.
        }
    }

    /** Test hook: force-reset today's counters. */
    void resetForTesting() {
        synchronized (LOCK) {
            counts.clear();
            seen.clear();
            animDate = "";
            SharedPreferences preferences = prefs();
            if (preferences != null) {
                preferences.edit().clear().putString(KEY_DATE, today()).apply();
            }
        }
    }
}
