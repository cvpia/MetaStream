package app.metastream.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.widget.EditText;
import android.widget.TextView;
import app.metastream.core.Core;
import app.metastream.core.Models;
import androidx.test.core.app.ApplicationProvider;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Mobile design-system helpers: theme palette, chips and formatting utilities (xxhdpi phone). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w411dp-h891dp-port-xxhdpi")
public class MobileLogicTest {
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

    @Test
    public void palette_followsDarkAndLightTheme() {
        // default server UI is dark
        assertFalse(Widgets.light());
        assertEquals(0xFF0B0F14, Widgets.bg());
        assertEquals(0xFF131A22, Widgets.panel());
        assertEquals(0xFF1B2531, Widgets.panel2());
        assertEquals(0xFFE9EEF4, Widgets.text());
        assertEquals(0xFF8A97A6, Widgets.muted());
        assertEquals(0xFF233040, Widgets.border());
        assertEquals(0xFF00C8A0, Widgets.accent());

        Models.AuthStatus auth = new Models.AuthStatus();
        auth.ui = new Models.UIState();
        auth.ui.theme = "light";
        auth.ui.accent = "#123456";
        core.auth = auth;
        assertTrue(Widgets.light());
        assertEquals(0xFFF2F5F8, Widgets.bg());
        assertEquals(0xFFFFFFFF, Widgets.panel());
        assertEquals(0xFFE9EEF3, Widgets.panel2());
        assertEquals(0xFF111A22, Widgets.text());
        assertEquals(0xFF5D6B7A, Widgets.muted());
        assertEquals(0xFFD5DDE6, Widgets.border());
        assertEquals(0xFF123456, Widgets.accent());
    }

    @Test
    public void isDarkColor_usesPerceivedLuminance() {
        assertTrue(Widgets.isDarkColor(Color.BLACK));
        assertFalse(Widgets.isDarkColor(Color.WHITE));
        assertTrue(Widgets.isDarkColor(Widgets.DANGER));
        assertFalse(Widgets.isDarkColor(0xFF909090));
        assertTrue(Widgets.isDarkColor(0xFF8B8B8B));
    }

    @Test
    public void optionLabels_andEllipsize() {
        List<Models.Option> opts = new ArrayList<>(Arrays.asList(
                new Models.Option("added", "最近添加"),
                new Models.Option("rating", "评分排序")));
        assertEquals("评分排序", Widgets.optLabel(opts, "rating"));
        assertEquals("missing", Widgets.optLabel(opts, "missing"));
        assertEquals("最近添加", Widgets.optLabel(opts, "added"));
        assertEquals("k", Widgets.optLabel(null, "k"));
        assertEquals("", Widgets.optLabel(null, null));
        assertEquals("", Widgets.optLabel(opts, null));

        assertEquals("", Widgets.ellipsize(null, 5));
        assertEquals("short", Widgets.ellipsize("short", 10));
        assertEquals("123", Widgets.ellipsize("123", 3));
        assertEquals("12345…", Widgets.ellipsize("1234567890", 5));
    }

    @Test
    public void chipsTitlesAndInputs_buildProgrammaticViews() {
        AtomicInteger clicks = new AtomicInteger();
        TextView chip = Widgets.chip(ctx, "中文", true, v -> clicks.incrementAndGet());
        assertEquals("中文", chip.getText().toString());
        assertTrue(chip.getBackground() instanceof GradientDrawable);
        assertTrue(chip.performClick());
        assertEquals(1, clicks.get());

        TextView offChip = Widgets.chip(ctx, "动作", false, null);
        assertEquals("动作", offChip.getText().toString());
        assertFalse(offChip.isClickable());

        assertEquals("沙丘2", Widgets.title(ctx, "沙丘2").getText().toString());
        assertEquals("说明文字", Widgets.hint(ctx, "说明文字").getText().toString());
        assertEquals("标签", Widgets.label(ctx, "标签").getText().toString());

        EditText host = Widgets.input(ctx, "服务器地址", "http://192.168.1.10:8080");
        assertEquals("服务器地址", host.getHint().toString());
        assertEquals("http://192.168.1.10:8080", host.getText().toString());

        EditText pwd = Widgets.password(ctx, "密码", "");
        assertEquals("", pwd.getText().toString());

        assertEquals(6, Widgets.dp(2)); // xxhdpi density = 3
    }
}
