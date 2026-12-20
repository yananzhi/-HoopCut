package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/** Lime basketball mark matching style.py's ball(): rotated -28 degrees with dark seams. */
final class BallMarkView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    BallMarkView(Context context) {
        super(context);
    }

    BallMarkView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    static void drawBall(Canvas canvas, Paint paint, float cx, float cy, float radius) {
        int save = canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(radius / 50f, radius / 50f);
        canvas.rotate(-28f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Ui.LIME);
        canvas.drawCircle(0, 0, 50f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(0xFF10150D);
        paint.setStrokeWidth(5f);
        canvas.drawLine(0, -50, 0, 50, paint);
        canvas.drawLine(-50, 0, 50, 0, paint);
        Path path = new Path();
        for (int s = -1; s <= 1; s += 2) {
            path.reset();
            path.moveTo(32 * s, -39);
            path.cubicTo(11 * s, -17, 11 * s, 17, 32 * s, 39);
            canvas.drawPath(path, paint);
        }
        paint.setStrokeCap(Paint.Cap.BUTT);
        canvas.restoreToCount(save);
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float radius = Math.min(getWidth(), getHeight()) / 2f * 0.96f;
        drawBall(canvas, paint, cx, cy, radius);
    }
}
