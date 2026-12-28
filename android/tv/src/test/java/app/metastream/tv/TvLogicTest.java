package app.metastream.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.KeyEvent;
import android.widget.EditText;
import android.widget.TextView;
import app.metastream.core.Core;
import app.metastream.core.Models;
import androidx.test.core.app.ApplicationProvider;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** TV-specific UI helpers, remote key mapping and label logic (1280dp / 720p landscape). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w1280dp-h720dp-land-xhdpi")
public class TvLogicTest {
    private Context ctx;
    private Core core;

    @Before
    public void setUp() throws Exception {
        ctx = ApplicationProvider.getApplicationContext();
        ctx.getSharedPreferences("metastream_prefs", Context.MODE_PRIVATE).edit().clear().commit();
        Field f = Core.class.getDeclaredField("instance");
        f.setAccessible(true);
        f.set(null, null);
        core = Core.init(ctx, "http://127.0.0.1:1");
    }

    // ---------------- TV toolkit ----------------

    @Test
    public void toggleLabel_joinLabels() {
        assertEquals("字幕：开启", TvUi.toggleLabel("字幕", true));
        assertEquals("字幕：关闭", TvUi.toggleLabel("字幕", false));

        String[] labels = {"最近添加", "最新上映", "评分排序"};
        int[] keys = {0, 1, 2};
        assertEquals("最新上映", TvUi.joinLabels(labels, keys, "1"));
        assertEquals("", TvUi.joinLabels(labels, keys, "9"));
        assertEquals("", TvUi.joinLabels(labels, keys, null));
        assertEquals("", TvUi.joinLabels(null, keys, "1"));
        assertEquals("", TvUi.joinLabels(labels, null, "1"));
    }

    @Test
    public void isDarkColor_andOnAccentFollowThemeAccent() {
        assertTrue(TvUi.isDarkColor(Color.BLACK));
        assertFalse(TvUi.isDarkColor(Color.WHITE));
        assertTrue(TvUi.isDarkColor(0xFF808080));
        assertFalse(TvUi.isDarkColor(0xFFC0C0C0));

        // default accent #00c8a0 is dark -> white text on accent buttons
        assertEquals(0xFFFFFFFF, TvUi.onAccent());

        Models.AuthStatus auth = new Models.AuthStatus();
        auth.ui = new Models.UIState();
        auth.ui.theme = "dark";
        auth.ui.accent = "#FFD700"; // bright gold -> dark text on accent
        core.auth = auth;
        assertEquals(0xFFFFD700, TvUi.accent());
        assertEquals(TvUi.DARK_TEXT, TvUi.onAccent());
    }

    @Test
    public void gridCols_computesColumnsForTvWidth() {
        assertEquals(1280, TvUi.widthDp());
        assertEquals(6, TvUi.gridCols(146, 96, 6));
        assertEquals(4, TvUi.gridCols(280, 96, 8));
        assertEquals(5, TvUi.gridCols(50, 0, 5));     // clamps min cell to 80dp -> 16 cols, capped at 5
        assertEquals(2, TvUi.gridCols(1000, 0, 8));   // always at least 2 columns
        assertEquals(4, TvUi.gridCols(220, 300, 10));
    }

    @Test
    public void buttonsAndChips_clickAndToggle() {
        AtomicInteger clicked = new AtomicInteger();
        TextView btn = TvUi.btn(ctx, "确定", true, v -> clicked.incrementAndGet());
        assertEquals("确定", btn.getText().toString());
        assertTrue(btn.isFocusable());
        assertTrue(btn.isClickable());
        assertTrue(btn.isEnabled());
        assertTrue(btn.performClick());
        assertEquals(1, clicked.get());

        assertEquals("暂停", TvUi.setBtnText(btn, "暂停").getText().toString());

        TvUi.enable(btn, false);
        assertFalse(btn.isEnabled());
        assertFalse(btn.isFocusable());
        assertEquals(0.42f, btn.getAlpha(), 1e-6);
        TvUi.enable(btn, true);
        assertTrue(btn.isEnabled());
        assertEquals(1f, btn.getAlpha(), 1e-6);

        List<Boolean> toggles = new ArrayList<>();
        TextView sw = TvUi.switchChip(ctx, "自动连播", false, true, toggles::add);
        assertEquals("自动连播：关闭", sw.getText().toString());
        assertEquals(Boolean.FALSE, sw.getTag());
        assertTrue(sw.performClick());
        assertEquals("自动连播：开启", sw.getText().toString());
        assertEquals(Boolean.TRUE, sw.getTag());
        sw.performClick();
        assertEquals("自动连播：关闭", sw.getText().toString());
        assertEquals(2, toggles.size());
        assertTrue(toggles.get(0));
        assertFalse(toggles.get(1));

        AtomicInteger disabledClicks = new AtomicInteger();
        TextView off = TvUi.switchChip(ctx, "已禁用", true, false, v -> disabledClicks.incrementAndGet());
        assertFalse(off.isEnabled());
        assertFalse(off.isFocusable());
        assertEquals(0.5f, off.getAlpha(), 1e-6);

        AtomicInteger chipClicks = new AtomicInteger();
        TextView chip = TvUi.chip(ctx, "仅115", false, v -> chipClicks.incrementAndGet());
        assertEquals(Boolean.FALSE, chip.getTag());
        chip.performClick();
        assertEquals(1, chipClicks.get());
        TvUi.setChip(chip, true);
        assertEquals(Boolean.TRUE, chip.getTag());
        TvUi.setChip(null, true); // must be a no-op

        TextView staticChip = TvUi.chip(ctx, "徽标", true, null);
        assertFalse(staticChip.isFocusable());
    }

    @Test
    public void inputsAndDrawables() {
        EditText et = TvUi.input(ctx, "服务器地址", "http://192.168.1.10:8080");
        assertEquals("http://192.168.1.10:8080", TvUi.str(et));
        assertEquals("http://192.168.1.10:8080", TvUi.raw(et));
        assertEquals("服务器地址", et.getHint().toString());

        EditText multi = TvUi.multiline(ctx, "备注", "第一行");
        assertFalse(multi.isSingleLine());
        assertEquals("第一行", TvUi.str(multi));

        assertNotNull(TvUi.round(0xFF112233, 0xFF445566, 12, 1.5f));
        assertNotNull(TvUi.oval(0xFF112233, 0xFF445566, 2));
        GradientDrawable rect = TvUi.round(0xFF112233, 0, 0, 0);
        assertEquals(GradientDrawable.RECTANGLE, rect.getShape());
        assertEquals(GradientDrawable.OVAL, TvUi.oval(0, 0, 0).getShape());

        assertEquals("line", TvUi.str(TvUi.input(ctx, "hint", "line")));
        EditText spaced = TvUi.input(ctx, "hint", "  trimmed  ");
        assertEquals("trimmed", TvUi.str(spaced));
        assertEquals("  trimmed  ", TvUi.raw(spaced));
        assertEquals(4, TvUi.dp(2)); // xhdpi density = 2
    }

    @Test
    public void themePalette_switchesBetweenDarkLightAndGlass() {
        Models.AuthStatus auth = new Models.AuthStatus();
        auth.ui = new Models.UIState();
        auth.ui.theme = "dark";
        auth.ui.accent = "#00c8a0";
        core.auth = auth;

        TvUi.applyTheme();
        assertFalse(TvUi.LIGHT);
        assertEquals(0xFF06090E, TvUi.BG);
        assertEquals(0xFF111925, TvUi.PANEL);
        assertEquals(0xFFFFFFFF, TvUi.FOCUS_TEXT);
        String darkKey = TvUi.themeKey();

        // 浅色主题：页面/面板/文字/输入控件整体切到亮色
        auth.ui.theme = "light";
        TvUi.applyTheme();
        assertTrue(TvUi.LIGHT);
        assertEquals(0xFFF2F5F8, TvUi.BG);
        assertEquals(0xFFFFFFFF, TvUi.PANEL);
        assertEquals(0xFF111A22, TvUi.TEXT);
        assertTrue(TvUi.FOCUS_TEXT != 0xFFFFFFFF);
        assertFalse(darkKey.equals(TvUi.themeKey()));

        // 自定义浅色背景色即使主题为深色也按亮色处理
        auth.ui.theme = "dark";
        auth.ui.bgColor = "#f0f0f0";
        TvUi.applyTheme();
        assertTrue(TvUi.LIGHT);
        assertEquals(0xFFF0F0F0, TvUi.BG);

        // 背景图 → 液态玻璃：根背景透明、面板半透明、主题 key 带 G 标记
        auth.ui.bgColor = "";
        auth.ui.bgImage = "bg1.jpg";
        TvUi.applyTheme();
        assertTrue(TvUi.glass());
        assertEquals(0x00000000, TvUi.BG);
        assertTrue(Color.alpha(TvUi.PANEL) < 255);
        assertTrue(TvUi.themeKey().contains("|G|"));

        // 播放器强制影院深色
        TvUi.applyDarkPalette();
        assertFalse(TvUi.LIGHT);
        assertEquals(0xFF06090E, TvUi.BG);
        assertEquals(0xFFFFFFFF, TvUi.FOCUS_TEXT);
    }

    @Test
    public void denseGrid_helpersKeepPosterAspectNearCellWidth() {
        assertEquals(1280, TvUi.widthDp());
        assertEquals(7, TvUi.gridCols(94, 218, 7));          // 1062dp / 94 → 11, capped at 7
        assertEquals(144, TvUi.gridCellWidthDp(7, 218));      // (1280 - 218 - 48) / 7
        assertEquals(TvUi.dp(200), TvUi.posterH(7, 218));     // 144 * 1.42 = 204 → clamped 200
        assertTrue(TvUi.posterH(4, 218) <= TvUi.dp(200));
        assertTrue(TvUi.gridCellWidthDp(1, 1200) >= 56);      // never collapses below 56dp
    }

    @Test
    public void qualityCaption_matchesQualityCodes() {
        assertEquals("原画", TvPlayerActivity.qualityCaption("original"));
        assertEquals("1080P", TvPlayerActivity.qualityCaption("1080"));
        assertEquals("720P", TvPlayerActivity.qualityCaption("720"));
        assertEquals("480P", TvPlayerActivity.qualityCaption("480"));
        assertEquals("原画", TvPlayerActivity.qualityCaption(null));
        assertEquals("原画", TvPlayerActivity.qualityCaption(""));
    }

    // ---------------- player remote helpers ----------------

    @Test
    public void mediaKeys_areRecognised() {
        int[] mediaKeys = {
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP};
        for (int k : mediaKeys) assertTrue("media key " + k, TvPlayerActivity.isMediaKey(k));

        int[] otherKeys = {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_VOLUME_UP};
        for (int k : otherKeys) assertFalse("non-media key " + k, TvPlayerActivity.isMediaKey(k));
    }

    @Test
    public void episodeLabels() {
        assertEquals("", TvPlayerActivity.epLabel(null));

        Models.Episode labelled = new Models.Episode();
        labelled.label = "第 1 集 · 试播集";
        labelled.season = 1;
        labelled.episode = 1;
        labelled.title = "Pilot";
        assertEquals("第 1 集 · 试播集", TvPlayerActivity.epLabel(labelled));

        Models.Episode numbered = new Models.Episode();
        numbered.season = 1;
        numbered.episode = 2;
        numbered.title = "猫在袋中";
        assertEquals("S01E02 · 猫在袋中", TvPlayerActivity.epLabel(numbered));

        Models.Episode noTitle = new Models.Episode();
        noTitle.season = 12;
        noTitle.episode = 3;
        assertEquals("S12E03", TvPlayerActivity.epLabel(noTitle));

        Models.Episode titleOnly = new Models.Episode();
        titleOnly.title = "特别篇";
        assertEquals("特别篇", TvPlayerActivity.epLabel(titleOnly));

        Models.Episode fileOnly = new Models.Episode();
        fileOnly.fileName = "movie.mkv";
        assertEquals("movie.mkv", TvPlayerActivity.epLabel(fileOnly));

        Models.Episode bare = new Models.Episode();
        assertEquals("", TvPlayerActivity.epLabel(bare));
        bare.fileName = null;
        assertEquals("视频", TvPlayerActivity.epLabel(bare));
    }

    @Test
    public void rateLabels() {
        assertEquals("1x", TvPlayerActivity.rateLabel(1.0));
        assertEquals("2x", TvPlayerActivity.rateLabel(2.0));
        assertEquals("3x", TvPlayerActivity.rateLabel(3.0));
        assertEquals("0.5x", TvPlayerActivity.rateLabel(0.5));
        assertEquals("0.75x", TvPlayerActivity.rateLabel(0.75));
        assertEquals("1.25x", TvPlayerActivity.rateLabel(1.25));
        assertEquals("1.5x", TvPlayerActivity.rateLabel(1.5));
        assertEquals("1.2x", TvPlayerActivity.rateLabel(1.2));
    }

    // ---------------- detail resource labels ----------------

    @Test
    public void resourceCardLabels_mirrorWeb() {
        assertEquals("复制磁力", TvDetailActivity.copyLabelForKind("magnet"));
        assertEquals("复制电驴", TvDetailActivity.copyLabelForKind("ed2k"));
        assertEquals("复制", TvDetailActivity.copyLabelForKind("115"));
        assertEquals("复制", TvDetailActivity.copyLabelForKind(null));

        assertEquals("转存并播放", TvDetailActivity.actionLabelForKind("115"));
        assertEquals("115云下载", TvDetailActivity.actionLabelForKind("magnet"));
        assertEquals("115云下载", TvDetailActivity.actionLabelForKind("ed2k"));
    }
}
