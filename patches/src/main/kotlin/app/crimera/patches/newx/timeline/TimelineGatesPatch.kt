package app.crimera.patches.newx.timeline

import app.crimera.patches.newx.models.newXTimelineModelAdapterPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAll
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.p0Register

private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val STRING_DESCRIPTOR = "Ljava/lang/String;"
private const val GATES_CLASS_DESCRIPTOR =
    "Lapp/morphe/extension/newx/timeline/NewXTimelineGates;"

/**
 * Installs the combined opt-in timeline gates hook ("Daily post quota" and "Porn-trigger
 * filter"). One hook is placed at the head of the timeline success constructor, passing the
 * timeline type label and the items list to the extension's gate orchestrator, which runs the
 * shared single-pass filter first and then applies the configured gates. This patch only emits
 * the hook; all behavior lives in the extension.
 */
internal val newXTimelineGatesPatch =
    bytecodePatch(default = false) {
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXTimelineModelAdapterPatch, newXTimelineFilterPatch)

        val applyGatesDescriptor =
            "$GATES_CLASS_DESCRIPTOR->applyGates($STRING_DESCRIPTOR$OBJECT_DESCRIPTOR)$OBJECT_DESCRIPTOR"

        execute {
            val successConstructor =
                requireExactlyOne(
                    "NewX timeline success constructor",
                    NewXTimelineSuccessFingerprint.scopedMatchAll(),
                )
            val method = successConstructor.method
            // p0 is the timeline type label and p2 the timelineItems list the base filter hook
            // also rewrites; passing both lets the gates classify the surface (home, search).
            val timelineTypeRegister = method.p0Register
            val itemsRegister = method.p0Register + 2
            method.insertHook(
                index = 0,
                // The base filter hook keeps its own entry label policy; the gates hook simply
                // runs in front of it, so labels at the constructor head stay unrelocated.
                relocateBranchTargets = false,
            ) {
                invokeStatic(methodReference(applyGatesDescriptor), timelineTypeRegister, itemsRegister)
                moveResult(itemsRegister, OBJECT_DESCRIPTOR)
            }
        }
    }
