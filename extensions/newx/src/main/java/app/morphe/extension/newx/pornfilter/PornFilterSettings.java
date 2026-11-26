package app.morphe.extension.newx.pornfilter;

import app.morphe.extension.crimera.settings.SettingsRegistry;

/**
 * Runtime configuration of the porn-trigger filter. Enabled/threshold are registry settings;
 * API credentials live in the encrypted {@link SecureKeyStore} (entered through the filter's
 * settings screen) and are never logged or persisted in plaintext.
 */
public final class PornFilterSettings {

    private static final double DEFAULT_THRESHOLD = 0.10d;

    private final boolean enabled;
    private final double threshold;
    private final String geminiKey;
    private final String cloudflareToken;
    private final String cloudflareAccount;

    private PornFilterSettings(
            boolean enabled,
            double threshold,
            String geminiKey,
            String cloudflareToken,
            String cloudflareAccount
    ) {
        this.enabled = enabled;
        this.threshold = threshold;
        this.geminiKey = safeTrim(geminiKey);
        this.cloudflareToken = safeTrim(cloudflareToken);
        this.cloudflareAccount = safeTrim(cloudflareAccount);
    }

    static PornFilterSettings current() {
        boolean enabled = false;
        double threshold = DEFAULT_THRESHOLD;
        if (SettingsRegistry.isRegistered(PornFilterGate.ENABLED_KEY)) {
            enabled = SettingsRegistry.getBooleanOrDefault(PornFilterGate.ENABLED_KEY, false);
        }
        if (SettingsRegistry.isRegistered(PornFilterGate.THRESHOLD_KEY)) {
            threshold = parseThreshold(
                    SettingsRegistry.getStringOrDefault(PornFilterGate.THRESHOLD_KEY, "0.10"));
        }
        SecureKeyStore keys = SecureKeyStore.shared();
        return new PornFilterSettings(
                enabled,
                threshold,
                keys.get(SecureKeyStore.KEY_GEMINI),
                keys.get(SecureKeyStore.KEY_CLOUDFLARE_TOKEN),
                keys.get(SecureKeyStore.KEY_CLOUDFLARE_ACCOUNT));
    }

    private static double parseThreshold(String raw) {
        if (raw == null) return DEFAULT_THRESHOLD;
        try {
            double parsed = Double.parseDouble(raw.trim());
            if (parsed > 0d && parsed < 1d) return parsed;
        } catch (RuntimeException ignored) {
        }
        return DEFAULT_THRESHOLD;
    }

    private static String safeTrim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    boolean enabled() {
        return enabled;
    }

    double threshold() {
        return threshold;
    }

    boolean geminiUsable() {
        return geminiKey != null;
    }

    boolean clefUsable() {
        return cloudflareToken != null && cloudflareAccount != null;
    }

    String geminiKey() {
        return geminiKey;
    }

    String cloudflareToken() {
        return cloudflareToken;
    }

    String cloudflareAccount() {
        return cloudflareAccount;
    }
}
