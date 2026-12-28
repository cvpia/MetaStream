package app.metastream.tv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import app.metastream.core.Core;
import app.metastream.core.Models;
import app.metastream.core.R;
import app.metastream.core.Ui;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Programmatic TV-first UI toolkit: large type, D-pad focus states, dialogs built for remote control. */
public final class TvUi {
    private TvUi() {}

    // ---------------- palette (rebuilt by applyTheme from the server UI state) ----------------
    public static int BG = 0xFF06090E;
    public static int BG2 = 0xFF0A0F16;
    public static int PANEL = 0xFF111925;
    public static int PANEL2 = 0xFF192534;
    public static int TEXT = 0xFFF0F4F8;
    public static int MUTED = 0xFF95A3B4;
    public static int BORDER = 0xFF28374A;
    public static int DANGER = 0xFFF2555A;
    public static int WARN = 0xFFF5B23E;
    public static int OK = 0xFF3BC98A;
    public static int DARK_TEXT = 0xFF06110E;
    /** Fill of secondary buttons / chips that are not focused. */
    public static int FIELD = 0xFF16202C;
    /** Label colour on focused secondary controls. */
    public static int FOCUS_TEXT = 0xFFFFFFFF;
    /** Scrim behind dialogs / modal panels. */
    public static int SCRIM = 0xC806090E;
    public static boolean LIGHT = false;

    /** True when the server has a custom background image → liquid-glass skin. */
    public static boolean glass() {
        try {
            Models.UIState ui = Core.get().ui();
            return ui != null && ui.bgImage != null && !ui.bgImage.trim().isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Valid #rrggbb custom page background, or "" when unset/invalid. */
    public static String bgColor() {
        try {
            Models.UIState ui = Core.get().ui();
            String c = ui == null || ui.bgColor == null ? "" : ui.bgColor.trim().toLowerCase(Locale.ROOT);
            return c.matches("^#[0-9a-f]{6}$") ? c : "";
        } catch (Throwable t) {
            return "";
        }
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

    private static boolean systemLight() {
        try {
            return Core.get().isLightTheme();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean light() {
        if (glass()) return systemLight();
        String c = bgColor();
        if (!c.isEmpty()) return luminance(Ui.parseColor(c, 0xFF0B0F14)) > 0.52;
        return systemLight();
    }

    /** Recomputes the TV palette from the server UI state (dark / light / custom bg / liquid glass). */
    public static void applyTheme() {
        boolean lt = light();
        boolean gl = glass();
        LIGHT = lt;
        DANGER = 0xFFE5484D;
        WARN = lt ? 0xFFB7791F : 0xFFF5B23E;
        OK = lt ? 0xFF12A06A : 0xFF3BC98A;
        DARK_TEXT = 0xFF06110E;
        SCRIM = lt ? 0x990B1220 : 0xC806090E;
        if (gl) {
            BG = 0x00000000;
            BG2 = lt ? 0x40FFFFFF : 0x33141A26;
            PANEL = lt ? 0x66FFFFFF : 0x59141A26;
            PANEL2 = lt ? 0x80FFFFFF : 0x33FFFFFF;
            TEXT = lt ? 0xFF0E1726 : 0xFFF7F9FD;
            MUTED = lt ? 0xFF47566F : 0xFFB6C0D2;
            BORDER = lt ? 0x99FFFFFF : 0x3DFFFFFF;
            FIELD = lt ? 0x59FFFFFF : 0x26FFFFFF;
            FOCUS_TEXT = lt ? 0xFF0E1726 : 0xFFFFFFFF;
            return;
        }
        String c = bgColor();
        if (!c.isEmpty()) {
            int base = Ui.parseColor(c, 0xFF0B0F14);
            BG = base;
            BG2 = mix(base, lt ? 0xFFFFFFFF : 0xFF000000, lt ? 0.45f : 0.35f);
            PANEL = lt ? mix(base, 0xFFFFFFFF, 0.78f) : mix(base, 0xFF141821, 0.55f);
            PANEL2 = lt ? mix(base, 0xFFF1F4F9, 0.6f) : mix(base, 0xFF1B2130, 0.55f);
            TEXT = lt ? 0xFF111A22 : 0xFFE9EEF4;
            MUTED = lt ? 0xFF5D6B7A : 0xFF8A97A6;
            BORDER = lt ? 0xFFD5DDE6 : 0xFF233040;
            FIELD = lt ? mix(base, 0xFFFFFFFF, 0.5f) : mix(base, 0xFFFFFFFF, 0.08f);
            FOCUS_TEXT = lt ? TEXT : 0xFFFFFFFF;
            return;
        }
        BG = lt ? 0xFFF2F5F8 : 0xFF06090E;
        BG2 = lt ? 0xFFFBFCFE : 0xFF0A0F16;
        PANEL = lt ? 0xFFFFFFFF : 0xFF111925;
        PANEL2 = lt ? 0xFFEDF1F6 : 0xFF192534;
        TEXT = lt ? 0xFF111A22 : 0xFFF0F4F8;
        MUTED = lt ? 0xFF5D6B7A : 0xFF95A3B4;
        BORDER = lt ? 0xFFD9E0E8 : 0xFF28374A;
        FIELD = lt ? 0xFFE8EDF3 : 0xFF16202C;
        FOCUS_TEXT = lt ? TEXT : 0xFFFFFFFF;
    }

    /** Forces the cinema (dark) palette; the full-screen player uses it regardless of the app theme. */
    public static void applyDarkPalette() {
        LIGHT = false;
        BG = 0xFF06090E;
        BG2 = 0xFF0A0F16;
        PANEL = 0xFF111925;
        PANEL2 = 0xFF192534;
        TEXT = 0xFFF0F4F8;
        MUTED = 0xFF95A3B4;
        BORDER = 0xFF28374A;
        DANGER = 0xFFF2555A;
        WARN = 0xFFF5B23E;
        OK = 0xFF3BC98A;
        DARK_TEXT = 0xFF06110E;
        FIELD = 0xFF16202C;
        FOCUS_TEXT = 0xFFFFFFFF;
        SCRIM = 0xC806090E;
    }

    /** Signature of the current look; used to decide when a screen must be rebuilt. */
    public static String themeKey() {
        try {
            Models.UIState ui = Core.get().ui();
            String bg = ui == null || ui.bgImage == null ? "" : ui.bgImage.trim();
            return (light() ? "L" : "D") + "|" + (glass() ? "G" : "S") + "|" + bgColor() + "|" + bg + "|" + accent();
        } catch (Throwable t) {
            return "D";
        }
    }

    /** High-contrast outline for focused pills / swatches. */
    public static int ring() {
        return LIGHT ? 0xFF111A22 : 0xFFFFFFFF;
    }

    /** Text colour that reads well on top of the given fill. */
    public static int onColor(int fill) {
        return isDarkColor(fill) ? 0xFFFFFFFF : DARK_TEXT;
    }

    /** Applies the page background (solid theme / custom colour, or liquid-glass photo) to a root view. */
    public static void applyRootBg(View root) {
        if (root == null) return;
        if (glass()) {
            Models.UIState ui = Core.get().ui();
            String c = bgColor();
            int base = !c.isEmpty() ? Ui.parseColor(c, 0xFF06090E) : (light() ? 0xFFE6EBF4 : 0xFF07090E);
            root.setBackground(new app.metastream.core.GlassBackground(root.getContext(), ui.bgImage, light(), base, accent()));
        } else {
            root.setBackgroundColor(BG);
        }
    }

    public static int accent() {
        try {
            return Core.get().accentColor();
        } catch (Throwable t) {
            return 0xFF00C8A0;
        }
    }

    public static int dp(float v) {
        return Ui.dp(Core.get().app, v);
    }

    public static int screenW() {
        DisplayMetrics dm = Core.get().app.getResources().getDisplayMetrics();
        return dm.widthPixels;
    }

    public static int screenH() {
        DisplayMetrics dm = Core.get().app.getResources().getDisplayMetrics();
        return dm.heightPixels;
    }

    public static float density() {
        return Core.get().app.getResources().getDisplayMetrics().density;
    }

    public static int widthDp() {
        return (int) (screenW() / density());
    }

    public static int heightDp() {
        return (int) (screenH() / density());
    }

    /** True on short viewports (e.g. a phone running the TV app) where the rail chrome must tighten up. */
    public static boolean shortScreen() {
        return heightDp() < 480;
    }

    /** Width of the left navigation rail (slightly narrower on short screens). */
    public static int railWidthDp() {
        return shortScreen() ? 138 : 182;
    }

    /** Horizontal space (dp) a main pane loses to the rail, divider and its own 18dp side paddings. */
    public static int paneReservedDp() {
        return railWidthDp() + 1 + 36;
    }

    // ---------------- drawables ----------------
    public static GradientDrawable round(int fill, int stroke, float radiusDp, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(radiusDp));
        d.setColor(fill);
        if (strokeDp > 0) d.setStroke(Math.max(1, dp(strokeDp)), stroke);
        return d;
    }

    public static GradientDrawable oval(int fill, int stroke, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        if (strokeDp > 0) d.setStroke(Math.max(1, dp(strokeDp)), stroke);
        return d;
    }

    public static boolean isDarkColor(int color) {
        double lum = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0;
        return lum < 0.62;
    }

    public static int onAccent() {
        return isDarkColor(accent()) ? 0xFFFFFFFF : DARK_TEXT;
    }

    // ---------------- basic views ----------------
    public static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout hbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static FrameLayout frame(Context c) {
        return new FrameLayout(c);
    }

    public static TextView tv(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.18f);
        return t;
    }

    public static TextView title(Context c, String s) {
        return tv(c, s, 25, TEXT, true);
    }

    /** Slightly smaller page title used by the dense discover / library / search toolbars. */
    public static TextView titleCompact(Context c, String s) {
        return tv(c, s, 21, TEXT, true);
    }

    public static TextView heading(Context c, String s) {
        TextView t = tv(c, s, 18, TEXT, true);
        t.setPadding(0, dp(2), 0, dp(6));
        return t;
    }

    public static TextView label(Context c, String s) {
        TextView t = tv(c, s, 14, TEXT, true);
        t.setPadding(0, dp(8), 0, dp(3));
        return t;
    }

    public static TextView hint(Context c, String s) {
        TextView t = tv(c, s, 13, MUTED, false);
        t.setLineSpacing(0, 1.35f);
        return t;
    }

    public static View gap(Context c, int wDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(wDp), 1));
        return v;
    }

    public static View vgap(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(hDp)));
        return v;
    }

    public static View flex(Context c) {
        return new View(c);
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(BORDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return v;
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = vbox(c);
        l.setBackground(round(PANEL, BORDER, 16, 1));
        int p = dp(16);
        l.setPadding(p, p, p, p);
        l.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    public static LinearLayout panel2(Context c) {
        LinearLayout l = vbox(c);
        l.setBackground(round(PANEL2, BORDER, 12, 1));
        int p = dp(12);
        l.setPadding(p, p, p, p);
        return l;
    }

    public static TextView badge(Context c, String text, int color) {
        TextView t = tv(c, text, 11.5f, color, true);
        t.setBackground(round(Ui.alpha(color, 0.16f), Ui.alpha(color, 0.5f), 7, 1));
        t.setPadding(dp(7), dp(2), dp(7), dp(2));
        return t;
    }

    public static LinearLayout sectionCard(Context c, String heading, String desc) {
        LinearLayout card = card(c);
        if (heading != null && !heading.isEmpty()) card.addView(heading(c, heading));
        if (desc != null && !desc.isEmpty()) {
            TextView h = hint(c, desc);
            h.setPadding(0, 0, 0, dp(6));
            card.addView(h);
        }
        return card;
    }

    public static ImageView icon(Context c, int res, int tint, int sizeDp) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        iv.setColorFilter(tint);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    public static EditText input(Context c, String hintText, String value, int inputType) {
        EditText et = new EditText(c);
        et.setText(value == null ? "" : value);
        et.setHint(hintText);
        et.setHintTextColor(Ui.alpha(MUTED, 0.75f));
        et.setTextColor(TEXT);
        et.setTextSize(15);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setSelectAllOnFocus(false);
        et.setBackground(round(BG2, BORDER, 10, 1));
        int ph = dp(12), pv = dp(10);
        et.setPadding(ph, pv, ph, pv);
        et.setFocusable(true);
        et.setFocusableInTouchMode(true);
        et.setOnFocusChangeListener((v, has) -> {
            et.setBackground(round(BG2, has ? accent() : BORDER, 10, has ? 2 : 1));
        });
        return et;
    }

    public static EditText input(Context c, String hintText) {
        return input(c, hintText, "", InputType.TYPE_CLASS_TEXT);
    }

    public static EditText input(Context c, String hintText, String value) {
        return input(c, hintText, value, InputType.TYPE_CLASS_TEXT);
    }

    public static EditText inputUri(Context c, String hintText, String value) {
        return input(c, hintText, value, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    }

    public static EditText password(Context c, String hintText, String value) {
        return input(c, hintText, value, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    }

    public static EditText multiline(Context c, String hintText, String value) {
        EditText et = input(c, hintText, value, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setSingleLine(false);
        et.setMinLines(2);
        et.setMaxLines(5);
        et.setGravity(Gravity.TOP | Gravity.START);
        return et;
    }

    public static String str(EditText et) {
        return Ui.str(et);
    }

    public static String raw(EditText et) {
        return Ui.raw(et);
    }

    // ---------------- focus animation ----------------
    public static void scale(View v, float f) {
        v.animate().scaleX(f).scaleY(f).setDuration(110).setInterpolator(new DecelerateInterpolator()).start();
    }

    public static void focusGlow(View v, boolean focused) {
        scale(v, focused ? 1.04f : 1f);
        v.setElevation(focused ? dp(10) : 0);
    }

    // ---------------- buttons ----------------
    private static void styleButton(TextView b, boolean primary, boolean focused) {
        int fill, stroke, textColor;
        float strokeDp = 0;
        if (primary) {
            fill = accent();
            textColor = onAccent();
            if (focused) {
                stroke = ring();
                strokeDp = 2.5f;
            } else stroke = accent();
        } else {
            fill = focused ? PANEL2 : FIELD;
            textColor = focused ? FOCUS_TEXT : TEXT;
            stroke = focused ? accent() : BORDER;
            strokeDp = focused ? 2.5f : 1f;
        }
        b.setBackground(round(fill, stroke, 11, strokeDp));
        b.setTextColor(textColor);
    }

    /** Focusable remote-friendly button. Use {@link #enable(TextView, boolean)} to toggle availability. */
    public static TextView btn(Context c, String label, boolean primary, View.OnClickListener click) {
        final TextView b = tv(c, label, 15, primary ? onAccent() : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinHeight(dp(44));
        b.setMinWidth(dp(96));
        b.setPadding(dp(20), dp(10), dp(20), dp(10));
        b.setFocusable(true);
        b.setClickable(true);
        styleButton(b, primary, false);
        b.setOnFocusChangeListener((v, has) -> {
            styleButton(b, primary, has);
            scale(v, has ? 1.04f : 1f);
        });
        b.setOnClickListener(click);
        return b;
    }

    public static TextView enable(TextView b, boolean on) {
        b.setEnabled(on);
        b.setFocusable(on);
        b.setAlpha(on ? 1f : 0.42f);
        return b;
    }

    public static TextView setBtnText(TextView b, String text) {
        b.setText(text);
        return b;
    }

    // ---------------- chips ----------------
    private static void styleChip(TextView t, boolean on, boolean focused) {
        int fill, stroke, textColor;
        float strokeDp;
        if (on) {
            fill = accent();
            textColor = onAccent();
            stroke = focused ? ring() : accent();
            strokeDp = focused ? 2.5f : 0f;
        } else {
            fill = focused ? PANEL2 : FIELD;
            textColor = focused ? FOCUS_TEXT : TEXT;
            stroke = focused ? accent() : BORDER;
            strokeDp = focused ? 2.5f : 1f;
        }
        t.setBackground(round(fill, stroke, 20, strokeDp));
        t.setTextColor(textColor);
    }

    public static void setChip(TextView t, boolean on) {
        if (t == null) return;
        t.setTag(on);
        styleChip(t, on, t.isFocused());
    }

    /** Selectable chip. Pass a click listener to make it focusable; null for a static badge. */
    public static TextView chip(Context c, String label, boolean on, View.OnClickListener click) {
        return chip(c, label, on, click, false);
    }

    /** Compact chip with tighter padding for dense toolbars / card grids. */
    public static TextView chipSmall(Context c, String label, boolean on, View.OnClickListener click) {
        return chip(c, label, on, click, true);
    }

    private static TextView chip(Context c, String label, boolean on, View.OnClickListener click, boolean compact) {
        final TextView t = tv(c, label, compact ? 13f : 14, TEXT, true);
        t.setTag(on);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        if (compact) t.setPadding(dp(11), dp(5), dp(11), dp(5));
        else t.setPadding(dp(15), dp(8), dp(15), dp(8));
        styleChip(t, on, false);
        if (click != null) {
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener((v, has) -> {
                boolean cur = Boolean.TRUE.equals(v.getTag());
                styleChip(t, cur, has);
                scale(v, has ? 1.05f : 1f);
            });
            t.setOnClickListener(click);
        }
        return t;
    }

    public static String toggleLabel(String label, boolean on) {
        return label + "：" + (on ? "开启" : "关闭");
    }

    /** A chip that flips between on/off on click; used for boolean settings on TV. */
    public static TextView switchChip(Context c, String label, boolean on, boolean enabled, Consumer<Boolean> onChange) {
        final TextView t = tv(c, toggleLabel(label, on), 14, TEXT, true);
        t.setTag(on);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(15), dp(8), dp(15), dp(8));
        styleChip(t, on, false);
        t.setAlpha(enabled ? 1f : 0.5f);
        t.setEnabled(enabled);
        t.setFocusable(enabled);
        t.setClickable(enabled);
        t.setOnFocusChangeListener((v, has) -> {
            boolean cur = Boolean.TRUE.equals(v.getTag());
            styleChip(t, cur, has);
            scale(v, has ? 1.05f : 1f);
        });
        if (enabled) {
            t.setOnClickListener(v -> {
                boolean nv = !Boolean.TRUE.equals(t.getTag());
                t.setTag(nv);
                t.setText(toggleLabel(label, nv));
                styleChip(t, nv, t.isFocused());
                onChange.accept(nv);
            });
        }
        return t;
    }

    public static void setSwitch(TextView t, String label, boolean on) {
        t.setTag(on);
        t.setText(toggleLabel(label, on));
        styleChip(t, on, t.isFocused());
    }

    // ---------------- scrolling ----------------
    public static ScrollView scroll(Context c, View child) {
        ScrollView sv = new ScrollView(c);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        if (child != null) sv.addView(child, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    public static HorizontalScrollView hscroll(Context c, View child) {
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setFillViewport(false);
        hs.setClipToPadding(false);
        if (child != null) hs.addView(child, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return hs;
    }

    // ---------------- auto-wrap flow layout ----------------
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

    public static Flow flow(Context c) {
        Flow f = new Flow(c);
        f.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return f;
    }

    public static void flowAdd(Flow flow, View v, int hGapDp, int vGapDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(hGapDp), dp(vGapDp));
        flow.addView(v, lp);
    }

    // ---------------- grids ----------------
    public interface Binder<T> {
        View bind(T item, int index);
    }

    public static int gridCols(int minCellDp, int reservedDp, int maxCols) {
        int w = widthDp() - reservedDp;
        return Math.max(2, Math.min(maxCols, w / Math.max(80, minCellDp)));
    }

    /** Cell width (dp) of a grid with the given column count inside a pane reserving horizontal space. */
    public static int gridCellWidthDp(int cols, int reservedDp) {
        int n = Math.max(1, cols);
        int w = widthDp() - reservedDp - (n - 1) * 8;
        return Math.max(56, w / n);
    }

    /** Poster height matched to the actual cell width so dense grids keep a natural poster shape. */
    public static int posterH(int cols, int reservedDp) {
        return dp(Math.max(84, Math.min(200, Math.round(gridCellWidthDp(cols, reservedDp) * 1.42f))));
    }

    public static <T> void addGrid(LinearLayout container, List<T> items, int cols, Binder<T> binder) {
        Context c = container.getContext();
        int gap = 8;
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = hbox(c);
            row.setGravity(Gravity.TOP);
            row.setClipChildren(false);
            for (int j = 0; j < cols; j++) {
                int idx = i + j;
                FrameLayout cell = new FrameLayout(c);
                cell.setClipChildren(false);
                if (idx < items.size()) {
                    View v = binder.bind(items.get(idx), idx);
                    if (v != null) cell.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(j == 0 ? 0 : dp(gap), dp(6), j == cols - 1 ? 0 : dp(gap), dp(10));
                row.addView(cell, lp);
            }
            container.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    // ---------------- poster card for discover / search ----------------
    public static View posterCard(Context c, Models.UnifiedItem it, int posterH, View.OnClickListener onClick) {
        FrameLayout root = new FrameLayout(c);
        root.setBackground(round(PANEL, 0, 12, 0));
        root.setClipToOutline(true);
        root.setFocusable(true);
        root.setClickable(true);
        LinearLayout inner = vbox(c);
        FrameLayout pw = new FrameLayout(c);
        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundResource(R.drawable.bg_poster_placeholder);
        pw.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, posterH));
        Ui.loadImage(iv, it.poster);
        if (it.vote > 0) {
            TextView rate = tv(c, String.format(Locale.US, "★ %.1f", it.vote), 11, 0xFFFFFFFF, true);
            rate.setBackground(round(0xAA000000, 0, 6, 0));
            rate.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            lp.setMargins(dp(6), dp(6), 0, 0);
            pw.addView(rate, lp);
        }
        if (it.inLibrary) {
            // bottom-right so it never collides with the rating badge on narrow dense cards
            TextView flag = tv(c, "✓ 已入库", 10.5f, onColor(OK), true);
            flag.setBackground(round(OK, 0, 6, 0));
            flag.setPadding(dp(6), dp(2), dp(6), dp(2));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(0, 0, dp(6), dp(6));
            pw.addView(flag, lp);
        }
        inner.addView(pw, matchWrap());
        TextView title = tv(c, it.title == null || it.title.isEmpty() ? "未命名" : it.title, 12.5f, TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(7), dp(5), dp(7), 0);
        inner.addView(title);
        String y = it.year != null && !it.year.isEmpty() ? it.year : (it.date != null && it.date.length() >= 4 ? it.date.substring(0, 4) : "");
        StringBuilder meta = new StringBuilder();
        if (!y.isEmpty()) meta.append(y);
        if (meta.length() > 0) meta.append(" · ");
        meta.append("tv".equals(it.mediaType) ? "剧集" : "电影");
        if (it.episodes != null && !it.episodes.isEmpty()) meta.append(" · ").append(it.episodes);
        TextView sub = hint(c, meta.toString());
        sub.setTextSize(11f);
        sub.setSingleLine(true);
        sub.setPadding(dp(7), dp(1), dp(7), dp(6));
        inner.addView(sub);
        root.addView(inner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View border = new View(c);
        border.setBackground(round(0x00000000, accent(), 12, 2.5f));
        border.setVisibility(View.INVISIBLE);
        root.addView(border, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setOnFocusChangeListener((v, has) -> {
            border.setVisibility(has ? View.VISIBLE : View.INVISIBLE);
            focusGlow(v, has);
        });
        if (onClick != null) root.setOnClickListener(onClick);
        return root;
    }

    // ---------------- dialogs ----------------
    private static final WeakHashMap<Dialog, TextView> POSITIVE_BTNS = new WeakHashMap<>();

    public static class MaxScrollView extends ScrollView {
        private int maxHeight = 0;

        public MaxScrollView(Context ctx) {
            super(ctx);
        }

        public void setMaxHeight(int h) {
            maxHeight = h;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            if (maxHeight > 0 && getMeasuredHeight() > maxHeight) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.EXACTLY));
            }
        }
    }

    public static View firstFocusable(View root) {
        if (root == null) return null;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = firstFocusable(g.getChildAt(i));
                if (f != null) return f;
            }
            return null;
        }
        if (root.isFocusable() && root.isEnabled() && root.getVisibility() == View.VISIBLE) return root;
        return null;
    }

    public static class Builder {
        private final Activity act;
        private final String title;
        private View content;
        private String negLabel, posLabel;
        private Runnable negCb, posCb;
        private View focusView;

        public Builder(Activity act, String title) {
            this.act = act;
            this.title = title;
        }

        public Builder content(View v) {
            content = v;
            return this;
        }

        public Builder negative(String label, Runnable cb) {
            negLabel = label;
            negCb = cb;
            return this;
        }

        public Builder positive(String label, Runnable cb) {
            posLabel = label;
            posCb = cb;
            return this;
        }

        public Builder focus(View v) {
            focusView = v;
            return this;
        }

        public Dialog show() {
            final Dialog dlg = new Dialog(act, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
            FrameLayout outer = new FrameLayout(act);
            outer.setBackgroundColor(SCRIM);
            outer.setPadding(dp(28), dp(18), dp(28), dp(18));
            LinearLayout panel = vbox(act);
            panel.setBackground(round(PANEL, BORDER, 20, 1));
            panel.setPadding(dp(24), dp(20), dp(24), dp(18));
            if (title != null && !title.isEmpty()) {
                TextView t = tv(act, title, 21, TEXT, true);
                t.setPadding(0, 0, 0, dp(10));
                panel.addView(t);
            }
            if (content != null) {
                MaxScrollView sv = new MaxScrollView(act);
                sv.setVerticalScrollBarEnabled(false);
                sv.setMaxHeight((int) (screenH() * 0.58f));
                sv.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                panel.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            LinearLayout actions = hbox(act);
            actions.setGravity(Gravity.END);
            actions.setPadding(0, dp(14), 0, 0);
            TextView posBtn = null;
            TextView negBtn = null;
            if (negLabel != null) {
                negBtn = btn(act, negLabel, false, v -> {
                    dlg.dismiss();
                    if (negCb != null) negCb.run();
                });
                LinearLayout.LayoutParams lp = wrapWrap();
                lp.rightMargin = dp(12);
                actions.addView(negBtn, lp);
            }
            if (posLabel != null) {
                posBtn = btn(act, posLabel, true, v -> {
                    if (posCb != null) posCb.run();
                    dlg.dismiss();
                });
                actions.addView(posBtn, wrapWrap());
                POSITIVE_BTNS.put(dlg, posBtn);
            }
            if (actions.getChildCount() > 0) {
                panel.addView(actions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            int panelW = Math.min((int) (screenW() * 0.76f), dp(860));
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            outer.addView(panel, plp);
            dlg.setContentView(outer);
            final TextView fPos = posBtn, fNeg = negBtn;
            dlg.setOnShowListener(d -> {
                Window w = dlg.getWindow();
                if (w != null) w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
                View f = focusView != null ? focusView : firstFocusable(content);
                if (f == null) f = fPos != null ? fPos : fNeg;
                if (f != null) {
                    final View ff = f;
                    ff.post(() -> {
                        if (!ff.requestFocus()) {
                            View alt = fPos != null ? fPos : fNeg;
                            if (alt != null) alt.requestFocus();
                        }
                    });
                }
            });
            dlg.show();
            Window w = dlg.getWindow();
            if (w != null) {
                w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }
            return dlg;
        }
    }

    public static void clickPositive(Dialog dlg) {
        if (dlg == null) return;
        TextView b = POSITIVE_BTNS.get(dlg);
        if (b != null) b.performClick();
    }

    public static Dialog info(Activity act, String title, String message) {
        TextView msg = tv(act, message == null ? "" : message, 15, TEXT, false);
        msg.setLineSpacing(0, 1.3f);
        msg.setPadding(dp(2), dp(2), dp(2), dp(2));
        return new Builder(act, title).content(msg).positive("关闭", null).show();
    }

    public static Dialog confirm(Activity act, String title, String message, String positiveLabel, Runnable onOk) {
        TextView msg = tv(act, message == null ? "" : message, 15, TEXT, false);
        msg.setLineSpacing(0, 1.3f);
        return new Builder(act, title).content(msg)
                .negative("取消", null)
                .positive(positiveLabel == null ? "确定" : positiveLabel, onOk)
                .show();
    }

    public static Dialog prompt(Activity act, String title, String hintText, String initial, boolean password, Consumer<String> onOk) {
        LinearLayout box = vbox(act);
        box.setPadding(dp(2), dp(2), dp(2), dp(2));
        EditText et = password ? password(act, hintText, initial) : input(act, hintText, initial, InputType.TYPE_CLASS_TEXT);
        box.addView(et, matchWrap());
        final Dialog[] holder = new Dialog[1];
        et.setOnEditorActionListener((v, actionId, event) -> {
            if (holder[0] != null) {
                clickPositive(holder[0]);
                return true;
            }
            return false;
        });
        Dialog dlg = new Builder(act, title).content(box).focus(et)
                .negative("取消", null)
                .positive("确定", () -> {
                    if (onOk != null) onOk.accept(Ui.str(et));
                }).show();
        holder[0] = dlg;
        return dlg;
    }

    public static Dialog choose(Activity act, String title, String[] labels, int selected, IntConsumer onPick) {
        LinearLayout list = vbox(act);
        TextView focus = null;
        final Dialog[] holder = new Dialog[1];
        int bestIdx = Math.max(0, Math.min(selected, labels.length - 1));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView row = tv(act, labels[i], 15, TEXT, i == bestIdx);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(11), dp(18), dp(11));
            row.setFocusable(true);
            row.setClickable(true);
            row.setBackground(round(i == bestIdx ? Ui.alpha(accent(), 0.25f) : BG2, i == bestIdx ? accent() : BORDER, 10, i == bestIdx ? 2 : 1));
            row.setOnFocusChangeListener((v, has) -> {
                v.setBackground(round(has ? Ui.alpha(accent(), 0.30f) : (idx == bestIdx ? Ui.alpha(accent(), 0.18f) : BG2),
                        has || idx == bestIdx ? accent() : BORDER, 10, has ? 2.5f : 1f));
                scale(v, has ? 1.02f : 1f);
            });
            row.setOnClickListener(v -> {
                if (holder[0] != null) holder[0].dismiss();
                if (onPick != null) onPick.accept(idx);
            });
            LinearLayout.LayoutParams lp = matchWrap();
            lp.bottomMargin = dp(6);
            list.addView(row, lp);
            if (i == bestIdx) focus = row;
        }
        Builder b = new Builder(act, title).content(list).negative("取消", null);
        if (focus != null) b.focus(focus);
        Dialog dlg = b.show();
        holder[0] = dlg;
        return dlg;
    }

    public static String joinLabels(String[] labels, int[] keys, String key) {
        if (labels == null || keys == null) return "";
        for (int i = 0; i < Math.min(labels.length, keys.length); i++) {
            if (String.valueOf(keys[i]).equals(key)) return labels[i];
        }
        return "";
    }
}
