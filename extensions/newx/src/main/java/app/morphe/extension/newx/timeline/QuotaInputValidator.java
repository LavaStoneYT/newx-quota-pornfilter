package app.morphe.extension.newx.timeline;

import app.morphe.extension.crimera.settings.SettingsValueValidator;
import app.morphe.extension.shared.StringRef;

/** Validates daily quota inputs: an integer between 0 (off) and 2000. */
public final class QuotaInputValidator implements SettingsValueValidator {

    @Override
    public String errorMessage(String value) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed >= 0 && parsed <= 2000) return null;
        } catch (NumberFormatException ignored) {
        }
        return StringRef.str("piko_newx_daily_quota_invalid");
    }
}
