package com.wrmndfzzy.atomize.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.wrmndfzzy.atomize.R;

/**
 * Braun precision horizontal palette swatch bar visualizing up to 8 genuine dominant colors
 * extracted from the quantized image palette.
 */
public class PaletteSwatchBarView extends View {

    private int[] colors = new int[0];
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF rect = new RectF();
    private final float density;

    public PaletteSwatchBarView(Context context) {
        this(context, null);
    }

    public PaletteSwatchBarView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PaletteSwatchBarView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        borderPaint.setColor(ContextCompat.getColor(context, R.color.atom_outline_strong));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(1f * density);

        dividerPaint.setColor(ContextCompat.getColor(context, R.color.atom_surface));
        dividerPaint.setStrokeWidth(1f * density);
    }

    public void setSwatchColors(@Nullable int[] argbColors) {
        if (argbColors == null || argbColors.length == 0) {
            this.colors = new int[0];
            setVisibility(GONE);
        } else {
            this.colors = argbColors.clone();
            setVisibility(VISIBLE);
        }
        invalidate();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0 || colors.length == 0) {
            return;
        }
        float radius = 4f * density;
        float half = 0.5f * density;
        rect.set(half, half, w - half, h - half);

        clipPath.reset();
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW);

        canvas.save();
        canvas.clipPath(clipPath);
        float segW = w / (float) colors.length;
        for (int i = 0; i < colors.length; i++) {
            fillPaint.setColor(0xFF000000 | (colors[i] & 0x00FFFFFF));
            canvas.drawRect(i * segW, 0f, (i + 1) * segW + 0.5f, h, fillPaint);
            if (i > 0) {
                canvas.drawLine(i * segW, 0f, i * segW, h, dividerPaint);
            }
        }
        canvas.restore();

        canvas.drawRoundRect(rect, radius, radius, borderPaint);
    }
}
