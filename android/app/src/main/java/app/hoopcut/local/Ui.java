package app.hoopcut.local;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Palette, drawable factories and widget builders shared by the UI 1.0 Android screens. */
final class Ui {
    // Design tokens (page 13).
    static final int BG = 0xFF101315;
    static final int PANEL = 0xFF1B2023;
    static final int PANEL_2 = 0xFF20282A;
    static final int PANEL_STROKE = 0xFF2A3336;
    static final int LINE = 0xFF2A3336;
    static final int TEXT = 0xFFF5F6F7;
    static final int DIM = 0xFFAAB5BC;
    static final int DIM2 = 0xFF7D8A90;
    static final int LIME = 0xFFCDF969;
    static final int LIME_PRESSED = 0xFFB4DF54;
    static final int LIME_SOFT = 0xFF26311F;
    static final int LIME_EDGE = 0xFF6F8B3D;
    static final int AMBER = 0xFFFFBF70;
    static final int AMBER_SOFT = 0xFF2A2118;
    static final int BLUE = 0xFFA9D7FF;
    static final int BLUE_SOFT = 0xFF1D2D3C;
    static final int RED = 0xFFFF8F7A;

    // Legacy aliases used by custom views and older tests.
    static final int LIME_TRACK = LIME;
    static final int LIME_THUMB = LIME;
    static final int BTN_BG = 0xFF20282A;
    static final int BTN_STROKE = 0xFF344045;
    static final int BTN_PRESSED = 0xFF2C3639;
    static final int PLAIN = DIM;
    static final int PLAIN_PRESSED_BG = 0xFF1F292C;
    static final int PRIMARY_PRESSED = LIME_PRESSED;
    static final int PRIMARY_DISABLED_BG = 0xFF252C2F;
    static final int PRIMARY_TEXT = 0xFF16200B;
    static final int DISABLED_TEXT = 0xFF7D8A90;
    static final int ROW_BG = 0xFF222C24;
    static final int ROW_SELECTED = 0xFF222C24;
    static final int ROW_SELECTED_TEXT = TEXT;
    static final int ROW_TEXT = TEXT;

    static final int STYLE_DEFAULT = 0, STYLE_PLAIN = 1, STYLE_PRIMARY = 2, STYLE_GHOST = 3;

    private Ui() {}

    static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(int fill, float radiusPx, int strokePx, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(fill);
        drawable.setCornerRadius(radiusPx);
        if (strokePx > 0) drawable.setStroke(strokePx, strokeColor);
        return drawable;
    }

    static Drawable states(int normal, int pressed, int disabled, float radiusPx,
                           int strokePx, int strokeColor) {
        StateListDrawable list = new StateListDrawable();
        if (disabled != 0) {
            list.addState(new int[]{-android.R.attr.state_enabled},
                    round(disabled, radiusPx, strokePx, strokeColor));
        }
        list.addState(new int[]{android.R.attr.state_pressed}, round(pressed, radiusPx, strokePx, strokeColor));
        list.addState(new int[]{}, round(normal, radiusPx, strokePx, strokeColor));
        return list;
    }

    static Drawable statesChecked(int normal, int checked, float radiusPx, int strokePx,
                                  int strokeColor, int checkedStrokeColor) {
        StateListDrawable list = new StateListDrawable();
        list.addState(new int[]{android.R.attr.state_checked}, round(checked, radiusPx, strokePx, checkedStrokeColor));
        list.addState(new int[]{}, round(normal, radiusPx, strokePx, strokeColor));
        return list;
    }

    static TextView text(Context context, String value, float sp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        view.setLineSpacing(0, 1.18f);
        return view;
    }

    static TextView mono(Context context, String value, float sp, int color, boolean bold) {
        TextView view = text(context, value, sp, color, bold);
        view.setTypeface(Typeface.create("monospace", bold ? Typeface.BOLD : Typeface.NORMAL));
        return view;
    }

    static Button button(Context context, String label, int style) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setStateListAnimator(null);
        button.setClickable(true);
        button.setFocusable(true);
        int d = dp(context, 1);
        if (style == STYLE_PRIMARY) {
            button.setBackground(states(LIME, PRIMARY_PRESSED, PRIMARY_DISABLED_BG, dp(context, 11), 0, 0));
            button.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{DISABLED_TEXT, PRIMARY_TEXT}));
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            button.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            button.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12));
        } else if (style == STYLE_PLAIN) {
            button.setBackground(states(0x00000000, PLAIN_PRESSED_BG, 0x00000000, dp(context, 8), 0, 0));
            button.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {android.R.attr.state_pressed}, {}},
                    new int[]{DISABLED_TEXT, LIME, PLAIN}));
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            button.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            button.setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8));
        } else if (style == STYLE_GHOST) {
            button.setBackground(states(0x00000000, 0xFF1C2426, 0x00000000, dp(context, 10), d, 0xFF46545A));
            button.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{DISABLED_TEXT, TEXT}));
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            button.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            button.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
        } else {
            button.setBackground(states(BTN_BG, BTN_PRESSED, PRIMARY_DISABLED_BG, dp(context, 9), d, BTN_STROKE));
            button.setTextColor(new ColorStateList(
                    new int[][]{{-android.R.attr.state_enabled}, {}},
                    new int[]{DISABLED_TEXT, TEXT}));
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            button.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            button.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
        }
        return button;
    }

    /** Small pill / chip used for filter, loop, fade. Caller toggles setSelected state. */
    static Button chip(Context context, String label, boolean checked) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setIncludeFontPadding(false);
        button.setStateListAnimator(null);
        button.setClickable(true);
        button.setFocusable(true);
        button.setGravity(Gravity.CENTER);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        button.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        button.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6));
        styleChip(button, checked, true);
        return button;
    }

    static void styleChip(Button button, boolean checked, boolean enabled) {
        Context c = button.getContext();
        if (!enabled) {
            button.setBackground(round(0xFF1A2124, dp(c, 15), dp(c, 1), 0xFF2A3336));
            button.setTextColor(DIM2);
        } else if (checked) {
            button.setBackground(round(0xFF2A3523, dp(c, 15), dp(c, 1), 0xFF5D7434));
            button.setTextColor(LIME);
        } else {
            button.setBackground(round(0xFF1E2628, dp(c, 15), dp(c, 1), 0xFF334044));
            button.setTextColor(DIM);
        }
    }

    static LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    static LinearLayout.LayoutParams lp(int width, int height, float weight) {
        return new LinearLayout.LayoutParams(width, height, weight);
    }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams params, int left, int top, int right, int bottom) {
        params.setMargins(left, top, right, bottom);
        return params;
    }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams params, int left, int top, int right, int bottom,
                                             int extra) {
        params.setMargins(left, top, right, bottom);
        return params;
    }

    static View space(Context context) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return view;
    }

    static View divider(Context context) {
        View view = new View(context);
        view.setBackgroundColor(0xFF222A2D);
        view.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, 1))));
        return view;
    }

    static View spacer(Context context, int heightDp) {
        View v = new View(context);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(context, heightDp)));
        return v;
    }

    static void setMargins(View v, int left, int top, int right, int bottom) {
        if (v.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.setMargins(dp(v.getContext(), left), dp(v.getContext(), top), dp(v.getContext(), right), dp(v.getContext(), bottom));
            v.setLayoutParams(lp);
        }
    }
}
