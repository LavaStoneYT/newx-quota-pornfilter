package app.morphe.extension.newx.timeline;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.pornfilter.PornFilterGate;

/**
 * Daily post quota gate. Counts unique posts that are actually committed to the rendered list
 * (after keyword/verified-type/AI-source/porn filtering), and truncates the timeline once the
 * daily quota is exhausted. "For You" and "Following" share the home counter; Search has its own
 * counter. A quota of 0 disables the gate for that surface.
 */
public final class DailyQuotaGate {

    static final String HOME_QUOTA_KEY = "newx.timeline.daily_quota.home";
    static final String SEARCH_QUOTA_KEY = "newx.timeline.daily_quota.search";

    static final String SCOPE_HOME = "home";
    static final String SCOPE_SEARCH = "search";
    private static final String WHO_TO_FOLLOW_HINT = "whotofollow";
    private static final String TAG = "NewXDailyQuota";

    private DailyQuotaGate() {
    }

    static boolean isConfigured() {
        return quotaFor(HOME_QUOTA_KEY) > 0 || quotaFor(SEARCH_QUOTA_KEY) > 0;
    }

    static int quotaFor(String key) {
        if (!SettingsRegistry.isRegistered(key)) return 0;
        try {
            String raw = SettingsRegistry.getStringOrDefault(key, "0");
            if (raw == null || raw.trim().isEmpty()) return 0;
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(0, Math.min(2000, parsed));
        } catch (RuntimeException error) {
            return 0;
        }
    }

    /** Maps the raw timeline type label to a quota scope: home, search, or null (not counted). */
    static String classify(String timelineType) {
        String label = timelineType == null ? "" : timelineType.toLowerCase(Locale.ROOT);
        if (label.contains(SCOPE_HOME)) return SCOPE_HOME;
        if (label.contains(SCOPE_SEARCH)) return SCOPE_SEARCH;
        return null;
    }

    static Object apply(String timelineType, Object timelineItems) {
        String scope = classify(timelineType);
        if (scope == null) return timelineItems;
        int quota = quotaFor(SCOPE_HOME.equals(scope) ? HOME_QUOTA_KEY : SEARCH_QUOTA_KEY);
        if (quota <= 0) return timelineItems;
        if (!(timelineItems instanceof Iterable<?> iterable)) return timelineItems;

        List<Object> entries = new ArrayList<>();
        for (Object entry : iterable) entries.add(entry);

        DailyQuotaStore store = DailyQuotaStore.shared();
        int remaining = quota - store.count(scope);
        boolean endReached = remaining <= 0;
        List<Object> kept = new ArrayList<>(entries.size());
        List<String> newlyCounted = new ArrayList<>();

        for (Object entry : entries) {
            if (endReached) {
                // Past the quota point: only "Who to follow" modules survive on the home surface
                // (the native end-of-feed module); everything else, including pagination
                // cursors, is dropped so neither rendering nor pagination can continue.
                if (SCOPE_HOME.equals(scope) && isWhoToFollowModule(entry)) {
                    kept.add(entry);
                }
                continue;
            }

            List<String> ids = entryPostIds(entry);
            List<String> fresh = new ArrayList<>(ids.size());
            for (String id : ids) {
                if (!store.seen(scope, id)
                        && !PornFilterGate.isIdHidden(id)
                        && !newlyCounted.contains(id)) {
                    fresh.add(id);
                }
            }
            if (fresh.size() > remaining) {
                endReached = true;
                continue;
            }
            remaining -= fresh.size();
            newlyCounted.addAll(fresh);
            kept.add(entry);
        }

        if (!newlyCounted.isEmpty()) {
            store.addSeen(scope, newlyCounted);
        }
        if (endReached) {
            store.markEndReached(scope);
            showEndCard(scope, store);
        }

        if (kept.size() == entries.size()) return timelineItems;
        if (kept.isEmpty()) return java.util.Collections.emptyList();
        return kept;
    }

    private static boolean isWhoToFollowModule(Object entry) {
        if (!NewXTimelineGates.modelIsModule(entry)) return false;
        String entryId = NewXTimelineGates.modelModuleEntryId(entry);
        if (entryId == null) return false;
        return entryId.toLowerCase(Locale.ROOT).contains(WHO_TO_FOLLOW_HINT);
    }

    private static List<String> entryPostIds(Object entry) {
        List<String> ids = new ArrayList<>();
        NewXTimelineGates.forEachPost(java.util.Collections.singletonList(entry), post -> {
            String id = NewXTimelineGates.postIdString(post);
            if (id != null && !ids.contains(id)) ids.add(id);
        });
        return ids;
    }

    private static void showEndCard(String scope, DailyQuotaStore store) {
        try {
            if (SCOPE_HOME.equals(scope)) {
                boolean animate = store.playAnimationOnceToday(scope);
                QuotaEndCard.showHome(animate);
            } else {
                QuotaEndCard.showSearch();
            }
        } catch (Throwable error) {
            Log.e(TAG, "failed to show quota end card", error);
        }
    }
}
