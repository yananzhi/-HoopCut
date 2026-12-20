package app.hoopcut.local;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small vector glyphs matching the desktop icon set, drawn on a 24-unit grid. */
final class GlyphView extends View {
    static final int PLAY = 0, PAUSE = 1, CHECK = 2, FILM = 3, IMAGE = 4, MOTION = 5, LIVE = 6, MUSIC = 7,
            SOUND = 8, MUTE = 9, CHEVRON_RIGHT = 10, CHEVRON_LEFT = 11, GEAR = 12, UNDO = 13, PLUS = 14, CLOSE = 15,
            BACK = 16;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private int glyph;
    private int color;

    GlyphView(Context context, int glyph, int color, int sizeDp) {
        super(context);
        this.glyph = glyph;
        this.color = color;
        int s = Ui.dp(context, sizeDp);
        setLayoutParams(new android.widget.LinearLayout.LayoutParams(s, s));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setGlyph(int glyph) {
        this.glyph = glyph;
        invalidate();
    }

    void setColor(int color) {
        this.color = color;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float size = Math.min(w, h);
        float left = (w - size) / 2f, top = (h - size) / 2f;
        canvas.save();
        canvas.translate(left, top);
        canvas.scale(size / 24f, size / 24f);
        float stroke = 1.7f * 24f / Math.max(1f, size);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setPathEffect(null);
        switch (glyph) {
            case PLAY:
                paint.setStyle(Paint.Style.FILL);
                path.reset(); path.moveTo(7, 4.5f); path.lineTo(19.5f, 12); path.lineTo(7, 19.5f); path.close();
                canvas.drawPath(path, paint); break;
            case PAUSE:
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(new RectF(6, 5, 10, 19), 1, 1, paint);
                canvas.drawRoundRect(new RectF(14, 5, 18, 19), 1, 1, paint); break;
            case CHECK:
                canvas.drawLine(4.5f, 12.5f, 9.5f, 17.5f, paint);
                canvas.drawLine(9.5f, 17.5f, 19.5f, 6.5f, paint); break;
            case FILM:
                rect.set(3, 5, 21, 19); canvas.drawRoundRect(rect, 2, 2, paint);
                canvas.drawLine(7.5f, 5, 7.5f, 19, paint); canvas.drawLine(16.5f, 5, 16.5f, 19, paint);
                canvas.drawLine(3, 9, 7.5f, 9, paint); canvas.drawLine(3, 15, 7.5f, 15, paint);
                canvas.drawLine(16.5f, 9, 21, 9, paint); canvas.drawLine(16.5f, 15, 21, 15, paint); break;
            case IMAGE:
                rect.set(3, 4.5f, 21, 19.5f); canvas.drawRoundRect(rect, 2, 2, paint);
                canvas.drawCircle(8.5f, 9.2f, 1.2f, paint);
                path.reset(); path.moveTo(4.5f, 17); path.lineTo(9.5f, 12.5f); path.lineTo(13, 15.5f);
                path.lineTo(15.5f, 13); path.lineTo(19.5f, 17); canvas.drawPath(path, paint); break;
            case LIVE:
                canvas.drawCircle(12, 12, 8.5f, paint); canvas.drawCircle(12, 12, 4.8f, paint);
                paint.setStyle(Paint.Style.FILL); canvas.drawCircle(12, 12, 1.3f, paint); break;
            case MOTION:
                canvas.drawCircle(12, 12, 8.2f, paint);
                rect.set(7.8f, 7.8f, 16.2f, 16.2f); canvas.drawArc(rect, 30, 150, false, paint);
                paint.setStyle(Paint.Style.FILL); canvas.drawCircle(14.6f, 9.8f, 1.2f, paint); break;
            case MUSIC:
                canvas.drawLine(9, 17, 9, 5, paint); canvas.drawLine(9, 5, 19, 3.5f, paint);
                canvas.drawLine(19, 3.5f, 19, 15, paint);
                canvas.drawOval(new RectF(3.9f, 15, 9.1f, 19.4f), paint);
                canvas.drawOval(new RectF(13.9f, 13, 19.1f, 17.4f), paint); break;
            case SOUND:
                paint.setStyle(Paint.Style.FILL);
                path.reset(); path.moveTo(4, 9.5f); path.lineTo(8, 9.5f); path.lineTo(13, 5); path.lineTo(13, 19);
                path.lineTo(8, 14.5f); path.lineTo(4, 14.5f); path.close(); canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.STROKE);
                rect.set(12.5f, 8.2f, 18f, 15.8f); canvas.drawArc(rect, -60, 120, false, paint);
                rect.set(12.8f, 5.2f, 21.2f, 18.8f); canvas.drawArc(rect, -55, 110, false, paint); break;
            case MUTE:
                paint.setStyle(Paint.Style.FILL);
                path.reset(); path.moveTo(4, 9.5f); path.lineTo(8, 9.5f); path.lineTo(13, 5); path.lineTo(13, 19);
                path.lineTo(8, 14.5f); path.lineTo(4, 14.5f); path.close(); canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawLine(16, 9, 21, 15, paint); canvas.drawLine(21, 9, 16, 15, paint); break;
            case CHEVRON_RIGHT:
                canvas.drawLine(9, 6, 15, 12, paint); canvas.drawLine(15, 12, 9, 18, paint); break;
            case CHEVRON_LEFT:
                canvas.drawLine(15, 6, 9, 12, paint); canvas.drawLine(9, 12, 15, 18, paint); break;
            case GEAR:
                canvas.drawCircle(12, 12, 3.2f, paint); canvas.drawCircle(12, 12, 6.2f, paint);
                for (int k = 0; k < 8; k++) {
                    double a = k * Math.PI / 4;
                    canvas.drawLine(12 + (float) (6.2 * Math.cos(a)), 12 + (float) (6.2 * Math.sin(a)),
                            12 + (float) (8.4 * Math.cos(a)), 12 + (float) (8.4 * Math.sin(a)), paint);
                } break;
            case UNDO:
                rect.set(5, 7, 19, 18); canvas.drawArc(rect, 30, 170, false, paint);
                canvas.drawLine(5.5f, 6.5f, 5.5f, 11, paint); canvas.drawLine(5.5f, 11, 10, 11, paint); break;
            case PLUS:
                canvas.drawLine(12, 5, 12, 19, paint); canvas.drawLine(5, 12, 19, 12, paint); break;
            case CLOSE:
                canvas.drawLine(6, 6, 18, 18, paint); canvas.drawLine(18, 6, 6, 18, paint); break;
            case BACK:
                canvas.drawLine(19, 12, 5, 12, paint); canvas.drawLine(5, 12, 11, 6, paint);
                canvas.drawLine(5, 12, 11, 18, paint); break;
            default:
                canvas.drawCircle(12, 12, 8, paint);
        }
        canvas.restore();
    }
}
