package com.lumi.agentpocket;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/**
 * Motion choreography helpers following Material 3 Emphasized curves & interruptible transitions.
 */
final class Anim {
    // Material 3 Emphasized Decelerate & Standard curves
    static final PathInterpolator EMPHASIZED_DECEL = new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
    static final PathInterpolator STANDARD = new PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f);

    static void layoutChange(ViewGroup container, long durationMs) {
        if (container == null) return;
        AutoTransition t = new AutoTransition();
        t.setDuration(durationMs);
        t.setInterpolator(EMPHASIZED_DECEL);
        TransitionManager.beginDelayedTransition(container, t);
    }

    /**
     * Directional Shared-Axis entrance for peer view switches (Platform <-> Project Timeline).
     * direction > 0 enters from right; direction < 0 enters from left.
     */
    static void sharedAxisEnter(View target, int direction) {
        if (target == null) return;
        Context ctx = target.getContext();
        float offset = Theme.dp(ctx, 26) * (direction >= 0 ? 1f : -1f);
        target.animate().cancel();
        target.setAlpha(0f);
        target.setTranslationX(offset);
        target.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(270)
                .setInterpolator(EMPHASIZED_DECEL)
                .start();
    }

    /**
     * Subtle staggered card entrance (capped to first 6 items to preserve snappy scrolling).
     */
    static void staggerReveal(ViewGroup listContainer, int direction) {
        if (listContainer == null) return;
        Context ctx = listContainer.getContext();
        float dx = Theme.dp(ctx, 14) * (direction >= 0 ? 1f : -1f);
        float dy = Theme.dp(ctx, 10);
        int animCount = 0;
        for (int i = 0; i < listContainer.getChildCount() && animCount < 6; i++) {
            View child = listContainer.getChildAt(i);
            if (child.getLayoutParams() != null && child.getLayoutParams().height <= Theme.dp(ctx, 16)) {
                continue; // skip spacer gaps
            }
            child.animate().cancel();
            child.setAlpha(0f);
            child.setTranslationX(dx);
            child.setTranslationY(dy);
            child.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .translationY(0f)
                    .setStartDelay(animCount * 28L)
                    .setDuration(260)
                    .setInterpolator(EMPHASIZED_DECEL)
                    .start();
            animCount++;
        }
    }

    /**
     * Slide detail screen in from right / out to right.
     */
    static void detailEnter(View detailView) {
        if (detailView == null) return;
        float w = detailView.getWidth() > 0 ? detailView.getWidth() * 0.14f : Theme.dp(detailView.getContext(), 48);
        detailView.animate().cancel();
        detailView.setVisibility(View.VISIBLE);
        detailView.setAlpha(0f);
        detailView.setTranslationX(w);
        detailView.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(240)
                .setInterpolator(EMPHASIZED_DECEL)
                .start();
    }

    static void detailExit(View detailView, Runnable onEnd) {
        if (detailView == null) {
            if (onEnd != null) onEnd.run();
            return;
        }
        float w = detailView.getWidth() > 0 ? detailView.getWidth() * 0.12f : Theme.dp(detailView.getContext(), 36);
        detailView.animate().cancel();
        detailView.animate()
                .alpha(0f)
                .translationX(w)
                .setDuration(180)
                .setInterpolator(STANDARD)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        detailView.animate().setListener(null);
                        detailView.setVisibility(View.GONE);
                        detailView.setAlpha(1f);
                        detailView.setTranslationX(0f);
                        if (onEnd != null) onEnd.run();
                    }
                })
                .start();
    }

    static void animateTextColor(TextView view, int fromColor, int toColor, long durationMs) {
        ValueAnimator va = ValueAnimator.ofObject(new ArgbEvaluator(), fromColor, toColor);
        va.setDuration(durationMs);
        va.setInterpolator(STANDARD);
        va.addUpdateListener(a -> view.setTextColor((Integer) a.getAnimatedValue()));
        va.start();
    }

    static void rotateChevron(View chevron, boolean expanded, boolean animated) {
        if (chevron == null) return;
        float target = expanded ? 180f : 0f;
        if (!animated) {
            chevron.setRotation(target);
            return;
        }
        chevron.animate().rotation(target).setDuration(220).setInterpolator(EMPHASIZED_DECEL).start();
    }

    /**
     * Gentle breathing pulse for live streaming indicator dot.
     */
    static ObjectAnimator startPulse(View dot) {
        if (dot == null) return null;
        ObjectAnimator anim = ObjectAnimator.ofFloat(dot, View.ALPHA, 1.0f, 0.32f);
        anim.setDuration(820);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setInterpolator(STANDARD);
        anim.start();
        return anim;
    }

    static void stopPulse(ObjectAnimator anim, View dot) {
        if (anim != null) anim.cancel();
        if (dot != null) dot.setAlpha(1.0f);
    }

    static void showFloatingPill(View pill, boolean show) {
        if (pill == null) return;
        if (show) {
            if (pill.getVisibility() == View.VISIBLE && pill.getAlpha() > 0.95f) return;
            pill.setVisibility(View.VISIBLE);
            pill.setAlpha(0f);
            pill.setTranslationY(Theme.dp(pill.getContext(), 12));
            pill.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(EMPHASIZED_DECEL).start();
        } else {
            if (pill.getVisibility() != View.VISIBLE) return;
            pill.animate()
                    .alpha(0f)
                    .translationY(Theme.dp(pill.getContext(), 10))
                    .setDuration(150)
                    .setListener(new AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(Animator animation) {
                            pill.animate().setListener(null);
                            pill.setVisibility(View.GONE);
                        }
                    })
                    .start();
        }
    }
}
