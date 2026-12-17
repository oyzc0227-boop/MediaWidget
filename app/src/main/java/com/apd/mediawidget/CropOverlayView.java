package com.apd.mediawidget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * 裁切框：在静止画面上叠一个「比例固定、大小可调、可拖动」的矩形，框外压暗。
 *
 * 比例 = 小组件画布比例（4x2 是 2:1、2x2 是 1:1）；大小用 {@link #sizeFactor}
 * （0.25~1，1 = 画面内能放下的最大框）；位置用归一化中心。
 * 真正的裁切在 {@link FrameExtractor#drawCenterCrop} 里按同一套参数执行。
 */
public class CropOverlayView extends View {

    public interface OnCropChange {
        void onCropChanged(float centerX, float centerY, float sizeFactor);
    }

    private static final float MIN_SIZE = 0.25f;
    private static final int NONE = 0;
    private static final int MOVE = 1;
    private static final int CORNER_TL = 2;
    private static final int CORNER_TR = 3;
    private static final int CORNER_BR = 4;
    private static final int CORNER_BL = 5;

    /** 画面实际显示的区域（视频按 fitCenter 摆好后的矩形） */
    private final RectF videoRect = new RectF();
    private final RectF frame = new RectF();
    private final RectF startFrame = new RectF();
    private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float aspect = 2f;
    private float centerX = 0.5f;
    private float centerY = 0.5f;
    private float sizeFactor = 1f;

    private float downX;
    private float downY;
    private float startCenterX;
    private float startCenterY;
    private int mode = NONE;

    private final float touchSlop;
    private final float handleRadius;

    private OnCropChange listener;

    public CropOverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        touchSlop = 24f * density;
        handleRadius = 5f * density;
        scrim.setColor(0xB3000000);
        border.setColor(Color.WHITE);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(1.5f * density);
        handle.setColor(Color.WHITE);
    }

    public void setListener(OnCropChange listener) {
        this.listener = listener;
    }

    public void setVideoRect(RectF rect) {
        videoRect.set(rect);
        layoutFrame();
        invalidate();
    }

    public void setAspect(float value) {
        if (value > 0f) {
            aspect = value;
            layoutFrame();
            invalidate();
        }
    }

    public void setCrop(float cx, float cy, float size) {
        centerX = clamp01(cx);
        centerY = clamp01(cy);
        sizeFactor = clampSize(size);
        layoutFrame();
        invalidate();
    }

    /** 框按比例取「画面内接矩形」，大小由 sizeFactor 决定，位置夹在画面内。 */
    private void layoutFrame() {
        if (videoRect.isEmpty()) {
            frame.setEmpty();
            return;
        }
        float[] size = maxSize();
        float w = size[0] * sizeFactor;
        float h = size[1] * sizeFactor;
        float halfW = w / 2f;
        float halfH = h / 2f;
        float cx = videoRect.left + centerX * videoRect.width();
        float cy = videoRect.top + centerY * videoRect.height();
        // 该方向放不下更大时 min == max，中心自然被钉在 0.5
        cx = Math.min(videoRect.right - halfW, Math.max(videoRect.left + halfW, cx));
        cy = Math.min(videoRect.bottom - halfH, Math.max(videoRect.top + halfH, cy));
        frame.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        // 回写夹紧后的值，保证存盘参数与画面一致
        centerX = (cx - videoRect.left) / videoRect.width();
        centerY = (cy - videoRect.top) / videoRect.height();
    }

    /** 画面内接的最大框（宽, 高），已是画布比例。 */
    private float[] maxSize() {
        float w = videoRect.height() * aspect;
        float h = videoRect.height();
        if (w > videoRect.width()) {
            w = videoRect.width();
            h = w / aspect;
        }
        return new float[]{w, h};
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (frame.isEmpty()) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        canvas.drawRect(0, 0, w, frame.top, scrim);
        canvas.drawRect(0, frame.bottom, w, h, scrim);
        canvas.drawRect(0, frame.top, frame.left, frame.bottom, scrim);
        canvas.drawRect(frame.right, frame.top, w, frame.bottom, scrim);
        canvas.drawRect(frame, border);
        // 四角小圆点，提示可以拖着改大小
        canvas.drawCircle(frame.left, frame.top, handleRadius, handle);
        canvas.drawCircle(frame.right, frame.top, handleRadius, handle);
        canvas.drawCircle(frame.right, frame.bottom, handleRadius, handle);
        canvas.drawCircle(frame.left, frame.bottom, handleRadius, handle);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (frame.isEmpty()) {
                    return false;
                }
                mode = hitTest(event.getX(), event.getY());
                if (mode == NONE) {
                    return false;
                }
                downX = event.getX();
                downY = event.getY();
                startCenterX = centerX;
                startCenterY = centerY;
                startFrame.set(frame);
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mode == NONE) {
                    return false;
                }
                if (mode == MOVE) {
                    centerX = startCenterX + (event.getX() - downX) / videoRect.width();
                    centerY = startCenterY + (event.getY() - downY) / videoRect.height();
                    layoutFrame();
                } else {
                    resizeMode(event.getX(), event.getY());
                }
                invalidate();
                notifyChanged();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = NONE;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                return true;
            default:
                return false;
        }
    }

    private int hitTest(float x, float y) {
        if (near(x, y, frame.left, frame.top)) {
            return CORNER_TL;
        }
        if (near(x, y, frame.right, frame.top)) {
            return CORNER_TR;
        }
        if (near(x, y, frame.right, frame.bottom)) {
            return CORNER_BR;
        }
        if (near(x, y, frame.left, frame.bottom)) {
            return CORNER_BL;
        }
        return frame.contains(x, y) ? MOVE : NONE;
    }

    private boolean near(float x, float y, float px, float py) {
        return Math.abs(x - px) <= touchSlop && Math.abs(y - py) <= touchSlop;
    }

    /** 拖角改大小：对角固定，按比例缩放到手指位置。 */
    private void resizeMode(float x, float y) {
        float[] max = maxSize();
        float maxW = max[0];
        float maxH = max[1];

        float anchorX = (mode == CORNER_TL || mode == CORNER_BL)
                ? startFrame.right : startFrame.left;
        float anchorY = (mode == CORNER_TL || mode == CORNER_TR)
                ? startFrame.bottom : startFrame.top;

        float availW = (mode == CORNER_TL || mode == CORNER_BL)
                ? anchorX - videoRect.left : videoRect.right - anchorX;
        float availH = (mode == CORNER_TL || mode == CORNER_TR)
                ? anchorY - videoRect.top : videoRect.bottom - anchorY;

        float w = Math.abs(x - anchorX);
        float h = Math.abs(y - anchorY);
        // 严格按框比例：取两个方向里更"紧"的那个
        w = Math.min(w, h * aspect);
        w = Math.min(w, Math.min(maxW, Math.min(availW, availH * aspect)));
        w = Math.max(w, maxW * MIN_SIZE);
        float fw = w;
        float fh = w / aspect;

        float left = (mode == CORNER_TL || mode == CORNER_BL) ? anchorX - fw : anchorX;
        float top = (mode == CORNER_TL || mode == CORNER_TR) ? anchorY - fh : anchorY;
        frame.set(left, top, left + fw, top + fh);

        sizeFactor = fw / maxW;
        centerX = (left + fw / 2f - videoRect.left) / videoRect.width();
        centerY = (top + fh / 2f - videoRect.top) / videoRect.height();
    }

    private void notifyChanged() {
        if (listener != null) {
            listener.onCropChanged(centerX, centerY, sizeFactor);
        }
    }

    private static float clamp01(float v) {
        return Math.min(1f, Math.max(0f, v));
    }

    private static float clampSize(float v) {
        return Math.min(1f, Math.max(MIN_SIZE, v));
    }
}
