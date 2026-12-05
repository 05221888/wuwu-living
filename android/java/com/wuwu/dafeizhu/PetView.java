package com.wuwu.dafeizhu;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.HashMap;

/**
 * 把引擎的姿态层叠画出来（画布是整个窗口，猪身靠 padX/padTop 定位）。
 * 绘制顺序和电脑版一致：新姿态垫底、旧姿态盖在上面淡出，过渡中不会整体发虚。
 */
public class PetView extends View {

    public final PetEngine E;
    private final HashMap<String, Bitmap> imgs = new HashMap<>();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF dst = new RectF();

    public PetView(Context c, PetEngine e) {
        super(c);
        E = e;
        setLayerType(LAYER_TYPE_HARDWARE, null);
        paint.setAntiAlias(true);
    }

    public void put(String name, Bitmap b) {
        if (b != null) imgs.put(name, b);
    }

    @Override protected void onDraw(Canvas c) {
        final int size = E.size;
        final float[] x = E.xform();
        final float baseAlpha = x[PetEngine.ALPHA];
        c.save();
        c.translate(E.padX, E.padTop);
        // 权重最高的那层先以整体不透明度铺底：两张图叠化时背景不会从中间透出来（否则会显暗）
        int base = -1;
        float best = -1f;
        for (int i = 0; i < E.layers.size(); i++) {
            float a = E.layers.get(i).a;
            if (a > best) { best = a; base = i; }
        }
        if (base >= 0) drawLayer(c, E.layers.get(base), baseAlpha, size, x);
        for (int i = E.layers.size() - 1; i >= 0; i--) {
            if (i == base) continue;
            PetEngine.Layer L = E.layers.get(i);
            drawLayer(c, L, L.a * baseAlpha, size, x);
        }
        c.restore();
    }

    private void drawLayer(Canvas c, PetEngine.Layer L, float alpha, int size, float[] x) {
        Bitmap b = imgs.get(L.name);
        if (b == null) return;
        float a = Math.min(1f, alpha);
        if (a <= 0.004f) return;
        paint.setAlpha((int) (a * 255));

        float bw = b.getWidth(), bh = b.getHeight();
        float ar = bw / bh;
        float dw = ar < 1 ? size * ar : size;
        float dh = ar < 1 ? size : size / ar;

        c.save();
        c.translate(size * x[PetEngine.PX], size * x[PetEngine.PY] + x[PetEngine.TY]);
        c.rotate(x[PetEngine.ROT]);
        c.scale(x[PetEngine.SX] * L.flip * L.k, x[PetEngine.SY] * L.k);
        float l = -size * x[PetEngine.PX] + (size - dw) / 2f;
        float t = -size * x[PetEngine.PY] + (size - dh) / 2f;
        dst.set(l, t, l + dw, t + dh);
        c.drawBitmap(b, null, dst, paint);
        c.restore();
    }
}
