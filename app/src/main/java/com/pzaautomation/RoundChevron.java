package com.pzaautomation;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Round button with a down arrow (opens the panel). Drawn in code, so it is sharp on every screen. */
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
        // the arrow sits a little above the middle, which looks centred inside a circle
        path.reset();
        path.moveTo(w * 0.34f, h * 0.43f);
        path.lineTo(w * 0.5f, h * 0.59f);
        path.lineTo(w * 0.66f, h * 0.43f);
        c.drawPath(path, fg);
    }
}
