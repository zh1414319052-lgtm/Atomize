package com.wrmndfzzy.atomize.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Vector checkerboard backdrop for clearly inspecting alpha transparency in PNG previews.
 */
public final class CheckerboardDrawable extends Drawable {

    private final int cellSizePx;
    private final Paint lightPaint = new Paint();
    private final Paint darkPaint = new Paint();

    public CheckerboardDrawable(int cellSizePx, int lightColor, int darkColor) {
        this.cellSizePx = Math.max(8, cellSizePx);
        this.lightPaint.setColor(lightColor);
        this.darkPaint.setColor(darkColor);
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) {
            return;
        }
        canvas.drawRect(bounds, lightPaint);
        int cols = (bounds.width() + cellSizePx - 1) / cellSizePx;
        int rows = (bounds.height() + cellSizePx - 1) / cellSizePx;
        for (int r = 0; r < rows; r++) {
            int top = bounds.top + r * cellSizePx;
            int bottom = Math.min(bounds.bottom, top + cellSizePx);
            int startCol = (r % 2 == 0) ? 1 : 0;
            for (int c = startCol; c < cols; c += 2) {
                int left = bounds.left + c * cellSizePx;
                int right = Math.min(bounds.right, left + cellSizePx);
                canvas.drawRect(left, top, right, bottom, darkPaint);
            }
        }
    }

    @Override
    public void setAlpha(int alpha) {
        lightPaint.setAlpha(alpha);
        darkPaint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        lightPaint.setColorFilter(colorFilter);
        darkPaint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
