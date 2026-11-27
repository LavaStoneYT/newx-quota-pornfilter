package app.morphe.extension.newx.pornfilter;

/**
 * Model-access bridges for the porn filter. Every method body is replaced at patch time with
 * typed bytecode resolved from the target APK (see the porn filter bridges patch); the release
 * stubs return inert defaults so the extension always compiles and is inert without the patch.
 */
public final class PornFilterModelBridges {

    private PornFilterModelBridges() {
    }

    /** Resolves a timeline post item's contextual post object, or null when unavailable. */
    public static Object getContextualPost(Object postItem) {
        return null;
    }

    /** Resolves a timeline post item's canonical-post media list (or single media entity). */
    public static Object getPostMediaList(Object postItem) {
        return null;
    }

    /** Resolves the canonical post of a reposted/quoted post, or null. */
    public static Object getRepostedCanonical(Object postItem) {
        return null;
    }

    /** Reads the media field of a canonical post object directly (for reposted/quoted posts). */
    public static Object getCanonicalMedia(Object canonicalPost) {
        return null;
    }

    /**
     * Reads the text field of a canonical post object directly (for reposted/quoted posts),
     * or null when the bridge is inert.
     */
    public static String getCanonicalText(Object canonicalPost) {
        return null;
    }

    public static boolean isImageMedia(Object media) {
        return false;
    }

    public static boolean isGifMedia(Object media) {
        return false;
    }

    public static boolean isVideoMedia(Object media) {
        return false;
    }

    public static String getImageUrl(Object imageMedia) {
        return null;
    }

    public static java.util.List<?> getGifVariants(Object gifMedia) {
        return null;
    }

    public static java.util.List<?> getVideoVariants(Object videoMedia) {
        return null;
    }

    public static String getVariantUrl(Object variant) {
        return null;
    }

    public static String getVariantContentType(Object variant) {
        return null;
    }

    /** Constructs X's blurred-image interstitial instance used as the native placeholder. */
    public static Object createBlurInterstitial() {
        return null;
    }

    /** Reads the interstitial gate field of the contextual post model, or null when unset. */
    public static Object getPostInterstitial(Object contextualPost) {
        return null;
    }

    /** Writes the interstitial gate field on the contextual post model (null clears it). */
    public static void setPostInterstitial(Object contextualPost, Object value) {
    }
}
