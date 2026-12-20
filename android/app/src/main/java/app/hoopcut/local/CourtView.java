package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/** Painted basket court + shot arc for the import card (port of style.py's Court widget). */
final class CourtView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final Path arc = new Path();
    private final DashPathEffect dash = new DashPathEffect(new float[]{7.5f, 7f}, 0f);
    private final float radius;
    private Shader gradient;
    private int gradientW, gradientH;

    CourtView(Context context) {
        super(context);
        radius = Ui.dp(context, 16);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && (w != gradientW || h != gradientH)) {
            gradientW = w;
            gradientH = h;
            gradient = new RadialGradient(w * 0.5f, h * 0.29f, Math.max(w * 0.72f, h * 0.5f),
                    new int[]{0xFF253029, 0xFF181E20, 0xFF14191D}, new float[]{0f, 0.65f, 1f},
                    Shader.TileMode.CLAMP);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        clip.reset();
        clip.addRoundRect(0, 0, w, h, radius, radius, Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(clip);

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(gradient);
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // Faint court markings.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setColor(0xFF27302E);
        paint.setStrokeWidth(Ui.dp(getContext(), 1.4f));
        oval(canvas, w * 0.5f, h * 1.12f, w * 0.58f, h * 0.36f);
        oval(canvas, w * 0.5f, h * 1.12f, w * 0.26f, h * 0.19f);
        canvas.drawLine(w * 0.5f, h * 0.76f, w * 0.5f, h, paint);
        canvas.drawLine(0, h * 0.70f, w, h * 0.70f, paint);

        // Shot artwork: design units follow style.py, scaled to the card.
        float k = Math.min(w / 430f, h / 250f);
        canvas.save();
        canvas.translate(w * 0.5f, h * 0.295f);
        canvas.scale(k, k);
        paint.setStrokeCap(Paint.Cap.ROUND);

        paint.setColor(0xFF829286);
        paint.setStrokeWidth(2.4f);
        paint.setPathEffect(dash);
        arc.reset();
        arc.moveTo(-123, 29);
        arc.cubicTo(-79, -57, 7, -76, 55, 5);
        canvas.drawPath(arc, paint);
        paint.setPathEffect(null);

        paint.setColor(0xFF8A998D);
        paint.setStrokeWidth(2.5f);
        canvas.drawRoundRect(39, -29, 110, 13, 5, 5, paint);
        paint.setStrokeWidth(2f);
        canvas.drawRoundRect(62, -8, 87, 12, 2, 2, paint);

        paint.setColor(0xFF96A498);
        paint.setStrokeWidth(1.7f);
        paint.setStrokeCap(Paint.Cap.BUTT);
        for (int j = 0; j < 5; j++) {
            canvas.drawLine(30 + 12 * j, 12, 51 + 6 * j, 41, paint);
            canvas.drawLine(42 + 12 * j, 12, 45 + 6 * j, 41, paint);
        }

        paint.setColor(Ui.LIME);
        paint.setStrokeWidth(4f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(25, 12, 94, 12, paint);

        BallMarkView.drawBall(canvas, paint, -33, -32, 29);
        canvas.restore();
        canvas.restoreToCount(save);

        // Border last so it stays crisp above the fill.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1.4f));
        paint.setColor(0xFF333B3C);
        float inset = paint.getStrokeWidth() / 2f;
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, radius, radius, paint);
    }

    private void oval(Canvas canvas, float cx, float cy, float rx, float ry) {
        canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paint);
    }
}
