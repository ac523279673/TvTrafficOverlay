package com.tv.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

/** 舞台/预览底：圆角近黑面 + 细网格 + 细描边；全 Canvas 绘制，兼容 Android 4.0。 */
public class DeckGridDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF rect = new RectF();
    private final float radius;
    private final float gridStep;

    public DeckGridDrawable(Context ctx) {
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        radius = 8f * dm.density;
        gridStep = 22f * dm.density;
        fill.setColor(0xFF07090B);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, dm.density));
        stroke.setColor(0xFF222830);
        grid.setStrokeWidth(Math.max(1f, dm.density * 0.8f));
        grid.setColor(0x0AFFFFFF);
    }

    @Override
    public void draw(Canvas canvas) {
        RectF r = rect;
        r.set(getBounds());
        if (r.width() <= 0f || r.height() <= 0f) return;
        clip.reset();
        clip.addRoundRect(r, radius, radius, Path.Direction.CW);

        canvas.drawRoundRect(r, radius, radius, fill);
        int save = canvas.save();
        canvas.clipPath(clip);
        for (float x = r.left + gridStep; x < r.right; x += gridStep) {
            canvas.drawLine(x, r.top, x, r.bottom, grid);
        }
        for (float y = r.top + gridStep; y < r.bottom; y += gridStep) {
            canvas.drawLine(r.left, y, r.right, y, grid);
        }
        canvas.restoreToCount(save);
        canvas.drawRoundRect(r, radius, radius, stroke);
    }

    @Override
    public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
        stroke.setAlpha(alpha);
        grid.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fill.setColorFilter(colorFilter);
        stroke.setColorFilter(colorFilter);
        grid.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}