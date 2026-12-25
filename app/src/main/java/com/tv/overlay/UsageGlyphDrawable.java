package com.tv.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * 排行页小图标：统一 1.8dp 线宽、圆头圆角，全 Canvas 绘制，兼容 Android 4.0。
 * 仅用于搜索、时间范围、返回三个静态装饰图标。
 */
class UsageGlyphDrawable extends Drawable {

    static final int SEARCH = 0;
    static final int CLOCK = 1;
    static final int BACK = 2;

    private final int type;
    private final float sizePx;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    UsageGlyphDrawable(Context ctx, int type, int color) {
        this.type = type;
        float density = ctx.getResources().getDisplayMetrics().density;
        sizePx = 18f * density;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f * density);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    public int getIntrinsicWidth() {
        return Math.round(sizePx);
    }

    @Override
    public int getIntrinsicHeight() {
        return Math.round(sizePx);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        float w = b.width();
        float h = b.height();
        if (w <= 0f || h <= 0f) return;
        float s = Math.min(w, h);
        float u = s / 18f;
        float left = b.left + (w - s) / 2f;
        float top = b.top + (h - s) / 2f;
        float cx = left + 9f * u;
        float cy = top + 9f * u;

        if (type == SEARCH) {
            canvas.drawCircle(left + 8f * u, top + 8f * u, 4.9f * u, paint);
            canvas.drawLine(left + 11.6f * u, top + 11.6f * u,
                    left + 15.6f * u, top + 15.6f * u, paint);
        } else if (type == CLOCK) {
            canvas.drawCircle(cx, cy, 6.1f * u, paint);
            canvas.drawLine(cx, cy - 3.3f * u, cx, cy, paint);
            canvas.drawLine(cx, cy, cx + 2.7f * u, cy + 1.6f * u, paint);
        } else {
            canvas.drawLine(left + 14.6f * u, cy, left + 3.5f * u, cy, paint);
            canvas.drawLine(left + 7.5f * u, cy - 4f * u, left + 3.2f * u, cy, paint);
            canvas.drawLine(left + 7.5f * u, cy + 4f * u, left + 3.2f * u, cy, paint);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}