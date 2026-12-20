package app.hoopcut.local;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.CheckBox;

/** Real CheckBox (accessibility + toggle semantics) drawn as the design's lime check tile. */
@SuppressLint("AppCompatCustomView") // platform widgets only (no AppCompat dependency).
final class HitCheckBox extends CheckBox {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path check = new Path();

    HitCheckBox(Context context) {
        super(context);
        setButtonDrawable(null);
        setText(null);
        setPadding(0, 0, 0, 0);
        setClickable(true);
        setFocusable(true);
    }

    @Override public void setChecked(boolean checked) {
        super.setChecked(checked);
        invalidate();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = Ui.dp(getContext(), 44);
        int height = getHeight();
        if (height == 0) height = Ui.dp(getContext(), 46);
        setMeasuredDimension(width, MeasureSpec.getSize(heightMeasureSpec) == 0 ? height : MeasureSpec.getSize(heightMeasureSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        float size = Ui.dp(getContext(), 22);
        float left = (getWidth() - size) / 2f, top = (getHeight() - size) / 2f;
        paint.setStyle(Paint.Style.FILL);
        if (isChecked()) {
            paint.setColor(Ui.LIME);
            canvas.drawRoundRect(left, top, left + size, top + size, Ui.dp(getContext(), 6), Ui.dp(getContext(), 6), paint);
            paint.setColor(Ui.PRIMARY_TEXT);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 2.2f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            check.reset();
            check.moveTo(left + size * 0.24f, top + size * 0.52f);
            check.lineTo(left + size * 0.44f, top + size * 0.72f);
            check.lineTo(left + size * 0.78f, top + size * 0.30f);
            canvas.drawPath(check, paint);
        } else {
            paint.setColor(0xFF141B1D);
            canvas.drawRoundRect(left, top, left + size, top + size, Ui.dp(getContext(), 6), Ui.dp(getContext(), 6), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1.6f));
            paint.setColor(0xFF5C6B71);
            float inset = paint.getStrokeWidth() / 2f;
            canvas.drawRoundRect(left + inset, top + inset, left + size - inset, top + size - inset,
                    Ui.dp(getContext(), 5.4f), Ui.dp(getContext(), 5.4f), paint);
        }
        if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 2));
            paint.setColor(Ui.LIME);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawRoundRect(left + Ui.dp(getContext(), 16), top + Ui.dp(getContext(), 8),
                    left + size + Ui.dp(getContext(), 16), top + size + Ui.dp(getContext(), 8), 8, 8, paint);
        }
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.CheckBox");
    }
}
