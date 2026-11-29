package com.wrmndfzzy.atomize.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;

import com.wrmndfzzy.atomize.R;

/**
 * Tactile Braun-style mechanical rocker segmented selector.
 * Renders a recessed matte well, faint hairlines between unselected keys, and a raised
 * ivory keycap with a 6dp Braun Signal Orange LED dot that smoothly glides between segments.
 * Interruptible mid-flight and respects system ANIMATOR_DURATION_SCALE == 0.
 */
public class TactileSegmentedControl extends View {

    public interface OnSegmentSelectedListener {
        void onSegmentSelected(int index, boolean fromUser);
    }

    private String[] labels = new String[0];
    private int selectedIndex = 0;
    private float animatedIndex = 0f;
    private boolean showLedDot = true;

    @Nullable
    private ValueAnimator slideAnimator;
    @Nullable
    private OnSegmentSelectedListener listener;

    private final float density;
    private final float scaledDensity;

    private final Paint trackFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ledPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint inactiveTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();
    private final RectF shadowRect = new RectF();

    public TactileSegmentedControl(Context context) {
        this(context, null);
    }

    public TactileSegmentedControl(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public TactileSegmentedControl(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;

        trackFillPaint.setColor(ContextCompat.getColor(context, R.color.atom_surface_variant));
        trackFillPaint.setStyle(Paint.Style.FILL);

        trackStrokePaint.setColor(ContextCompat.getColor(context, R.color.atom_outline_strong));
        trackStrokePaint.setStyle(Paint.Style.STROKE);
        trackStrokePaint.setStrokeWidth(1f * density);

        dividerPaint.setColor(ContextCompat.getColor(context, R.color.atom_outline_strong));
        dividerPaint.setAlpha(155);
        dividerPaint.setStrokeWidth(1f * density);

        thumbShadowPaint.setColor(Color.argb(36, 20, 20, 18));
        thumbShadowPaint.setStyle(Paint.Style.FILL);

        thumbFillPaint.setColor(ContextCompat.getColor(context, R.color.atom_surface_elevated));
        thumbFillPaint.setStyle(Paint.Style.FILL);

        thumbStrokePaint.setColor(ContextCompat.getColor(context, R.color.atom_outline_strong));
        thumbStrokePaint.setStyle(Paint.Style.STROKE);
        thumbStrokePaint.setStrokeWidth(1f * density);

        int accent = ContextCompat.getColor(context, R.color.atom_accent);
        ledPaint.setColor(accent);
        ledPaint.setStyle(Paint.Style.FILL);

        activeTextPaint.setColor(accent);
        activeTextPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        activeTextPaint.setTextSize(13.5f * scaledDensity);
        activeTextPaint.setTextAlign(Paint.Align.LEFT);

        inactiveTextPaint.setColor(ContextCompat.getColor(context, R.color.atom_text_secondary));
        inactiveTextPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        inactiveTextPaint.setTextSize(13.5f * scaledDensity);
        inactiveTextPaint.setTextAlign(Paint.Align.CENTER);

        setClickable(true);
        setFocusable(true);
    }

    public void setSegments(@NonNull String[] segmentLabels) {
        this.labels = segmentLabels.clone();
        if (selectedIndex >= labels.length) {
            selectedIndex = Math.max(0, labels.length - 1);
            animatedIndex = selectedIndex;
        }
        updateAccessibilityLabel();
        invalidate();
    }

    public void setShowLedDot(boolean show) {
        this.showLedDot = show;
        invalidate();
    }

    public void setOnSegmentSelectedListener(@Nullable OnSegmentSelectedListener listener) {
        this.listener = listener;
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public void setSelectedIndex(int index, boolean animate, boolean notifyListener) {
        if (labels.length == 0) {
            return;
        }
        int clamped = Math.max(0, Math.min(labels.length - 1, index));
        boolean changed = (clamped != selectedIndex);
        selectedIndex = clamped;
        updateAccessibilityLabel();

        if (slideAnimator != null) {
            slideAnimator.cancel();
            slideAnimator = null;
        }

        if (animate && isAnimationEnabled()) {
            float start = animatedIndex;
            float end = clamped;
            if (Math.abs(end - start) > 0.001f) {
                slideAnimator = ValueAnimator.ofFloat(start, end);
                slideAnimator.setDuration(200L);
                slideAnimator.setInterpolator(new FastOutSlowInInterpolator());
                slideAnimator.addUpdateListener(anim -> {
                    animatedIndex = (float) anim.getAnimatedValue();
                    invalidate();
                });
                slideAnimator.start();
            } else {
                animatedIndex = end;
                invalidate();
            }
        } else {
            animatedIndex = clamped;
            invalidate();
        }

        if (notifyListener && changed && listener != null) {
            listener.onSegmentSelected(selectedIndex, true);
        }
    }

    private boolean isAnimationEnabled() {
        try {
            float scale = Settings.Global.getFloat(
                    getContext().getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
            );
            return scale > 0f;
        } catch (Exception e) {
            return true;
        }
    }

    private void updateAccessibilityLabel() {
        if (labels.length > 0 && selectedIndex >= 0 && selectedIndex < labels.length) {
            setContentDescription(labels[selectedIndex]);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (slideAnimator != null) {
            slideAnimator.cancel();
            slideAnimator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || labels.length == 0) {
            return;
        }

        float saveAlpha = isEnabled() ? 1f : 0.55f;
        if (saveAlpha < 1f) {
            canvas.saveLayerAlpha(0, 0, w, h, Math.round(saveAlpha * 255));
        }

        float halfStroke = 0.5f * density;
        float outerRadius = 8f * density;
        trackRect.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke);
        canvas.drawRoundRect(trackRect, outerRadius, outerRadius, trackFillPaint);
        canvas.drawRoundRect(trackRect, outerRadius, outerRadius, trackStrokePaint);

        int count = labels.length;
        float inset = 3.5f * density;
        float innerWidth = w - inset * 2f;
        float segW = innerWidth / count;

        // Draw subtle vertical hairlines between unselected adjacent segments
        float divTop = h * 0.25f;
        float divBottom = h * 0.75f;
        for (int i = 1; i < count; i++) {
            float distToThumbLeft = Math.abs(i - animatedIndex);
            float distToThumbRight = Math.abs(i - (animatedIndex + 1f));
            float minDist = Math.min(distToThumbLeft, distToThumbRight);
            if (minDist > 0.22f) {
                float dx = inset + i * segW;
                canvas.drawLine(dx, divTop, dx, divBottom, dividerPaint);
            }
        }

        // Draw raised mechanical ivory keycap with subtle lower contact shadow
        float thumbLeft = inset + animatedIndex * segW;
        float thumbRight = thumbLeft + segW;
        float thumbTop = inset;
        float thumbBottom = h - inset - 0.5f * density;
        float thumbRadius = 6f * density;

        shadowRect.set(thumbLeft, thumbTop + 1.5f * density, thumbRight, thumbBottom + 1.5f * density);
        canvas.drawRoundRect(shadowRect, thumbRadius, thumbRadius, thumbShadowPaint);

        thumbRect.set(thumbLeft, thumbTop, thumbRight, thumbBottom);
        canvas.drawRoundRect(thumbRect, thumbRadius, thumbRadius, thumbFillPaint);
        canvas.drawRoundRect(thumbRect, thumbRadius, thumbRadius, thumbStrokePaint);

        // Draw segment labels & Braun Signal Orange LED dot inside active key
        Paint.FontMetrics fmActive = activeTextPaint.getFontMetrics();
        float baselineActive = (h - fmActive.bottom - fmActive.top) / 2f;
        Paint.FontMetrics fmInactive = inactiveTextPaint.getFontMetrics();
        float baselineInactive = (h - fmInactive.bottom - fmInactive.top) / 2f;

        float dotRadius = 3.2f * density;
        float dotGap = 5.5f * density;

        for (int i = 0; i < count; i++) {
            float segCenterX = inset + (i + 0.5f) * segW;
            String text = labels[i];
            boolean isActive = (i == selectedIndex);
            if (isActive) {
                float textW = activeTextPaint.measureText(text);
                if (showLedDot) {
                    float totalW = dotRadius * 2f + dotGap + textW;
                    float startX = segCenterX - totalW / 2f;
                    float dotCx = startX + dotRadius;
                    float dotCy = h / 2f;
                    canvas.drawCircle(dotCx, dotCy, dotRadius, ledPaint);
                    canvas.drawText(text, startX + dotRadius * 2f + dotGap, baselineActive, activeTextPaint);
                } else {
                    float startX = segCenterX - textW / 2f;
                    canvas.drawText(text, startX, baselineActive, activeTextPaint);
                }
            } else {
                canvas.drawText(text, segCenterX, baselineInactive, inactiveTextPaint);
            }
        }

        if (saveAlpha < 1f) {
            canvas.restore();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || labels.length == 0) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            int w = getWidth();
            if (w > 0) {
                float x = Math.max(0f, Math.min(w - 1f, event.getX()));
                int idx = Math.min(labels.length - 1, (int) (x / (w / (float) labels.length)));
                if (idx != selectedIndex) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                setSelectedIndex(idx, true, true);
                performClick();
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
