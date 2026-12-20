package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Thin lime progress bar used on the task status page. */
final class LimeProgress extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int percent;

    LimeProgress(Context context) {
        super(context);
    }

    void setPercent(int value) {
        value = Math.max(0, Math.min(100, value));
        if (value == percent) return;
        percent = value;
        setContentDescription("进度 " + value + "%");
        invalidate();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(width, Ui.dp(getContext(), 7));
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight(), r = h / 2f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF363B40);
        canvas.drawRoundRect(0, 0, w, h, r, r, paint);
        if (percent > 0) {
            paint.setColor(Ui.LIME);
            float right = Math.max(h, w * percent / 100f);
            canvas.drawRoundRect(0, 0, Math.min(w, right), h, r, r, paint);
        }
    }
}
