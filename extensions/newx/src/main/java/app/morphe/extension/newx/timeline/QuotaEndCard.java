package app.morphe.extension.newx.timeline;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.atomic.AtomicBoolean;

import app.morphe.extension.shared.Utils;

/**
 * End-of-quota card. On the home surface it shows an animated checkmark plus the animated
 * "You've reached the end" message once per day (the played date is persisted by the store), and
 * a static message afterwards; X's native "Who to follow" modules remain in the feed below the
 * truncation point. The search surface shows a plain text-only card with no animation,
 * checkmark, or suggestions.
 */
final class QuotaEndCard {

    private static final String TAG = "NewXQuotaEndCard";
    private static final long MIN_INTERVAL_MS = 20_000;
    private static final long DISMISS_MS = 4200;
    private static final AtomicBoolean SHOWING = new AtomicBoolean(false);
    private static volatile long lastShownAt;

    private QuotaEndCard() {
    }

    static void showHome(boolean animate) {
        show(true, animate);
    }

    static void showSearch() {
        show(false, false);
    }

    private static void show(boolean home, boolean animate) {
        long now = System.currentTimeMillis();
        if (now - lastShownAt < MIN_INTERVAL_MS) return;
        lastShownAt = now;

        Activity activity = usableActivity();
        if (activity == null) return;
        final Activity host = activity;
        if (!SHOWING.compareAndSet(false, true)) return;

        host.runOnUiThread(() -> {
            try {
                FrameLayout content = host.findViewById(android.R.id.content);
                if (content == null) return;
                LinearLayout card = buildCard(host, home, animate);
                content.addView(card, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER_VERTICAL));

                card.setOnClickListener(v -> dismiss(content, card));
                card.postDelayed(() -> dismiss(content, card), DISMISS_MS);
                if (animate && home) {
                    startCheckmarkAnimation(card);
                }
            } catch (Throwable error) {
                Log.e(TAG, "failed to show end card", error);
            } finally {
                SHOWING.set(false);
            }
        });
    }

    private static Activity usableActivity() {
        try {
            return app.morphe.extension.newx.utils.NewXUtils.findUsableActivity(null);
        } catch (Throwable error) {
            Log.e(TAG, "no usable activity", error);
            return null;
        }
    }

    private static void dismiss(FrameLayout content, View card) {
        content.post(() -> {
            try {
                content.removeView(card);
            } catch (Throwable ignored) {
            }
        });
    }

    private static LinearLayout buildCard(Context context, boolean home, boolean animate) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(context, 24);
        card.setPadding(pad, pad, pad, pad);
        card.setBackgroundColor(0xF2161719);
        float radius = dp(context, 16);
        android.graphics.drawable.GradientDrawable background =
                new android.graphics.drawable.GradientDrawable();
        background.setColor(0xF2161A1D);
        background.setCornerRadius(radius);
        card.setBackground(background);
        card.setElevation(dp(context, 12));

        if (home) {
            CheckmarkView checkmark = new CheckmarkView(context, animate);
            LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(
                    dp(context, 72), dp(context, 72));
            checkmark.setLayoutParams(checkParams);
            card.addView(checkmark);
        }

        TextView message = new TextView(context);
        message.setText(app.morphe.extension.shared.StringRef.str(
                "piko_newx_quota_end_message"));
        message.setTextColor(Color.WHITE);
        message.setTextSize(18);
        message.setGravity(Gravity.CENTER);
        card.addView(message, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (animate) {
            message.setAlpha(0f);
            ObjectAnimator fadeIn = ObjectAnimator.ofFloat(message, View.ALPHA, 0f, 1f);
            fadeIn.setStartDelay(450);
            fadeIn.setDuration(500);
            fadeIn.setInterpolator(new DecelerateInterpolator());
            fadeIn.start();
        }
        return card;
    }

    private static void startCheckmarkAnimation(View card) {
        if (card instanceof LinearLayout layout) {
            for (int i = 0; i < layout.getChildCount(); i++) {
                View child = layout.getChildAt(i);
                if (child instanceof CheckmarkView checkmark) {
                    checkmark.startAnimation();
                }
            }
        }
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Canvas-drawn checkmark with a path-trim draw animation (animated only when requested). */
    private static final class CheckmarkView extends View {
        private final boolean animated;
        private final Path path = new Path();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final PathMeasure measure = new PathMeasure();
        private float progress = 1f;

        CheckmarkView(Context context, boolean animated) {
            super(context);
            this.animated = animated;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(context, 6));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(0xFF4CD964);
        }

        @Override
        protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            path.reset();
            float w = width;
            float h = height;
            path.moveTo(w * 0.18f, h * 0.52f);
            path.lineTo(w * 0.42f, h * 0.76f);
            path.lineTo(w * 0.84f, h * 0.26f);
            measure.setPath(path, false);
            if (!animated) progress = 1f;
        }

        void startAnimation() {
            if (!animated) return;
            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(700);
            animator.setStartDelay(150);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(animation -> {
                progress = (float) animation.getAnimatedValue();
                invalidate();
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationStart(Animator animation) {
                    progress = 0f;
                    invalidate();
                }
            });
            animator.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            Path partial = new Path();
            measure.getSegment(0, measure.getLength() * progress, partial, true);
            canvas.drawPath(partial, paint);
        }
    }
}
