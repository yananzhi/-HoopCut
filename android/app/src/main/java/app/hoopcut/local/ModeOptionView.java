package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One selectable capture-mode row (自动识别 / 固定机位 / 移动跟拍). */
final class ModeOptionView extends LinearLayout {
    private final TextView title;
    private final TextView subtitle;
    private final RadioDot dot;
    private boolean active;

    ModeOptionView(Context context, String label, String description, Runnable onClick) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Ui.dp(context, 14), 0, Ui.dp(context, 10), 0);
        setMinimumHeight(Ui.dp(context, 50));
        setClickable(true);
        setFocusable(true);

        title = Ui.text(context, label, 14, 0xFFD6DCE1, true);
        subtitle = Ui.text(context, description, 12, 0xFF919AA4, false);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        dot = new RadioDot(context);

        addView(title, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        LayoutParams subParams = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        subParams.leftMargin = Ui.dp(context, 12);
        addView(subtitle, subParams);
        LayoutParams dotParams = new LayoutParams(Ui.dp(context, 20), Ui.dp(context, 20));
        dotParams.leftMargin = Ui.dp(context, 8);
        addView(dot, dotParams);

        setOnClickListener(v -> onClick.run());
        setActive(false);
    }

    void setActive(boolean value) {
        active = value;
        Context context = getContext();
        title.setTextColor(value ? Ui.LIME : 0xFFD6DCE1);
        subtitle.setTextColor(value ? 0xFFADC48A : 0xFF919AA4);
        dot.setActive(value);
        GradientDrawable background = Ui.round(value ? 0xFF293122 : 0xFF202429, Ui.dp(context, 11),
                Ui.dp(context, 1), value ? 0xFFA4CE51 : 0xFF30353B);
        setBackground(background);
        setContentDescription(title.getText() + "，" + subtitle.getText() + (value ? "，已选中" : ""));
    }

    boolean isActive() {
        return active;
    }

    static final class RadioDot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean active;

        RadioDot(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setActive(boolean value) {
            active = value;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Ui.dp(getContext(), 7);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1.3f));
            paint.setColor(active ? Ui.LIME : 0xFF67727D);
            canvas.drawCircle(cx, cy, r - paint.getStrokeWidth() / 2f, paint);
            if (active) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Ui.LIME);
                canvas.drawCircle(cx, cy, Ui.dp(getContext(), 3), paint);
            }
        }
    }
}
