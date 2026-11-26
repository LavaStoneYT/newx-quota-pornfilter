package app.morphe.extension.newx.pornfilter;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import app.morphe.extension.crimera.settings.CustomScreenFragment;
import app.morphe.extension.crimera.settings.SettingsUi;
import app.morphe.extension.newx.settings.NewXSettingsActivity;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.shared.StringRef;

/**
 * Settings screen for the porn-trigger filter's credentials. The Google AI Studio key and the
 * Cloudflare token/account ID are entered here and stored only in the encrypted
 * {@link SecureKeyStore}; they are never written to plaintext preferences, logs, or the patch
 * bundle. The screen also states the data-handling disclosure: scanned posts are sent to Google
 * and/or Cloudflare for classification.
 */
public final class PornFilterSettingsFragment extends CustomScreenFragment {

    private static final String TAG = "NewXPornFilterSettings";

    private EditText geminiKeyInput;
    private EditText cloudflareTokenInput;
    private EditText cloudflareAccountInput;

    @Override
    public View onCreateView(
            LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        Context context = requireContext();

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(SettingsUi.backgroundColor(context));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(
                Theme.dpToPx(context, 16f),
                Theme.dpToPx(context, 12f),
                Theme.dpToPx(context, 16f),
                Theme.dpToPx(context, 32f));
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));

        TextView disclosure = new TextView(context);
        disclosure.setText(StringRef.str("piko_newx_porn_filter_disclosure"));
        disclosure.setTextSize(14f);
        content.addView(disclosure, new LinearLayout.LayoutParams(-1, -2));
        addSpacer(context, content);

        geminiKeyInput = field(
                context,
                content,
                StringRef.str("piko_newx_porn_filter_gemini_key_title"),
                StringRef.str("piko_newx_porn_filter_gemini_key_summary"),
                SecureKeyStore.KEY_GEMINI);
        cloudflareTokenInput = field(
                context,
                content,
                StringRef.str("piko_newx_porn_filter_cf_token_title"),
                StringRef.str("piko_newx_porn_filter_cf_token_summary"),
                SecureKeyStore.KEY_CLOUDFLARE_TOKEN);
        cloudflareAccountInput = field(
                context,
                content,
                StringRef.str("piko_newx_porn_filter_cf_account_title"),
                StringRef.str("piko_newx_porn_filter_cf_account_summary"),
                SecureKeyStore.KEY_CLOUDFLARE_ACCOUNT);

        TextView save = new TextView(context);
        save.setText(StringRef.str("piko_newx_porn_filter_save"));
        save.setTextSize(16f);
        save.setGravity(android.view.Gravity.CENTER);
        save.setPadding(0, Theme.dpToPx(context, 12f), 0, Theme.dpToPx(context, 12f));
        save.setOnClickListener(view -> saveAll());
        content.addView(save, new LinearLayout.LayoutParams(-1, -2));

        return scroll;
    }

    @Override
    public void onResume() {
        super.onResume();
        Activity activity = getActivity();
        if (activity instanceof NewXSettingsActivity settingsActivity) {
            settingsActivity.setPageTitle(StringRef.str("piko_newx_porn_filter_keys_title"));
        }
    }

    private Context requireContext() {
        Context context = getActivity();
        if (context == null) {
            throw new IllegalStateException("Porn filter settings activity is missing");
        }
        return context;
    }

    private EditText field(
            Context context,
            LinearLayout content,
            String title,
            String summary,
            String storeKey
    ) {
        TextView titleLabel = new TextView(context);
        titleLabel.setText(title);
        titleLabel.setTextSize(15f);
        content.addView(titleLabel, new LinearLayout.LayoutParams(-1, -2));

        TextView summaryLabel = new TextView(context);
        summaryLabel.setText(summary);
        summaryLabel.setTextSize(12f);
        content.addView(summaryLabel, new LinearLayout.LayoutParams(-1, -2));

        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        String stored = SecureKeyStore.shared().get(storeKey);
        input.setText(stored == null ? "" : stored);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = Theme.dpToPx(context, 12f);
        content.addView(input, params);
        return input;
    }

    private void addSpacer(Context context, LinearLayout content) {
        View spacer = new View(context);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(-1, Theme.dpToPx(context, 8f)));
        content.addView(spacer);
    }

    private void saveAll() {
        try {
            SecureKeyStore store = SecureKeyStore.shared();
            store.put(SecureKeyStore.KEY_GEMINI, textOf(geminiKeyInput));
            store.put(SecureKeyStore.KEY_CLOUDFLARE_TOKEN, textOf(cloudflareTokenInput));
            store.put(SecureKeyStore.KEY_CLOUDFLARE_ACCOUNT, textOf(cloudflareAccountInput));
            Toast.makeText(
                    requireContext(),
                    StringRef.str("piko_newx_porn_filter_saved"),
                    Toast.LENGTH_SHORT)
                    .show();
        } catch (Throwable error) {
            Log.e(TAG, "failed to save credentials", error);
        }
    }

    private static String textOf(EditText input) {
        return input == null || input.getText() == null ? null : input.getText().toString();
    }
}
