package app.crimera.patches.newx.timeline

import app.crimera.patches.common.isObjectDescriptor
import app.crimera.patches.common.parameterDescriptors
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.string

private object NewXTimelineSuccessClassFingerprint : Fingerprint(
    definingClass = "Lcom/x/urt/",
    filters =
        listOf(
            string("Success(timelineType="),
            string(", timelineItems="),
        ),
)

internal object NewXTimelineSuccessFingerprint : Fingerprint(
    classFingerprint = NewXTimelineSuccessClassFingerprint,
    name = "<init>",
    returnType = "V",
    custom = { method, _ ->
        val parameters = method.parameterDescriptors()
        parameters.size == 5 &&
            parameters.take(3).all(String::isObjectDescriptor) &&
            parameters.takeLast(2).all { descriptor -> descriptor == "Z" } &&
            // X 12.41 shape: (timelineTypeModel, immutable timeline items, refreshState, Z, Z).
            // Pinning the immutable items parameter keeps a reshaped constructor from silently
            // matching (a wrong match corrupts the hook's register math — see TimelineGatesPatch).
            parameters[1].startsWith("Lkotlinx/collections/immutable/")
    },
)
