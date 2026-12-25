package com.tv.overlay;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import java.util.Random;

/**
 * 液态玻璃底景：深空暗底 + 多层极光色晕 + 斜向玻璃光带 + 细微磨砂颗粒。
 * 全部用 Canvas 渐变/着色器绘制，不依赖 RenderEffect，Android 4.0 也能跑。
 */
public class LiquidBackgroundDrawable extends Drawable {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint noisePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final BitmapShader noiseShader;

    private LinearGradient baseGradient;
    private LinearGradient sweepGradient;
    private RadialGradient[] glows;
    private int cachedW;
    private int cachedH;
    private final Rect bounds = new Rect();

    public LiquidBackgroundDrawable() {
        Bitmap noise = buildNoise(96);
        noiseShader = new BitmapShader(noise, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        noisePaint.setShader(noiseShader);
    }

    private static Bitmap buildNoise(int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[size * size];
        Random rnd = new Random(20261224L);
        for (int i = 0; i < pixels.length; i++) {
            int v = 190 + rnd.nextInt(66);
            int a = rnd.nextInt(15);
            pixels[i] = Color.argb(a, v, v, v);
        }
        bmp.setPixels(pixels, 0, size, 0, 0, size, size);
        return bmp;
    }

    private void ensureGradients(int w, int h) {
        if (w == cachedW && h == cachedH && glows != null) return;
        cachedW = w;
        cachedH = h;
        float fw = Math.max(1, w);
        float fh = Math.max(1, h);

        baseGradient = new LinearGradient(
                0f, 0f, fw * 0.25f, fh,
                new int[]{0xFF03050B, 0xFF060B15, 0xFF03050B},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);

        // 右上到左下的淡青色玻璃反光带
        sweepGradient = new LinearGradient(
                fw, 0f, 0f, fh,
                new int[]{0x00000000, 0x107FDFFF, 0x064FC3F7, 0x00000000},
                new float[]{0.18f, 0.42f, 0.58f, 0.86f}, Shader.TileMode.CLAMP);

        glows = new RadialGradient[]{
                // 左上：饱和深海蓝
                new RadialGradient(fw * 0.04f, fh * 0.01f, fw * 0.46f,
                        new int[]{0xCC1F8FFF, 0x4D1F8FFF, 0x001F8FFF},
                        new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP),
                // 右上：紫罗兰
                new RadialGradient(fw * 0.97f, fh * 0.02f, fw * 0.42f,
                        new int[]{0xB86B4DFF, 0x386B4DFF, 0x006B4DFF},
                        new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP),
                // 右侧中部：冰青极光
                new RadialGradient(fw * 1.02f, fh * 0.52f, fw * 0.38f,
                        new int[]{0x9922C8FF, 0x2622C8FF, 0x0022C8FF},
                        new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP),
                // 右下：玫瑰粉
                new RadialGradient(fw * 0.95f, fh * 1.02f, fw * 0.40f,
                        new int[]{0x99FF5C9A, 0x26FF5C9A, 0x00FF5C9A},
                        new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP),
                // 左下：薄荷绿
                new RadialGradient(fw * 0.02f, fh * 1.02f, fw * 0.40f,
                        new int[]{0x8020D6C0, 0x1F20D6C0, 0x0020D6C0},
                        new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP),
                // 中左：淡天蓝补光
                new RadialGradient(fw * 0.24f, fh * 0.58f, fw * 0.34f,
                        new int[]{0x261AB7FF, 0x081AB7FF, 0x001AB7FF},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP)
        };
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        ensureGradients(b.width(), b.height());

        paint.setShader(baseGradient);
        canvas.drawRect(b, paint);

        for (RadialGradient g : glows) {
            paint.setShader(g);
            canvas.drawRect(b, paint);
        }

        paint.setShader(sweepGradient);
        canvas.drawRect(b, paint);

        // 磨砂颗粒：让半透明卡片透出的底色带一点霜面质感
        noisePaint.setShader(noiseShader);
        canvas.drawRect(b, noisePaint);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }

    @Override
    public boolean isStateful() {
        return false;
    }

    @Override
    protected void onBoundsChange(Rect rect) {
        bounds.set(rect);
    }
}