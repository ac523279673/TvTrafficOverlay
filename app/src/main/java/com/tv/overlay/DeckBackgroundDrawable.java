package com.tv.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

/**
 * 信号舱底景：哑光近黑底 + 左上橙光 + 右下薄荷光 + 极淡网格，不含毛玻璃/模糊。
 */
public class DeckBackgroundDrawable extends Drawable {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float gridStep;

    private LinearGradient base;
    private RadialGradient orangeGlow;
    private RadialGradient mintGlow;
    private int cachedW;
    private int cachedH;

    public DeckBackgroundDrawable(Context ctx) {
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        gridStep = 36f * dm.density;
        line.setStrokeWidth(Math.max(1f, dm.density));
        line.setColor(0x08FFFFFF);
    }

    private void ensure(int w, int h) {
        if (w == cachedW && h == cachedH && base != null) return;
        cachedW = w;
        cachedH = h;
        float fw = Math.max(1, w);
        float fh = Math.max(1, h);
        base = new LinearGradient(0f, 0f, fw * 0.35f, fh,
                new int[]{0xFF090A0C, 0xFF0C0E11, 0xFF07080A},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        orangeGlow = new RadialGradient(fw * 0.08f, 0f, fw * 0.52f,
                new int[]{0x26FF7A45, 0x0AFF7A45, 0x00FF7A45},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        mintGlow = new RadialGradient(fw * 0.96f, fh, fw * 0.5f,
                new int[]{0x1A63E0B3, 0x0663E0B3, 0x0063E0B3},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override
    public void draw(Canvas canvas) {
        int w = getBounds().width();
        int h = getBounds().height();
        if (w <= 0 || h <= 0) return;
        ensure(w, h);

        fill.setShader(base);
        canvas.drawRect(getBounds(), fill);
        fill.setShader(orangeGlow);
        canvas.drawRect(getBounds(), fill);
        fill.setShader(mintGlow);
        canvas.drawRect(getBounds(), fill);
        fill.setShader(null);

        if (gridStep > 1f) {
            for (float x = gridStep; x < w; x += gridStep) {
                canvas.drawLine(x, 0f, x, h, line);
            }
            for (float y = gridStep; y < h; y += gridStep) {
                canvas.drawLine(0f, y, w, y, line);
            }
        }
    }

    @Override
    public void setAlpha(int alpha) {
        fill.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fill.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}