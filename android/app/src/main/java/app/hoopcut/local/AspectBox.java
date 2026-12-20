package app.hoopcut.local;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/** Letterboxes its single child (the video TextureView) inside whatever box the layout gives it. */
final class AspectBox extends FrameLayout {
    private float aspect = 16f / 9f;
    private int maxHeightPx;

    AspectBox(Context context) {
        super(context);
        setClipToOutline(true);
    }

    void setAspect(float width, float height) {
        if (width > 0 && height > 0) {
            aspect = width / height;
            requestLayout();
        }
    }

    void setMaxHeight(int px) {
        if (maxHeightPx != px) {
            maxHeightPx = px;
            requestLayout();
        }
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) width = Ui.dp(getContext(), 320);
        int height;
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            height = MeasureSpec.getSize(heightMeasureSpec);
        } else {
            height = Math.round(width / aspect);
            if (maxHeightPx > 0) height = Math.min(height, maxHeightPx);
            height = Math.max(height, Ui.dp(getContext(), 96));
            height = resolveSize(height, heightMeasureSpec);
        }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), height);
        if (getChildCount() > 0) {
            View child = getChildAt(0);
            int childW, childH;
            if (width / (float) Math.max(1, height) > aspect) {
                childH = height;
                childW = Math.max(1, Math.min(width, Math.round(height * aspect)));
            } else {
                childW = width;
                childH = Math.max(1, Math.min(height, Math.round(width / aspect)));
            }
            child.measure(MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (getChildCount() > 0) {
            View child = getChildAt(0);
            int w = right - left, h = bottom - top;
            int cw = child.getMeasuredWidth(), ch = child.getMeasuredHeight();
            int x = (w - cw) / 2, y = (h - ch) / 2;
            child.layout(x, y, x + cw, y + ch);
        }
    }
}
