package app.crimera.patches.newx.timeline

import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.settings.choice
import app.crimera.patches.settings.customScreen
import app.crimera.patches.settings.settingStrings
import app.crimera.patches.settings.singleChoice
import app.crimera.patches.settings.toggle
import app.morphe.patcher.patch.bytecodePatch

private const val PORN_FILTER_FRAGMENT_DESCRIPTOR =
    "Lapp/morphe/extension/newx/pornfilter/PornFilterSettingsFragment;"

/**
 * Porn-trigger filter. Before display, every post's text and media (images, GIFs/videos,
 * including reposted media and comment threads rendered through the timeline pipeline) are
 * scanned asynchronously: text/images go to Google AI Studio's gemini-decision-1 with
 * Cloudflare's @cf/cloudflare/clef as fallback on error/timeout/429/5xx; video and animated
 * GIF (MP4 variants) go to @cf/cloudflare/clef-omni. Each model answers "Could this be a porn
 * trigger (explicit, nude or sexually suggestive)?" and its native probability is cached
 * persistently per post and per media URL, so threshold changes need no rescans. Posts at or
 * above the threshold, unscanned posts, and posts whose scan keeps failing are hidden behind
 * X's native blurred-media interstitial (no preview, no autoplay); X's own "View" action on
 * that interstitial reveals the post. Scans run as items load with small timeouts and a small
 * concurrency cap, and failed scans retry with backoff.
 */
@Suppress("unused")
val pornFilterPatch =
    bytecodePatch(
        name = "NewX: Porn-trigger filter",
        description =
            "Hides posts with porn triggers behind X's native blurred-media placeholder using " +
                "gemini-decision-1 with a Cloudflare clef fallback. Sends post text and media " +
                "to Google and/or Cloudflare for classification.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXTimelineGatesPatch, newXPornFilterBridgesPatch)

        newXSettings {
            category(Categories.CONTENT) {
                toggle(
                    id = "newx.content.porn_filter.enabled",
                    strings = settingStrings("piko_newx_porn_filter"),
                    order = 450,
                    defaultValue = false,
                )
                singleChoice(
                    id = "newx.content.porn_filter.threshold",
                    strings = settingStrings("piko_newx_porn_filter_threshold"),
                    order = 460,
                    defaultValue = "0.10",
                    options = listOf(
                        choice("0.05", "piko_newx_porn_filter_threshold_005"),
                        choice("0.10", "piko_newx_porn_filter_threshold_010"),
                        choice("0.20", "piko_newx_porn_filter_threshold_020"),
                        choice("0.35", "piko_newx_porn_filter_threshold_035"),
                        choice("0.50", "piko_newx_porn_filter_threshold_050"),
                    ),
                )
                customScreen(
                    id = "newx.content.porn_filter.keys",
                    strings = settingStrings("piko_newx_porn_filter_keys"),
                    order = 470,
                    fragmentClassDescriptor = PORN_FILTER_FRAGMENT_DESCRIPTOR,
                    iconResourceName = "ic_vector_filter",
                )
            }
        }
    }
