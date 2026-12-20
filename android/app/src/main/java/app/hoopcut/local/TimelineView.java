package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** Scrub bar with retained-range bands, kept / excluded / focused markers and a white playhead. */
final class TimelineView extends View {
    interface OnSeek {
        void onSeek(long ms);
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<double[]> ranges = new ArrayList<>();
    private final List<Double> marksSec = new ArrayList<>();
    private final List<Double> excludedSec = new ArrayList<>();
    private Double focusSec;
    private long durationMs;
    private long positionMs;
    private boolean dragging;
    private OnSeek listener;

    TimelineView(Context context) {
        super(context);
        setClickable(true);
        setFocusable(true);
        setContentDescription("播放时间轴，绿带为保留区间");
    }

    void setOnSeek(OnSeek listener) {
        this.listener = listener;
    }

    void setDuration(long ms) {
        durationMs = Math.max(0, ms);
        if (positionMs > durationMs) positionMs = durationMs;
        invalidate();
        describe();
    }

    boolean isDragging() {
        return dragging;
    }

    void setPosition(long ms) {
        if (dragging) return;
        ms = Math.max(0, Math.min(Math.max(0, durationMs), ms));
        if (ms == positionMs) return;
        positionMs = ms;
        invalidate();
        describe();
    }

    void setMarks(List<Double> seconds) {
        setHits(seconds, new ArrayList<>(), null);
    }

    void setHits(List<Double> keptSeconds, List<Double> excludedSeconds, Double focusSeconds) {
        marksSec.clear();
        excludedSec.clear();
        if (keptSeconds != null) marksSec.addAll(keptSeconds);
        if (excludedSeconds != null) excludedSec.addAll(excludedSeconds);
        focusSec = focusSeconds;
        invalidate();
    }

    void setRanges(List<double[]> newRanges) {
        ranges.clear();
        if (newRanges != null) ranges.addAll(newRanges);
        invalidate();
    }

    private void describe() {
        setContentDescription("播放进度 " + MainActivity.stampMs(positionMs) + " / " + MainActivity.stampMs(durationMs));
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) width = Ui.dp(getContext(), 300);
        setMeasuredDimension(width, Ui.dp(getContext(), 46));
    }

    private float pad() {
        return Ui.dp(getContext(), 10);
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float radius = Ui.dp(getContext(), 10);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF131A1C);
        canvas.drawRoundRect(0, 0, w, h, radius, radius, paint);

        float p = pad(), x0 = p, x1 = w - p, cy = h / 2f;
        float span = Math.max(1f, x1 - x0);
        // rail
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF344044);
        float trackH = Ui.dp(getContext(), 5);
        canvas.drawRoundRect(x0, cy - trackH / 2f, x1, cy + trackH / 2f, trackH / 2f, trackH / 2f, paint);
        // retained range bands
        if (durationMs > 0) {
            for (double[] r : ranges) {
                float rx1 = x0 + span * (float) Math.max(0, Math.min(1, r[0] * 1000.0 / durationMs));
                float rx2 = x0 + span * (float) Math.max(0, Math.min(1, r[1] * 1000.0 / durationMs));
                if (rx2 - rx1 < Ui.dp(getContext(), 3)) rx2 = rx1 + Ui.dp(getContext(), 3);
                paint.setColor(0x99CDF969);
                float bandH = Ui.dp(getContext(), 9);
                canvas.drawRoundRect(rx1, cy - bandH / 2f, Math.min(x1, rx2), cy + bandH / 2f, bandH / 2f, bandH / 2f, paint);
            }
            // focus tick
            if (focusSec != null) {
                float fx = x0 + span * (float) Math.max(0, Math.min(1, focusSec * 1000.0 / durationMs));
                paint.setColor(0xFFFFFFFF);
                paint.setStrokeWidth(Ui.dp(getContext(), 1.2f));
                canvas.drawLine(fx, cy - Ui.dp(getContext(), 9), fx, cy + Ui.dp(getContext(), 9), paint);
            }
            // excluded markers (hollow) then kept markers (filled)
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1.5f));
            paint.setColor(0xFF8B9AA0);
            for (double s : excludedSec) {
                float x = x0 + span * (float) Math.max(0, Math.min(1, s * 1000.0 / durationMs));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF101315);
                canvas.drawCircle(x, cy, Ui.dp(getContext(), 4.5f), paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(0xFF8B9AA0);
                canvas.drawCircle(x, cy, Ui.dp(getContext(), 4.5f), paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Ui.LIME);
            for (double s : marksSec) {
                float x = x0 + span * (float) Math.max(0, Math.min(1, s * 1000.0 / durationMs));
                canvas.drawCircle(x, cy, Ui.dp(getContext(), 4f), paint);
            }
        }
        // playhead
        float px = x0 + span * (durationMs > 0 ? Math.max(0f, Math.min(1f, positionMs / (float) durationMs)) : 0f);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1.8f));
        paint.setColor(0xFFFFFFFF);
        canvas.drawLine(px, Ui.dp(getContext(), 4), px, cy + Ui.dp(getContext(), 10), paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(px, Ui.dp(getContext(), 5), Ui.dp(getContext(), 2.6f), paint);
        if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 2));
            paint.setColor(Ui.LIME);
            canvas.drawRoundRect(1, 1, w - 1, h - 1, radius, radius, paint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (durationMs <= 0) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                seekTo(event.getX());
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging) seekTo(event.getX());
                return true;
            case MotionEvent.ACTION_UP:
                if (dragging) seekTo(event.getX());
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

    private void seekTo(float x) {
        float p = pad();
        float width = Math.max(1, getWidth() - p * 2);
        float fraction = Math.max(0f, Math.min(1f, (x - p) / width));
        positionMs = Math.round(fraction * durationMs);
        invalidate();
        describe();
        if (listener != null) listener.onSeek(positionMs);
    }
}
