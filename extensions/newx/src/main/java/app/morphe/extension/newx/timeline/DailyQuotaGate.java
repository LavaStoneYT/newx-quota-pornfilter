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
 *
 * <p>Surface classification uses the timeline type model's stable enum-constant name (see
 * {@link NewXTimelineGates#timelineName}): FOR_YOU / FOLLOWING / RANKED_FOLLOWING map to the
 * home scope, SEARCH_* to the search scope, and anything else (profiles, lists, bookmarks,
 * notifications, ...) is left untouched by design.
 */
public final class DailyQuotaGate {

    static final String HOME_QUOTA_KEY = "newx.timeline.daily_quota.home";
    static final String SEARCH_QUOTA_KEY = "newx.timeline.daily_quota.search";

    static final String SCOPE_HOME = "home";
    static final String SCOPE_SEARCH = "search";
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

    /**
     * Maps the timeline type model's stable name to a quota scope: home, search, or null (not
     * counted). Unknown-but-plausible home/search variants still classify through their
     * contains-checks; everything else stays untouched (fail-safe, logged once per type by
     * the gate orchestrator).
     */
    static String classify(Object timelineTypeModel) {
        String label = NewXTimelineGates.timelineName(timelineTypeModel);
        if (label == null) return null;
        String value = label.toLowerCase(Locale.ROOT);
        // X 12.41 enum constants: FOR_YOU, FOLLOWING, RANKED_FOLLOWING for home surfaces and
        // SEARCH_TOP / SEARCH_LATEST / ... for search surfaces.
        if (value.contains("for_you") || value.contains("following") || value.contains("home")) {
            return SCOPE_HOME;
        }
        if (value.contains("search")) return SCOPE_SEARCH;
        return null;
    }

    static Object apply(Object timelineTypeModel, Object timelineItems) {
        String scope = classify(timelineTypeModel);
        if (scope == null) return timelineItems;
        int quota = quotaFor(SCOPE_HOME.equals(scope) ? HOME_QUOTA_KEY : SEARCH_QUOTA_KEY);
        if (quota <= 0) return timelineItems;
        if (!(timelineItems instanceof Iterable<?> iterable)) return timelineItems;

        List<Object> entries = new ArrayList<>();
        for (Object entry : iterable) entries.add(entry);

        DailyQuotaStore store = DailyQuotaStore.shared();
        int remaining = quota - store.count(scope);
        boolean endReached = remaining <= 0;
        int keptCount = 0;
        List<String> newlyCounted = new ArrayList<>();

        for (Object entry : entries) {
            if (endReached) {
                // Past the quota point everything is dropped, including pagination cursors, so
                // neither rendering nor pagination can continue. X's native "Who to follow"
                // end-of-feed module is dropped too: the timeline items are a kotlinx
                // ImmutableList and only a contiguous prefix keeps the correct runtime type
                // (see immutablePrefix); QuotaEndCard still shows the end-of-quota card.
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
            keptCount++;
        }

        if (!newlyCounted.isEmpty()) {
            store.addSeen(scope, newlyCounted);
        }
        if (endReached) {
            store.markEndReached(scope);
            showEndCard(scope, store);
        }

        if (keptCount == entries.size()) return timelineItems;
        return immutablePrefix(timelineItems, keptCount);
    }

    /**
     * Returns a contiguous prefix of the timeline items that keeps the original list's runtime
     * type: X stores the items as a kotlinx ImmutableList, and only its own subList views (or
     * the original list) are assignable to that type — plain java.util List wrappers are not.
     */
    private static Object immutablePrefix(Object timelineItems, int prefixLength) {
        try {
            return timelineItems.getClass()
                    .getMethod("subList", int.class, int.class)
                    .invoke(timelineItems, 0, prefixLength);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.e(TAG, "failed to truncate timeline items; failing open", error);
            return timelineItems;
        }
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
