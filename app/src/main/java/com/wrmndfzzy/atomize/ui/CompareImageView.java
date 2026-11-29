package com.wrmndfzzy.atomize.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.wrmndfzzy.atomize.R;

import java.util.Locale;

/**
 * Interactive Braun optical comparison loupe:
 * - Drag the Braun Signal Orange reticle to split-compare original vs quantized output
 * - Pinch-to-zoom (1.0x .. 5.0x) + single-finger pan synchronized across both bitmaps
 * - Double-tap toggles 1.0x <-> 2.5x inspection
 * - Instant backdrop switching (Checkerboard / Dark / Light) for alpha fringe checking
 */
public class CompareImageView extends View {

    public static final int BACKDROP_CHECKER = 0;
    public static final int BACKDROP_DARK = 1;
    public static final int BACKDROP_LIGHT = 2;

    @Nullable
    private Bitmap beforeBitmap;
    @Nullable
    private Bitmap afterBitmap;
    @Nullable
    private float[] afterNormalizedRect;

    private float splitFraction = 0.5f;
    private float zoomScale = 1.0f;
    private float panX = 0f;
    private float panY = 0f;
    private int backdropMode = BACKDROP_CHECKER;

    private boolean draggingDivider = false;
    private float lastTouchX = 0f;
    private float lastTouchY = 0f;

    private final CheckerboardDrawable checkerboard;
    private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF baseImageRect = new RectF();
    private final RectF drawRect = new RectF();
    private final RectF afterDrawRect = new RectF();
    private final Rect srcRect = new Rect();
    private final RectF badgeRect = new RectF();
    private final float density;

    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector gestureDetector;

    public CompareImageView(Context context) {
        this(context, null);
    }

    public CompareImageView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public CompareImageView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        float sp = context.getResources().getDisplayMetrics().scaledDensity;

        int light = ContextCompat.getColor(context, R.color.atom_checker_light);
        int dark = ContextCompat.getColor(context, R.color.atom_checker_dark);
        int accent = ContextCompat.getColor(context, R.color.atom_accent);

        checkerboard = new CheckerboardDrawable(Math.round(10 * density), light, dark);
        dividerPaint.setColor(accent);
        dividerPaint.setStrokeWidth(2.2f * density);

        handleFillPaint.setColor(accent);
        handleStrokePaint.setColor(Color.WHITE);
        handleStrokePaint.setStyle(Paint.Style.STROKE);
        handleStrokePaint.setStrokeWidth(2.2f * density);

        tickPaint.setColor(ContextCompat.getColor(context, R.color.atom_viewfinder_tick));
        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeWidth(1.5f * density);
        tickPaint.setStrokeCap(Paint.Cap.SQUARE);

        chevronPaint.setColor(Color.WHITE);
        chevronPaint.setStrokeWidth(1.9f * density);
        chevronPaint.setStrokeCap(Paint.Cap.ROUND);

        badgeBgPaint.setColor(Color.argb(215, 22, 22, 20));
        badgeTextPaint.setColor(Color.WHITE);
        badgeTextPaint.setTextSize(11.5f * sp);
        badgeTextPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));

        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                float prev = zoomScale;
                zoomScale = Math.max(1.0f, Math.min(5.0f, zoomScale * detector.getScaleFactor()));
                if (Math.abs(zoomScale - prev) > 0.001f) {
                    clampPan();
                    invalidate();
                }
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (zoomScale > 1.15f) {
                    resetZoom();
                } else {
                    zoomScale = 2.5f;
                    float cx = getWidth() / 2f;
                    float cy = getHeight() / 2f;
                    panX = (cx - e.getX()) * 1.2f;
                    panY = (cy - e.getY()) * 1.2f;
                    clampPan();
                    invalidate();
                }
                return true;
            }
        });

        setClickable(true);
    }

    public void setBitmaps(@Nullable Bitmap before, @Nullable Bitmap after) {
        setBitmaps(before, after, null);
    }

    public void setBitmaps(@Nullable Bitmap before, @Nullable Bitmap after, @Nullable float[] trimmedNormRect) {
        this.beforeBitmap = before;
        this.afterBitmap = after;
        this.afterNormalizedRect = (trimmedNormRect != null && trimmedNormRect.length == 4)
                ? trimmedNormRect.clone()
                : null;
        this.splitFraction = 0.5f;
        this.zoomScale = 1.0f;
        this.panX = 0f;
        this.panY = 0f;
        computeBaseImageRect();
        invalidate();
    }

    public void setBackdropMode(int mode) {
        this.backdropMode = mode;
        if (mode == BACKDROP_DARK) {
            tickPaint.setColor(Color.parseColor("#D4D3CC"));
        } else if (mode == BACKDROP_LIGHT) {
            tickPaint.setColor(Color.parseColor("#262622"));
        } else {
            tickPaint.setColor(ContextCompat.getColor(getContext(), R.color.atom_viewfinder_tick));
        }
        invalidate();
    }

    public void resetZoom() {
        zoomScale = 1.0f;
        panX = 0f;
        panY = 0f;
        invalidate();
    }

    public void setSplitFraction(float fraction) {
        this.splitFraction = Math.max(0.03f, Math.min(0.97f, fraction));
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeBaseImageRect();
        clampPan();
    }

    private void computeBaseImageRect() {
        int vw = getWidth();
        int vh = getHeight();
        Bitmap ref = beforeBitmap != null ? beforeBitmap : afterBitmap;
        if (vw <= 0 || vh <= 0 || ref == null || ref.getWidth() <= 0 || ref.getHeight() <= 0) {
            baseImageRect.set(0, 0, vw, vh);
            return;
        }
        float scale = Math.min((float) vw / ref.getWidth(), (float) vh / ref.getHeight());
        float dw = ref.getWidth() * scale;
        float dh = ref.getHeight() * scale;
        float left = (vw - dw) / 2f;
        float top = (vh - dh) / 2f;
        baseImageRect.set(left, top, left + dw, top + dh);
    }

    private void clampPan() {
        if (zoomScale <= 1.01f) {
            panX = 0f;
            panY = 0f;
            return;
        }
        float maxPanX = Math.max(0f, (baseImageRect.width() * zoomScale - getWidth()) / 2f + 24f * density);
        float maxPanY = Math.max(0f, (baseImageRect.height() * zoomScale - getHeight()) / 2f + 24f * density);
        panX = Math.max(-maxPanX, Math.min(maxPanX, panX));
        panY = Math.max(-maxPanY, Math.min(maxPanY, panY));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) {
            return;
        }

        if (backdropMode == BACKDROP_DARK) {
            canvas.drawColor(Color.parseColor("#181816"));
        } else if (backdropMode == BACKDROP_LIGHT) {
            canvas.drawColor(Color.parseColor("#FAFAF6"));
        } else {
            checkerboard.setBounds(0, 0, vw, vh);
            checkerboard.draw(canvas);
        }

        if (baseImageRect.isEmpty()) {
            computeBaseImageRect();
        }

        float cx = baseImageRect.centerX() + panX;
        float cy = baseImageRect.centerY() + panY;
        float scaledW = baseImageRect.width() * zoomScale;
        float scaledH = baseImageRect.height() * zoomScale;
        drawRect.set(cx - scaledW / 2f, cy - scaledH / 2f, cx + scaledW / 2f, cy + scaledH / 2f);

        float splitX = vw * splitFraction;

        // Disable bilinear filtering above 2.4x so pixel-level quantization edges stay razor-inspectable
        bitmapPaint.setFilterBitmap(zoomScale < 2.4f);

        if (beforeBitmap != null && !beforeBitmap.isRecycled()) {
            canvas.save();
            canvas.clipRect(0f, 0f, splitX, vh);
            srcRect.set(0, 0, beforeBitmap.getWidth(), beforeBitmap.getHeight());
            canvas.drawBitmap(beforeBitmap, srcRect, drawRect, bitmapPaint);
            canvas.restore();
        }

        if (afterBitmap != null && !afterBitmap.isRecycled()) {
            canvas.save();
            canvas.clipRect(splitX, 0f, vw, vh);
            srcRect.set(0, 0, afterBitmap.getWidth(), afterBitmap.getHeight());
            if (afterNormalizedRect != null) {
                afterDrawRect.set(
                        drawRect.left + drawRect.width() * afterNormalizedRect[0],
                        drawRect.top + drawRect.height() * afterNormalizedRect[1],
                        drawRect.left + drawRect.width() * afterNormalizedRect[2],
                        drawRect.top + drawRect.height() * afterNormalizedRect[3]
                );
                canvas.drawBitmap(afterBitmap, srcRect, afterDrawRect, bitmapPaint);
            } else {
                canvas.drawBitmap(afterBitmap, srcRect, drawRect, bitmapPaint);
            }
            canvas.restore();
        }

        // Corner viewfinder ticks
        float inset = 8f * density;
        float leg = 11f * density;
        canvas.drawLine(inset, inset, inset + leg, inset, tickPaint);
        canvas.drawLine(inset, inset, inset, inset + leg, tickPaint);
        canvas.drawLine(vw - inset - leg, inset, vw - inset, inset, tickPaint);
        canvas.drawLine(vw - inset, inset, vw - inset, inset + leg, tickPaint);
        canvas.drawLine(inset, vh - inset - leg, inset, vh - inset, tickPaint);
        canvas.drawLine(inset, vh - inset, inset + leg, vh - inset, tickPaint);
        canvas.drawLine(vw - inset - leg, vh - inset, vw - inset, vh - inset, tickPaint);
        canvas.drawLine(vw - inset, vh - inset - leg, vw - inset, vh - inset, tickPaint);

        // Braun Signal Orange split reticle & handle
        canvas.drawLine(splitX, 0f, splitX, vh, dividerPaint);
        float midY = vh / 2f;
        float radius = 14f * density;
        canvas.drawCircle(splitX, midY, radius, handleFillPaint);
        canvas.drawCircle(splitX, midY, radius, handleStrokePaint);

        float arrowOff = 3.8f * density;
        canvas.drawLine(splitX - arrowOff - 3 * density, midY, splitX - arrowOff + 1 * density, midY - 3.8f * density, chevronPaint);
        canvas.drawLine(splitX - arrowOff - 3 * density, midY, splitX - arrowOff + 1 * density, midY + 3.8f * density, chevronPaint);
        canvas.drawLine(splitX + arrowOff + 3 * density, midY, splitX + arrowOff - 1 * density, midY - 3.8f * density, chevronPaint);
        canvas.drawLine(splitX + arrowOff + 3 * density, midY, splitX + arrowOff - 1 * density, midY + 3.8f * density, chevronPaint);

        // Tabular zoom badge when zoomed in
        if (zoomScale > 1.03f) {
            String zoomText = String.format(Locale.ROOT, "%.1f×", zoomScale);
            float tw = badgeTextPaint.measureText(zoomText);
            float padH = 8f * density;
            float bh = 22f * density;
            float bx = 14f * density;
            float by = 14f * density;
            badgeRect.set(bx, by, bx + tw + padH * 2f, by + bh);
            canvas.drawRoundRect(badgeRect, 11f * density, 11f * density, badgeBgPaint);
            Paint.FontMetrics fm = badgeTextPaint.getFontMetrics();
            float baseY = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(zoomText, bx + padH, baseY, badgeTextPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);

        int action = event.getActionMasked();
        if (event.getPointerCount() > 1 || scaleDetector.isInProgress()) {
            draggingDivider = false;
            return true;
        }

        float splitX = getWidth() * splitFraction;
        if (action == MotionEvent.ACTION_DOWN) {
            lastTouchX = event.getX();
            lastTouchY = event.getY();
            // When at 1x, dragging anywhere moves the split reticle; when zoomed, near-reticle drags split, elsewhere pans!
            draggingDivider = (zoomScale <= 1.05f) || (Math.abs(event.getX() - splitX) <= 28f * density);
            if (draggingDivider && getWidth() > 0 && zoomScale <= 1.05f) {
                setSplitFraction(event.getX() / getWidth());
            }
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            float dx = event.getX() - lastTouchX;
            float dy = event.getY() - lastTouchY;
            lastTouchX = event.getX();
            lastTouchY = event.getY();
            if (draggingDivider) {
                if (getWidth() > 0) {
                    setSplitFraction(event.getX() / getWidth());
                }
            } else if (zoomScale > 1.05f) {
                panX += dx;
                panY += dy;
                clampPan();
                invalidate();
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            draggingDivider = false;
            return true;
        }
        return super.onTouchEvent(event);
    }
}
