package com.wrmndfzzy.atomize.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.wrmndfzzy.atomize.R;

/**
 * Draws crisp L-shaped Braun optical viewfinder corner crop marks over the PNG preview well.
 * Non-interactive overlay; automatically adapts contrast when the user switches to dark backdrop.
 */
public class OpticalViewfinderOverlay extends View {

    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private boolean omitTopRight = true;

    public OpticalViewfinderOverlay(Context context) {
        this(context, null);
    }

    public OpticalViewfinderOverlay(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public OpticalViewfinderOverlay(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        tickPaint.setColor(ContextCompat.getColor(context, R.color.atom_viewfinder_tick));
        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeWidth(1.5f * density);
        tickPaint.setStrokeCap(Paint.Cap.SQUARE);
        setClickable(false);
        setFocusable(false);
    }

    public void setTickColor(@ColorInt int color) {
        tickPaint.setColor(color);
        invalidate();
    }

    public void setOmitTopRight(boolean omit) {
        if (this.omitTopRight != omit) {
            this.omitTopRight = omit;
            invalidate();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float inset = 9f * density;
        float leg = 13f * density;
        float left = inset;
        float top = inset;
        float right = w - inset;
        float bottom = h - inset;

        // Top-left L
        canvas.drawLine(left, top, left + leg, top, tickPaint);
        canvas.drawLine(left, top, left, top + leg, tickPaint);

        // Top-right L (omitted when the backdrop toggle pill occupies top-right)
        if (!omitTopRight) {
            canvas.drawLine(right - leg, top, right, top, tickPaint);
            canvas.drawLine(right, top, right, top + leg, tickPaint);
        }

        // Bottom-left L
        canvas.drawLine(left, bottom - leg, left, bottom, tickPaint);
        canvas.drawLine(left, bottom, left + leg, bottom, tickPaint);

        // Bottom-right L
        canvas.drawLine(right - leg, bottom, right, bottom, tickPaint);
        canvas.drawLine(right, bottom - leg, right, bottom, tickPaint);
    }
}
