package app.metastream.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.widget.NestedScrollView;
import app.metastream.core.Core;
import app.metastream.core.Models;
import app.metastream.core.Ui;
import java.util.List;

/** Programmatic UI toolkit for the native phone client (theme-aware, Material 3 based). */
public final class Widgets {
    private Widgets() {}

    public static final int DANGER = 0xFFE5484D;
    public static final int OK = 0xFF30A46C;
    public static final int WARN = 0xFFF5A524;

    public static boolean light() {
        if (glass()) return Core.get().isLightTheme();
        String c = bgColor();
        if (!c.isEmpty()) return luminance(Ui.parseColor(c, 0xFF0B0F14)) > 0.52;
        return Core.get().isLightTheme();
    }

    /** True when the server has a custom background image → whole-app liquid-glass skin. */
    public static boolean glass() {
        Core c = Core.get();
        if (c == null) return false;
        Models.UIState ui = c.ui();
        return ui != null && ui.bgImage != null && !ui.bgImage.trim().isEmpty();
    }

    /** Valid #rrggbb custom page background, or "" when unset/invalid. */
    public static String bgColor() {
        Models.UIState ui = Core.get().ui();
        String c = ui == null || ui.bgColor == null ? "" : ui.bgColor.trim().toLowerCase(java.util.Locale.ROOT);
        return c.matches("^#[0-9a-f]{6}$") ? c : "";
    }

    private static double luminance(int color) {
        return (0.2126 * Color.red(color) + 0.7152 * Color.green(color) + 0.0722 * Color.blue(color)) / 255.0;
    }

    private static int mix(int from, int to, float t) {
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.argb(255, r, g, b);
    }

    public static int bg() {
        if (glass()) return 0x00000000;
        String c = bgColor();
        if (!c.isEmpty()) return Ui.parseColor(c, 0xFF0B0F14);
        return light() ? 0xFFF2F5F8 : 0xFF0B0F14;
    }

    public static int panel() {
        if (glass()) return light() ? 0x59FFFFFF : 0x47141A26;
        String c = bgColor();
        if (!c.isEmpty()) {
            int base = Ui.parseColor(c, 0xFF0B0F14);
            return light() ? mix(base, 0xFFFFFFFF, 0.72f) : mix(base, 0xFF141821, 0.55f);
        }
        return light() ? 0xFFFFFFFF : 0xFF131A22;
    }

    public static int panel2() {
        if (glass()) return light() ? 0x78FFFFFF : 0x29FFFFFF;
        String c = bgColor();
        if (!c.isEmpty()) {
            int base = Ui.parseColor(c, 0xFF0B0F14);
            return light() ? mix(base, 0xFFF1F4F9, 0.55f) : mix(base, 0xFF1B2130, 0.55f);
        }
        return light() ? 0xFFE9EEF3 : 0xFF1B2531;
    }

    public static int text() {
        if (glass()) return light() ? 0xFF0E1726 : 0xFFF7F9FD;
        if (!bgColor().isEmpty()) return light() ? 0xFF131A26 : 0xFFEEF2F9;
        return light() ? 0xFF111A22 : 0xFFE9EEF4;
    }

    public static int muted() {
        if (glass()) return light() ? 0xFF47566F : 0xFFB6C0D2;
        if (!bgColor().isEmpty()) return light() ? 0xFF64718A : 0xFF8390A5;
        return light() ? 0xFF5D6B7A : 0xFF8A97A6;
    }

    public static int border() {
        if (glass()) return light() ? 0x99FFFFFF : 0x3DFFFFFF;
        if (!bgColor().isEmpty()) return light() ? 0x170F172A : 0x16FFFFFF;
        return light() ? 0xFFD5DDE6 : 0xFF233040;
    }

    /** Card / sheet background: glass sheen + highlight edge in glass mode, rounded panel otherwise. */
    public static GradientDrawable cardBg(Context ctx, float radiusDp) {
        if (!glass()) return Ui.roundRectStroke(ctx, panel(), border(), radiusDp, 1);
        int p = panel();
        float[] stops = light()
                ? new float[]{0.55f, 0.20f, 0.02f, 0.16f}
                : new float[]{0.24f, 0.07f, 0.005f, 0.06f};
        int[] colors = new int[stops.length];
        for (int i = 0; i < stops.length; i++) colors[i] = over(p, 0xFFFFFF, stops[i]);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        d.setCornerRadius(Ui.dpF(ctx, radiusDp));
        d.setStroke(Math.max(1, dp(1)), border());
        return d;
    }

    /** Composites a translucent colour over another translucent colour. */
    private static int over(int under, int overRgb, float overAlpha) {
        float ua = Color.alpha(under) / 255f;
        float a = overAlpha + ua * (1f - overAlpha);
        if (a <= 0f) return 0;
        float r = (Color.red(overRgb) * overAlpha + Color.red(under) * ua * (1f - overAlpha)) / a;
        float g = (Color.green(overRgb) * overAlpha + Color.green(under) * ua * (1f - overAlpha)) / a;
        float b = (Color.blue(overRgb) * overAlpha + Color.blue(under) * ua * (1f - overAlpha)) / a;
        return Color.argb(Math.round(a * 255f), Math.round(r), Math.round(g), Math.round(b));
    }

    /** Applies the page background (solid theme / custom color, or liquid-glass photo) to a root view. */
    public static void applyRootBg(View root) {
        if (root == null) return;
        if (glass()) {
            Models.UIState ui = Core.get().ui();
            String c = bgColor();
            int base = !c.isEmpty() ? Ui.parseColor(c, 0xFF0B0F14) : (light() ? 0xFFE6EBF4 : 0xFF07090E);
            root.setBackground(new app.metastream.core.GlassBackground(root.getContext(), ui.bgImage, light(), base, accent()));
        } else {
            root.setBackgroundColor(bg());
        }
    }

    /** Translucent strip colour for the app top bar (glass skin) / transparent otherwise. */
    public static int barBg() {
        return glass() ? panel() : 0x00000000;
    }

    public static int accent() {
        return Core.get().accentColor();
    }

    public static int dp(float v) {
        return Ui.dp(Core.get().app, v);
    }

    public static LinearLayout vbox(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout hbox(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static TextView tv(Context ctx, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(ctx);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        if (glass()) {
            // Same soft edge as the web glass skin (text-shadow) so labels stay readable on photos.
            if (light()) t.setShadowLayer(Math.max(1f, sp * 0.14f), 0, 1, 0x80FFFFFF);
            else t.setShadowLayer(Math.max(1.5f, sp * 0.18f), 0, 1, 0x99000000);
        }
        return t;
    }

    public static TextView title(Context ctx, String s) {
        TextView t = tv(ctx, s, 17, text(), true);
        t.setPadding(0, dp(4), 0, dp(8));
        return t;
    }

    public static TextView hint(Context ctx, String s) {
        TextView t = tv(ctx, s, 12, muted(), false);
        t.setLineSpacing(0, 1.3f);
        return t;
    }

    public static LinearLayout card(Context ctx) {
        LinearLayout c = vbox(ctx);
        c.setBackground(cardBg(ctx, 14));
        int p = dp(14);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    /** A card with a bold heading and optional description, returns a content vertical layout already attached. */
    public static LinearLayout section(Context ctx, LinearLayout parent, String heading, String desc) {
        LinearLayout c = card(ctx);
        if (heading != null && !heading.isEmpty()) {
            TextView h = tv(ctx, heading, 15, text(), true);
            c.addView(h);
        }
        if (desc != null && !desc.isEmpty()) {
            TextView d = hint(ctx, desc);
            d.setPadding(0, dp(2), 0, dp(8));
            c.addView(d);
        }
        parent.addView(c);
        return c;
    }

    public static LinearLayout row(Context ctx) {
        LinearLayout r = hbox(ctx);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(6);
        r.setLayoutParams(lp);
        return r;
    }

    public static TextView label(Context ctx, String s) {
        TextView t = tv(ctx, s, 13, muted(), false);
        t.setPadding(0, 0, dp(8), 0);
        return t;
    }

    public static EditText input(Context ctx, String hintText, String value, int inputType) {
        EditText e = new EditText(ctx);
        e.setHint(hintText);
        e.setHintTextColor(Ui.alpha(muted(), 0.75f));
        e.setTextColor(text());
        e.setTextSize(14);
        if (value != null) e.setText(value);
        e.setInputType(inputType);
        e.setSingleLine(inputType != (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE));
        e.setBackground(Ui.roundRectStroke(ctx, panel2(), border(), 10, 1));
        int p = dp(10);
        e.setPadding(p, p, p, p);
        e.setMinHeight(dp(42));
        return e;
    }

    public static EditText input(Context ctx, String hintText, String value) {
        return input(ctx, hintText, value, InputType.TYPE_CLASS_TEXT);
    }

    public static EditText password(Context ctx, String hintText, String value) {
        return input(ctx, hintText, value, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    }

    public static EditText number(Context ctx, String hintText, String value) {
        return input(ctx, hintText, value, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
    }

    public static com.google.android.material.button.MaterialButton btn(Context ctx, String text, boolean primary, View.OnClickListener click) {
        com.google.android.material.button.MaterialButton b = new com.google.android.material.button.MaterialButton(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setCornerRadius(dp(10));
        b.setInsetTop(0);
        b.setInsetBottom(0);
        b.setMinHeight(dp(40));
        b.setMinWidth(0);
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        if (primary) {
            b.setBackgroundTintList(ColorStateList.valueOf(accent()));
            b.setTextColor(isDarkColor(accent()) ? Color.WHITE : 0xFF06110E);
        } else {
            b.setBackgroundTintList(ColorStateList.valueOf(panel2()));
            b.setTextColor(text());
            if (glass()) {
                b.setStrokeColor(ColorStateList.valueOf(border()));
                b.setStrokeWidth(Math.max(1, dp(1)));
            }
        }
        b.setOnClickListener(click);
        return b;
    }

    public static com.google.android.material.button.MaterialButton dangerBtn(Context ctx, String text, View.OnClickListener click) {
        com.google.android.material.button.MaterialButton b = btn(ctx, text, false, click);
        b.setBackgroundTintList(ColorStateList.valueOf(Ui.alpha(DANGER, 0.16f)));
        b.setTextColor(DANGER);
        return b;
    }

    public static boolean isDarkColor(int color) {
        double lum = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color);
        return lum < 140;
    }

    /** Label + description + Material switch row (boolean settings). */
    public static LinearLayout switchRow(Context ctx, String label, String desc, boolean checked, java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = hbox(ctx);
        row.setPadding(0, dp(8), 0, dp(8));
        LinearLayout texts = vbox(ctx);
        texts.addView(tv(ctx, label, 13.5f, text(), false));
        if (desc != null && !desc.isEmpty()) {
            TextView d = hint(ctx, desc);
            d.setPadding(0, dp(2), 0, 0);
            texts.addView(d);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        androidx.appcompat.widget.SwitchCompat sw = new androidx.appcompat.widget.SwitchCompat(ctx);
        sw.setChecked(checked);
        if (onChange != null) sw.setOnCheckedChangeListener((b, v) -> onChange.accept(v));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = dp(8);
        row.addView(sw, slp);
        return row;
    }

    /** Pill chip; "on" uses accent tint. */
    public static TextView chip(Context ctx, String label, boolean on, View.OnClickListener click) {
        TextView t = tv(ctx, label, 12.5f, on ? (isDarkColor(accent()) ? Color.WHITE : 0xFF06110E) : text(), on);
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(18));
        d.setColor(on ? accent() : panel2());
        if (!on) d.setStroke(dp(1), border());
        t.setBackground(d);
        t.setPadding(dp(13), dp(7), dp(13), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(7);
        lp.topMargin = dp(3);
        lp.bottomMargin = dp(3);
        t.setLayoutParams(lp);
        if (click != null) t.setOnClickListener(click);
        return t;
    }

    public static HorizontalScrollView hscroll(Context ctx, View child) {
        HorizontalScrollView hs = new HorizontalScrollView(ctx);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(child);
        return hs;
    }

    public static LinearLayout chipRow(Context ctx) {
        LinearLayout r = hbox(ctx);
        return r;
    }

    public static ImageView icon(Context ctx, int resId, int tint, int sizeDp) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tint);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    /** Clickable icon with a transparent touch margin so the glyph is not squeezed by padding. */
    public static ImageView tapIcon(Context ctx, int resId, int tint, int iconDp, int padDp) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tint);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = dp(padDp);
        iv.setPadding(pad, pad, pad, pad);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(iconDp) + pad * 2, dp(iconDp) + pad * 2));
        return iv;
    }

    public static View spacer(Context ctx, int heightDp) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
        return v;
    }

    public static View flex(Context ctx) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, dp(1), 1f));
        return v;
    }

    public static View divider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(border());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(8);
        v.setLayoutParams(lp);
        return v;
    }

    public static FrameLayout loading(Context ctx) {
        FrameLayout f = new FrameLayout(ctx);
        android.widget.ProgressBar pb = new android.widget.ProgressBar(ctx);
        pb.setIndeterminateTintList(ColorStateList.valueOf(accent()));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(32), dp(32));
        lp.gravity = Gravity.CENTER;
        f.addView(pb, lp);
        f.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)));
        return f;
    }

    public static ScrollView scroll(Context ctx, View child) {
        ScrollView sv = new ScrollView(ctx);
        sv.setFillViewport(true);
        sv.addView(child);
        return sv;
    }

    public static NestedScrollView nscroll(Context ctx, View child) {
        NestedScrollView sv = new NestedScrollView(ctx);
        sv.setFillViewport(true);
        sv.addView(child);
        return sv;
    }

    /** Dialog with a single-choice list; returns the dialog. */
    public static AlertDialog choose(Context ctx, String title, String[] labels, int selected, java.util.function.IntConsumer onPick) {
        AlertDialog d = new AlertDialog.Builder(ctx).setTitle(title)
                .setSingleChoiceItems(labels, selected, (dlg, which) -> {
                    dlg.dismiss();
                    onPick.accept(which);
                }).setNegativeButton("取消", null).create();
        d.show();
        return d;
    }

    public static void alert(Context ctx, String title, String msg) {
        new AlertDialog.Builder(ctx).setTitle(title).setMessage(msg).setPositiveButton("知道了", null).show();
    }

    public static void confirm(Context ctx, String title, String msg, String positive, Runnable onYes) {
        new AlertDialog.Builder(ctx).setTitle(title).setMessage(msg).setNegativeButton("取消", null)
                .setPositiveButton(positive, (d, w) -> onYes.run()).show();
    }

    public static String optLabel(List<app.metastream.core.Models.Option> list, String key) {
        if (list == null) return key == null ? "" : key;
        for (app.metastream.core.Models.Option o : list) {
            if (o.key.equals(key)) return o.label;
        }
        return key == null ? "" : key;
    }

    public static void marginBottom(View v, int dpVal) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) ((LinearLayout.LayoutParams) lp).bottomMargin = dp(dpVal);
        v.setLayoutParams(lp);
    }

    public static void marginTop(View v, int dpVal) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) ((LinearLayout.LayoutParams) lp).topMargin = dp(dpVal);
        v.setLayoutParams(lp);
    }

    public static void weight(TextView v, float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        v.setLayoutParams(lp);
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static String ellipsize(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    /** Simple wrapping layout for badge/chip groups. */
    public static class Flow extends ViewGroup {
        public Flow(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int widthSize = MeasureSpec.getSize(widthMeasureSpec);
            int available = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(0, widthSize - getPaddingLeft() - getPaddingRight());
            int lineWidth = 0, lineHeight = 0, totalHeight = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0);
                MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
                int cw = child.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
                int ch = child.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
                if (lineWidth > 0 && lineWidth + cw > available) {
                    totalHeight += lineHeight;
                    lineWidth = cw;
                    lineHeight = ch;
                } else {
                    lineWidth += cw;
                    lineHeight = Math.max(lineHeight, ch);
                }
            }
            totalHeight += lineHeight;
            int measuredW = widthMode == MeasureSpec.UNSPECIFIED ? lineWidth : widthSize;
            setMeasuredDimension(measuredW + getPaddingLeft() + getPaddingRight(),
                    totalHeight + getPaddingTop() + getPaddingBottom());
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int available = Math.max(0, r - l - getPaddingLeft() - getPaddingRight());
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int lineHeight = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
                int cw = child.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
                int ch = child.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
                if (x > getPaddingLeft() && x + cw > getPaddingLeft() + available) {
                    x = getPaddingLeft();
                    y += lineHeight;
                    lineHeight = 0;
                }
                child.layout(x + lp.leftMargin, y + lp.topMargin,
                        x + lp.leftMargin + child.getMeasuredWidth(), y + lp.topMargin + child.getMeasuredHeight());
                x += cw;
                lineHeight = Math.max(lineHeight, ch);
            }
        }

        @Override
        protected LayoutParams generateDefaultLayoutParams() {
            return new MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        }

        @Override
        public LayoutParams generateLayoutParams(android.util.AttributeSet attrs) {
            return new MarginLayoutParams(getContext(), attrs);
        }

        @Override
        protected LayoutParams generateLayoutParams(LayoutParams p) {
            return new MarginLayoutParams(p);
        }

        @Override
        protected boolean checkLayoutParams(LayoutParams p) {
            return p instanceof MarginLayoutParams;
        }
    }
}
