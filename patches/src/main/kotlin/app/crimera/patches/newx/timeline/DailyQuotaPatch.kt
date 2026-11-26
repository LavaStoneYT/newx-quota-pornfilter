package app.crimera.patches.newx.timeline

import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.settings.input
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.patch.bytecodePatch

private const val QUOTA_VALIDATOR_DESCRIPTOR =
    "Lapp/morphe/extension/newx/timeline/QuotaInputValidator;"

/**
 * Daily post quota. Home (For You and Following, one shared counter) and Search (its own counter)
 * each show at most N unique posts per local day; 0 disables that surface's quota. Posts hidden
 * by keyword/verified-type/AI-source filtering never count, and posts hidden by the porn-trigger
 * filter are skipped as well. Counters persist with their local date and reset after local
 * midnight on the next read. At the quota the gate stops rendering and pagination (refresh cannot
 * bypass it) and shows an end card: an animated checkmark and message on Home the first time
 * that day (then a static message plus X's native Who-to-follow modules), and plain text-only on
 * Search.
 */
@Suppress("unused")
val dailyQuotaPatch =
    bytecodePatch(
        name = "NewX: Daily post quota",
        description =
            "Limits how many posts Home (For You and Following share one counter) and Search " +
                "show per day, then stops rendering and paginating with an end card. 0 = off.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXTimelineGatesPatch)

        newXSettings {
            category(Categories.TIMELINE) {
                input(
                    id = "newx.timeline.daily_quota.home",
                    strings = settingStrings("piko_newx_daily_quota_home"),
                    order = 460,
                    defaultValue = "0",
                    validatorClassDescriptor = QUOTA_VALIDATOR_DESCRIPTOR,
                )
                input(
                    id = "newx.timeline.daily_quota.search",
                    strings = settingStrings("piko_newx_daily_quota_search"),
                    order = 470,
                    defaultValue = "0",
                    validatorClassDescriptor = QUOTA_VALIDATOR_DESCRIPTOR,
                )
            }
        }
    }
