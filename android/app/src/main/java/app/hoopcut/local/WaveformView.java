package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

/** Waveform with a draggable audio-start marker (port of widgets.WaveformView). */
final class WaveformView extends View {
    interface OnStartChanged {
        void onStartChanged(double seconds);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private float[] peaks = new float[0];
    private double duration = 0.01;
    private double start = 0.0;
    private double selectedLen = 0.0;
    private double useLen = 0.0;
    private double fade = 0.0;
    private boolean looped = false;
    private OnStartChanged listener;
    private boolean dragging;

    WaveformView(Context context) {
        super(context);
        setClickable(true);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        describe();
    }

    void setOnStartChanged(OnStartChanged listener) {
        this.listener = listener;
    }

    void setState(float[] peaks, double durationSec, double startSec, double selectedLenSec,
                  double useLenSec, double fadeSec, boolean looped) {
        this.peaks = peaks == null ? new float[0] : peaks;
        this.duration = Math.max(0.01, durationSec);
        this.start = Math.max(0.0, Math.min(this.duration, startSec));
        this.selectedLen = Math.max(0.0, selectedLenSec);
        this.useLen = Math.max(0.0, useLenSec);
        this.fade = Math.max(0.0, fadeSec);
        this.looped = looped;
        describe();
        invalidate();
    }

    private void describe() {
        setContentDescription(String.format(java.util.Locale.US, "音频波形，音频起点 %s，可拖动调整", AudioSettings.fmt(start)));
    }

    private float pad() {
        return Ui.dp(getContext(), 10);
    }

    private double timeAt(float x) {
        float pad = pad();
        float span = Math.max(1f, getWidth() - pad * 2);
        return Math.max(0.0, Math.min(duration, (x - pad) / span * duration));
    }

    private float xAt(double t) {
        float pad = pad();
        float span = Math.max(1f, getWidth() - pad * 2);
        return pad + span * (float) Math.max(0.0, Math.min(1.0, t / duration));
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) w = Ui.dp(getContext(), 300);
        setMeasuredDimension(w, Ui.dp(getContext(), 108));
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float radius = Ui.dp(getContext(), 10);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF131A1C);
        canvas.drawRoundRect(0, 0, w, h, radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1));
        paint.setColor(Ui.LINE);
        canvas.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, radius, radius, paint);

        float left = pad(), span = Math.max(1f, w - left * 2);
        float top = Ui.dp(getContext(), 16), bottom = h - Ui.dp(getContext(), 16);
        float mid = (top + bottom) / 2f, half = (bottom - top) / 2f;
        if (peaks.length == 0) {
            paint.setStrokeWidth(Ui.dp(getContext(), 1));
            paint.setColor(0xFF39464A);
            canvas.drawLine(left, mid, w - left, mid, paint);
            return;
        }
        double selEnd = start + selectedLen;
        double useEnd = start + useLen;
        float xStart = xAt(start), xSelEnd = xAt(selEnd);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x2ECDF969);
        canvas.drawRoundRect(xStart, top - Ui.dp(getContext(), 6), Math.max(xStart + Ui.dp(getContext(), 4), xSelEnd),
                bottom + Ui.dp(getContext(), 6), Ui.dp(getContext(), 6), Ui.dp(getContext(), 6), paint);

        float step = span / peaks.length;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Math.max(Ui.dp(getContext(), 2), step * 0.55f));
        for (int i = 0; i < peaks.length; i++) {
            double t0 = i * duration / peaks.length;
            double t1 = (i + 1) * duration / peaks.length;
            boolean inSel = t1 > start && t0 <= selEnd && (looped || t0 < useEnd + 1e-6);
            paint.setColor(inSel ? Ui.LIME : 0xFF46565B);
            float x = left + span * (i + 0.5f) / peaks.length;
            float amp = Math.max(2f, (float) Math.pow(peaks[i], 0.9) * half);
            canvas.drawLine(x, mid - amp, x, mid + amp, paint);
        }
        if (!looped && useLen + 0.05 < selectedLen) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1.2f));
            paint.setColor(Ui.AMBER);
            paint.setPathEffect(new android.graphics.DashPathEffect(new float[]{Ui.dp(getContext(), 4), Ui.dp(getContext(), 4)}, 0));
            float xu = xAt(useEnd);
            canvas.drawLine(xu, top - Ui.dp(getContext(), 4), xu, bottom + Ui.dp(getContext(), 4), paint);
            paint.setPathEffect(null);
        }
        // start marker + handle
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1.6f));
        paint.setColor(Ui.TEXT);
        canvas.drawLine(xStart, top - Ui.dp(getContext(), 8), xStart, bottom + Ui.dp(getContext(), 4), paint);
        paint.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(xStart - Ui.dp(getContext(), 5), top - Ui.dp(getContext(), 12));
        path.lineTo(xStart + Ui.dp(getContext(), 5), top - Ui.dp(getContext(), 12));
        path.lineTo(xStart, top - Ui.dp(getContext(), 5));
        path.close();
        canvas.drawPath(path, paint);
        // selected range end dot
        paint.setColor(Ui.LIME);
        canvas.drawCircle(xSelEnd, top - Ui.dp(getContext(), 7), Ui.dp(getContext(), 3), paint);
        if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 2));
            paint.setColor(Ui.LIME);
            canvas.drawRoundRect(1, 1, w - 1, h - 1, radius, radius, paint);
        }
    }

    private void updateFrom(float x) {
        double limit = Math.max(0.0, duration - 0.05);
        double value = Math.round(Math.min(limit, timeAt(x)) * 10.0) / 10.0;
        if (Math.abs(value - start) > 1e-9) {
            start = value;
            describe();
            invalidate();
            if (listener != null) listener.onStartChanged(value);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (duration <= 0) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                updateFrom(event.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) updateFrom(event.getX());
                return true;
            case MotionEvent.ACTION_UP:
                if (dragging) updateFrom(event.getX());
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override public boolean performClick() {
        return super.performClick();
    }
}
