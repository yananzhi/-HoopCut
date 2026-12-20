package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/** Integer slider styled like style.py's QSlider (thin track, lime fill and round handle). */
final class LimeSlider extends View {
    interface OnChange {
        void onChanged(int value);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int min, max;
    private int value;
    private OnChange listener;

    LimeSlider(Context context, int min, int max, int value) {
        super(context);
        this.min = min;
        this.max = max;
        this.value = Math.max(min, Math.min(max, value));
        setClickable(true);
        setFocusable(true);
    }

    void setListener(OnChange listener) {
        this.listener = listener;
    }

    int getValue() {
        return value;
    }

    void setValue(int next) {
        next = Math.max(min, Math.min(max, next));
        if (next == value) return;
        value = next;
        invalidate();
        if (listener != null) listener.onChanged(value);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) width = Ui.dp(getContext(), 260);
        setMeasuredDimension(width, Ui.dp(getContext(), 32));
    }

    private float pad() {
        return Ui.dp(getContext(), 9);
    }

    private float thumbX() {
        float p = pad();
        float width = Math.max(1, getWidth() - p * 2);
        return p + width * (value - min) / (float) (max - min);
    }

    @Override protected void onDraw(Canvas canvas) {
        float p = pad(), cy = getHeight() / 2f, track = Ui.dp(getContext(), 5), r = track / 2f;
        float x0 = p, x1 = getWidth() - p, tx = thumbX();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF3B4047);
        canvas.drawRoundRect(x0, cy - r, x1, cy + r, r, r, paint);
        paint.setColor(Ui.LIME_TRACK);
        canvas.drawRoundRect(x0, cy - r, Math.max(x0 + track, tx), cy + r, r, r, paint);
        paint.setColor(Ui.LIME_THUMB);
        canvas.drawCircle(tx, cy, Ui.dp(getContext(), 8), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1));
        paint.setColor(0xFF15181C);
        canvas.drawCircle(tx, cy, Ui.dp(getContext(), 8), paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                update(event.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                update(event.getX());
                return true;
            case MotionEvent.ACTION_UP:
                update(event.getX());
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    private void update(float x) {
        float p = pad();
        float width = Math.max(1, getWidth() - p * 2);
        float fraction = Math.max(0f, Math.min(1f, (x - p) / width));
        setValue(Math.round(min + fraction * (max - min)));
    }
}
