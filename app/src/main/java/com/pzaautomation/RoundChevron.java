package com.pzaautomation;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Tombol bulat dengan panah ke bawah (buka panel). Digambar sendiri, jadi tajam di semua ukuran layar. */
public class RoundChevron extends View {
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG), fg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int sizePx;

    public RoundChevron(Context c, int bgColor, int fgColor, int sizeDp) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        sizePx = Math.round(sizeDp * d);
        bg.setColor(bgColor);
        fg.setColor(fgColor);
        fg.setStyle(Paint.Style.STROKE);
        fg.setStrokeWidth(2.4f * d);
        fg.setStrokeCap(Paint.Cap.ROUND);
        fg.setStrokeJoin(Paint.Join.ROUND);
        setClickable(true);
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(sizePx, sizePx);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, bg);
        // panah ke bawah, sedikit di atas tengah supaya terlihat seimbang di dalam lingkaran
        path.reset();
        path.moveTo(w * 0.34f, h * 0.43f);
        path.lineTo(w * 0.5f, h * 0.59f);
        path.lineTo(w * 0.66f, h * 0.43f);
        c.drawPath(path, fg);
    }
}
