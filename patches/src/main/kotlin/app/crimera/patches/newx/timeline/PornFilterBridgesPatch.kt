package app.crimera.patches.newx.timeline

import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.models.ModelFieldAccessor
import app.crimera.patches.newx.models.fieldForToStringLabel
import app.crimera.patches.newx.models.resolveFieldAccessor
import app.crimera.patches.newx.models.resolvedNewXInlineMediaModels
import app.crimera.patches.newx.models.resolvedNewXPostMediaModels
import app.crimera.patches.newx.models.resolvedNewXTimelineModels
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.util.cloneMutable
import com.android.tools.smali.dexlib2.AccessFlags

private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val STRING_DESCRIPTOR = "Ljava/lang/String;"
private const val LIST_DESCRIPTOR = "Ljava/util/List;"
private const val BRIDGES_DESCRIPTOR = "Lapp/morphe/extension/newx/pornfilter/PornFilterModelBridges;"

/**
 * Emits the porn filter's typed model bridges into the extension: contextual/canonical post
 * navigation, media-entity type checks and URL extraction from the resolved inline media
 * models, the canonical post's text (quoted/repost text scanning), and the blurred-media
 * interstitial construction/read/write used as the native hidden placeholder. All model
 * contracts are resolved from the target APK at patch time; the extension stubs stay inert
 * without this patch.
 */
internal val newXPornFilterBridgesPatch =
    bytecodePatch(default = false) {
        compatibleWith(COMPATIBILITY_NEW_X)

        execute {
            patchPornFilterBridges()
        }
    }

context(context: BytecodePatchContext)
private fun patchPornFilterBridges() {
    val timelineModels = resolvedNewXTimelineModels()
    val postMediaModels = resolvedNewXPostMediaModels()
    val inlineMediaModels = resolvedNewXInlineMediaModels()

    val postDescriptor = timelineModels.postDescriptor
    val postResultField = timelineModels.postResultField
    val contextualPostDescriptor = postMediaModels.postModels.contextualPostDescriptor
    val contextualCanonicalPostAccessor = context.mutableClassDefBy(contextualPostDescriptor)
        .resolveFieldAccessor(
            postMediaModels.postModels.contextualCanonicalPostField,
            "porn-filter contextual canonical post",
        )
    val canonicalPostDescriptor = postMediaModels.postModels.canonicalPostDescriptor
    val interstitialField = postMediaModels.contextualTweetInterstitialField

    // Optional strictness enhancement: the canonical post's own text field, used to scan the
    // quoted/reposted post's words alongside its media. The ", text=" toString label is
    // expected on the canonical-post model but is not pinned by a required fingerprint, so a
    // missing or non-String field leaves the bridge inert (quoted text simply not scanned)
    // instead of failing the required media/interstitial paths of this patch.
    val canonicalPostTextField = runCatching {
        val canonicalPostClass = context.mutableClassDefBy(canonicalPostDescriptor)
        val canonicalToString = requireExactlyOne(
            "porn-filter canonical post toString",
            canonicalPostClass.methods.filter { method ->
                method.name == "toString" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == STRING_DESCRIPTOR
            },
        )
        canonicalToString.fieldForToStringLabel(", text=").also { field ->
            if (field.type != STRING_DESCRIPTOR) {
                throw PatchException(
                    "NewX porn-filter canonical-post text field is not a String: $field",
                )
            }
        }
    }.getOrNull()

    val interstitialType = interstitialField.type
    val interstitialClass = context.mutableClassDefBy(interstitialType)
        ?: throw PatchException(
            "NewX porn-filter interstitial class was not found: $interstitialType",
        )
    if (AccessFlags.ABSTRACT.isSet(interstitialClass.accessFlags) ||
        AccessFlags.INTERFACE.isSet(interstitialClass.accessFlags)
    ) {
        throw PatchException(
            "NewX porn-filter interstitial type is not a concrete class: $interstitialType",
        )
    }
    // The interstitial model is a data-class-like model: resolve its primary constructor by the
    // (title, body, action) shape (exactly three reference parameters, first two of one text
    // type), then the text type's public String constructor, then the action enum's
    // "gate the whole tweet" constant. Everything is derived from the APK, never hardcoded.
    val interstitialConstructors = interstitialClass.methods.filter { method ->
        method.name == "<init>" && method.parameterTypes.size == 3
    }
    if (interstitialConstructors.size != 1) {
        throw PatchException(
            "Expected one NewX porn-filter interstitial (title, body, action) constructor in " +
                "$interstitialType, found ${interstitialConstructors.size}. " +
                "All constructors: " + interstitialClass.methods.filter { it.name == "<init>" }
                    .joinToString { it.name + "(" + it.parameterTypes.joinToString("") + ")" },
        )
    }
    val interstitialConstructor = interstitialConstructors.single()
    val textType = interstitialConstructor.parameterTypes[0].toString()
    val actionType = interstitialConstructor.parameterTypes[2].toString()
    val textClass = context.mutableClassDefBy(textType)
        ?: throw PatchException("NewX porn-filter interstitial text type not found: $textType")
    val textConstructors = textClass.methods.filter { method ->
        method.name == "<init>" &&
            !AccessFlags.SYNTHETIC.isSet(method.accessFlags) &&
            method.parameterTypes.isNotEmpty() &&
            method.parameterTypes[0] == STRING_DESCRIPTOR
    }
    if (textConstructors.isEmpty()) {
        throw PatchException(
            "NewX porn-filter interstitial text model has no public String constructor: $textType",
        )
    }
    val textConstructor = requireExactlyOne(
        "NewX porn-filter interstitial text constructor",
        textConstructors,
    )
    val textConstructorDescriptor =
        "$textType-><init>(" + textConstructor.parameterTypes.joinToString("") + ")V"
    val actionClass = context.mutableClassDefBy(actionType)
        ?: throw PatchException("NewX porn-filter interstitial action type not found: $actionType")
    val actionFields = actionClass.fields.filter { field ->
        AccessFlags.STATIC.isSet(field.accessFlags) && field.type == actionType
    }
    val entireTweetFields = actionFields.filter { it.name == "EntireTweet" }
    if (entireTweetFields.size != 1) {
        throw PatchException(
            "Expected one NewX porn-filter interstitial EntireTweet action in $actionType, " +
                "found ${entireTweetFields.size}: " + actionFields.joinToString { it.name },
        )
    }
    val entireTweetField = entireTweetFields.single()
    val interstitialConstructorDescriptor =
        "$interstitialType-><init>(" + interstitialConstructor.parameterTypes.joinToString("") + ")V"

    val bridgesClass = context.mutableClassDefBy(BRIDGES_DESCRIPTOR)
        ?: throw PatchException(
            "NewX porn-filter bridges class was not found in the extension bundle",
        )

    fun bridge(
        name: String,
        parameters: String,
        returnType: String,
        additionalRegisters: Int = 2,
    ): MutableMethod {
        val matches = bridgesClass.methods.filter { method ->
            method.name == name &&
                method.parameterTypes.joinToString("") == parameters &&
                method.returnType == returnType
        }
        if (matches.size != 1) {
            throw PatchException(
                "Expected one NewX porn-filter bridge $name($parameters)$returnType, " +
                    "found ${matches.size}: ${matches.joinToString()}",
            )
        }
        val original = matches.single()
        val implementation = original.implementation
            ?: throw PatchException("NewX porn-filter bridge $name has no implementation")
        while (implementation.instructions.isNotEmpty()) {
            implementation.removeInstruction(implementation.instructions.lastIndex)
        }
        val cloned = original.cloneMutable(
            additionalRegisters = original.numberOfParameterRegisters + additionalRegisters,
        )
        bridgesClass.methods.remove(original)
        bridgesClass.methods.add(cloned)
        return cloned
    }

    fun MutableMethod.emit(
        block: app.crimera.bytecode.Block.(method: MutableMethod) -> Unit,
    ) {
        val target = this
        insertHook(index = 0, relocateBranchTargets = false) {
            block(target)
        }
    }

    fun app.crimera.bytecode.Block.readField(
        register: Int,
        accessor: ModelFieldAccessor,
    ) {
        val getter = accessor.getter
        if (getter == null) {
            iget(register, register, accessor.field)
        } else {
            invokeVirtual(getter, register)
            moveResult(register, accessor.field.type)
        }
    }

    // ── Contextual post resolution: item → postResult → contextual post ──────────
    bridge("getContextualPost", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR).emit { method ->
        val work = 0
        val typeCheck = 1
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, postDescriptor)
        iget(work, work, postResultField)
        instanceOf(typeCheck, work, contextualPostDescriptor)
        ifEqz(typeCheck, Target.Local("porn_filter_no_contextual"))
        checkCast(work, contextualPostDescriptor)
        returnObject(work)
        label("porn_filter_no_contextual")
        constInt(work, 0)
        returnObject(work)
    }

    // ── Main post media: item → contextual → canonical → media field ────────────
    bridge("getPostMediaList", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR).emit { method ->
        val work = 0
        val typeCheck = 1
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, postDescriptor)
        iget(work, work, postResultField)
        instanceOf(typeCheck, work, contextualPostDescriptor)
        ifEqz(typeCheck, Target.Local("porn_filter_media_no_post"))
        checkCast(work, contextualPostDescriptor)
        readField(work, contextualCanonicalPostAccessor)
        checkCast(work, canonicalPostDescriptor)
        iget(work, work, postMediaModels.canonicalPostMediaField)
        returnObject(work)
        label("porn_filter_media_no_post")
        constInt(work, 0)
        returnObject(work)
    }

    // ── Reposted/quoted canonical post: item → contextual → reposted → canonical ─
    val repostedPostType = postMediaModels.postModels.contextualRepostedPostField.type
    val repostedPostClass = context.mutableClassDefBy(repostedPostType)
        ?: throw PatchException(
            "NewX porn-filter reposted-post class was not found: $repostedPostType",
        )
    bridge("getRepostedCanonical", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR).emit { method ->
        val work = 0
        val typeCheck = 1
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, postDescriptor)
        iget(work, work, postResultField)
        instanceOf(typeCheck, work, contextualPostDescriptor)
        ifEqz(typeCheck, Target.Local("porn_filter_no_repost"))
        checkCast(work, contextualPostDescriptor)
        iget(work, work, postMediaModels.postModels.contextualRepostedPostField)
        instanceOf(typeCheck, work, repostedPostType)
        ifEqz(typeCheck, Target.Local("porn_filter_no_repost"))
        checkCast(work, repostedPostType)
        iget(work, work, postMediaModels.postModels.repostedCanonicalPostField)
        returnObject(work)
        label("porn_filter_no_repost")
        constInt(work, 0)
        returnObject(work)
    }

    // ── Canonical post media field read (reposted/quoted posts) ─────────────────
    bridge("getCanonicalMedia", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, canonicalPostDescriptor)
        iget(work, work, postMediaModels.canonicalPostMediaField)
        returnObject(work)
    }

    // ── Canonical post text field read (quoted/reposted text scanning) ──────────
    // Emitted only when the optional canonical-post text field resolved; otherwise the
    // extension stub stays inert and quoted text is not scanned.
    if (canonicalPostTextField != null) {
        bridge("getCanonicalText", OBJECT_DESCRIPTOR, STRING_DESCRIPTOR).emit { method ->
            val work = 0
            val receiver = method.p0Register
            move(work, receiver, OBJECT_DESCRIPTOR)
            checkCast(work, canonicalPostDescriptor)
            iget(work, work, canonicalPostTextField)
            returnObject(work)
        }
    }

    // ── Media entity type checks against the resolved inline media models ───────
    bridge("isImageMedia", OBJECT_DESCRIPTOR, "Z", additionalRegisters = 1).emit { method ->
        instanceOf(method.p0Register, method.p0Register, inlineMediaModels.imageMediaDescriptor)
        returnValue(method.p0Register)
    }

    bridge("isGifMedia", OBJECT_DESCRIPTOR, "Z", additionalRegisters = 1).emit { method ->
        instanceOf(method.p0Register, method.p0Register, inlineMediaModels.gifMediaDescriptor)
        returnValue(method.p0Register)
    }

    bridge("isVideoMedia", OBJECT_DESCRIPTOR, "Z", additionalRegisters = 1).emit { method ->
        instanceOf(method.p0Register, method.p0Register, inlineMediaModels.videoMediaDescriptor)
        returnValue(method.p0Register)
    }

    bridge("getImageUrl", OBJECT_DESCRIPTOR, STRING_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, inlineMediaModels.imageMediaDescriptor)
        iget(work, work, inlineMediaModels.imageUrlField)
        returnObject(work)
    }

    bridge("getGifVariants", OBJECT_DESCRIPTOR, LIST_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, inlineMediaModels.gifMediaDescriptor)
        iget(work, work, inlineMediaModels.gifVariantsField)
        returnObject(work)
    }

    bridge("getVideoVariants", OBJECT_DESCRIPTOR, LIST_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, inlineMediaModels.videoMediaDescriptor)
        iget(work, work, inlineMediaModels.videoVariantsField)
        returnObject(work)
    }

    bridge("getVariantUrl", OBJECT_DESCRIPTOR, STRING_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, inlineMediaModels.variantDescriptor)
        iget(work, work, inlineMediaModels.variantUrlField)
        returnObject(work)
    }

    bridge("getVariantContentType", OBJECT_DESCRIPTOR, STRING_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, inlineMediaModels.variantDescriptor)
        iget(work, work, inlineMediaModels.variantContentTypeField)
        returnObject(work)
    }

    // ── Native placeholder: construct the blurred-media interstitial and gate ──
    bridge("createBlurInterstitial", "", OBJECT_DESCRIPTOR, additionalRegisters = 10).emit { method ->
        // r0 title, r1 body, r2 action, r3 interstitial, r4 text scratch, r5+ null scratch.
        newInstance(0, textType)
        constString(4, "Hidden by filter")
        constInt(5, 0)
        constInt(6, 0)
        constInt(7, 0)
        invokeDirect(methodReference(textConstructorDescriptor), 0, 4, 5, 6, 7)
        newInstance(1, textType)
        constString(4, "This post may include sensitive content")
        constInt(5, 0)
        constInt(6, 0)
        constInt(7, 0)
        invokeDirect(methodReference(textConstructorDescriptor), 1, 4, 5, 6, 7)
        sget(2, entireTweetField)
        newInstance(3, interstitialType)
        invokeDirect(methodReference(interstitialConstructorDescriptor), 3, 0, 1, 2)
        returnObject(3)
    }

    bridge("getPostInterstitial", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR).emit { method ->
        val work = 0
        val receiver = method.p0Register
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, contextualPostDescriptor)
        iget(work, work, interstitialField)
        returnObject(work)
    }

    bridge("setPostInterstitial", "$OBJECT_DESCRIPTOR$OBJECT_DESCRIPTOR", "V", additionalRegisters = 1).emit { method ->
        val work = 0
        val receiver = method.p0Register
        val value = method.p0Register + 1
        move(work, receiver, OBJECT_DESCRIPTOR)
        checkCast(work, contextualPostDescriptor)
        iput(value, work, interstitialField)
        returnVoid()
    }
}
