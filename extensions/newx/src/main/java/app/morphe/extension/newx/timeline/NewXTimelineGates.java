package app.morphe.extension.newx.timeline;

import android.util.Log;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import app.morphe.extension.newx.pornfilter.PornFilterGate;

/**
 * Combined opt-in timeline gates ("Daily post quota" and "Porn-trigger filter").
 *
 * <p>The patch installs one hook at the head of the timeline success constructor, passing the
 * timeline type model and the raw items list here. When either gate is configured the hook first
 * runs the shared single-pass {@link NewXTimelineFilter#filterTimelineItems(Object)} (so
 * keyword/verified-type/AI-source filtering is applied before counting), then applies the porn
 * gate and finally the quota gate. The already-installed base filter hook re-runs afterwards on
 * the gate output, which is cheap because the base filter memoizes results per pass.
 *
 * <p>When neither gate is configured the items are returned untouched so the standard base
 * filter hook performs the regular filtering unchanged.
 */
public final class NewXTimelineGates {

    private static final String TAG = "NewXTimelineGates";
    private static final Set<String> OBSERVED_TIMELINE_TYPES =
            Collections.synchronizedSet(new HashSet<>());

    private NewXTimelineGates() {
    }

    /**
     * Entry point installed by the timeline gates patch. Must never throw.
     *
     * <p>X 12.41 passes the timeline type as a typed model (the Kotlin enum
     * {@code com.x.models.timelines.v}: FOR_YOU, FOLLOWING, SEARCH_TOP, ...), not a raw
     * label. The stable surface name is derived here: {@link Enum#name()} is final on
     * java.lang.Enum, so it always returns the constant name even when the app overrides
     * toString() with a display string; non-enum models fall back to String.valueOf.
     */
    public static Object applyGates(Object timelineTypeModel, Object timelineItems) {
        try {
            if (timelineTypeModel != null) {
                String timelineType = timelineName(timelineTypeModel);
                if (OBSERVED_TIMELINE_TYPES.add(timelineType)) {
                    Log.d(TAG, "observed timeline type: " + timelineType);
                }
            }
            if (timelineItems == null) return null;

            boolean quotaActive = DailyQuotaGate.isConfigured();
            boolean pornActive = PornFilterGate.isConfigured();
            if (!quotaActive && !pornActive) return timelineItems;
            if (!(timelineItems instanceof Iterable<?>)) return timelineItems;

            Object filtered = NewXTimelineFilter.filterTimelineItems(timelineItems);
            if (filtered == null) return timelineItems;
            if (!(filtered instanceof Iterable<?>)) return filtered;

            if (pornActive) {
                filtered = PornFilterGate.apply(filtered);
            }
            if (quotaActive && filtered instanceof Iterable<?>) {
                filtered = DailyQuotaGate.apply(timelineTypeModel, filtered);
            }
            return filtered;
        } catch (Throwable error) {
            // A gate bug must not break the timeline; the base filter still runs afterwards.
            Log.e(TAG, "timeline gate failure; failing open", error);
            return timelineItems;
        }
    }

    /**
     * Stable name of the timeline type model: the enum constant name when the model is a
     * java.lang.Enum (Kotlin enums compile to those), otherwise its string form. Derived
     * through the framework Enum API only, so no app class is referenced at runtime.
     */
    static String timelineName(Object timelineTypeModel) {
        if (timelineTypeModel instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        return String.valueOf(timelineTypeModel);
    }

    /** Visits every timeline post reachable from the items tree, in display order. */
    public static void forEachPost(Iterable<?> items, Consumer<Object> visitor) {
        TimelineModelAccess access = NewXTimelineFilter.modelAccess();
        if (access == null || items == null) return;
        for (Object entry : items) {
            if (entry == null) continue;
            if (access.isPost(entry)) {
                visitor.accept(entry);
                continue;
            }
            if (access.isModule(entry)) {
                List<?> children = access.getModuleChildren(entry);
                if (children == null) continue;
                for (Object child : children) {
                    if (child == null) continue;
                    if (access.isPost(child)) {
                        visitor.accept(child);
                        continue;
                    }
                    Object inner = access.getModuleItem(child);
                    if (inner != null && access.isPost(inner)) {
                        visitor.accept(inner);
                    }
                }
            }
        }
    }

    /** Stable string form of a timeline post's identifier, or null when unavailable. */
    public static String postIdString(Object post) {
        Object id = NewXTimelineFilter.modelAccess().getPostId(post);
        return id == null ? null : String.valueOf(id);
    }

    // Delegates exposing the patched model access to gate helpers in other packages.
    public static boolean modelIsPost(Object value) {
        return NewXTimelineFilter.modelAccess().isPost(value);
    }

    public static boolean modelIsModule(Object value) {
        return NewXTimelineFilter.modelAccess().isModule(value);
    }

    public static String modelModuleEntryId(Object module) {
        return NewXTimelineFilter.modelAccess().getModuleEntryId(module);
    }

    public static String modelPostText(Object post) {
        return NewXTimelineFilter.modelAccess().getPostText(post);
    }

    public static String modelPostAuthorScreenName(Object post) {
        return NewXTimelineFilter.modelAccess().getPostAuthorScreenName(post);
    }
}
