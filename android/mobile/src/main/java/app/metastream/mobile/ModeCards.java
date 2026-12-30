package app.metastream.mobile;

import android.app.Activity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import com.google.android.material.button.MaterialButton;
import java.util.function.Consumer;

/**
 * Shared "run mode" cards used by both the first-install chooser and the settings
 * run-mode pane, so copy and behaviour stay identical.
 */
final class ModeCards {
    static final String SERVER_TITLE = "连接本项目服务端";
    static final String SERVER_DESC = "手机与 TV 共用服务端上的 115 账号、影视库、STRM 与自动转存配置；需先部署 Go 服务端。";
    static final String LOCAL_TITLE = "本地独立运行";
    static final String LOCAL_DESC = "无需服务端：App 内直连 115、Cue 网关与 PanSou，扫描转存与 SQLite 影视库、STRM 文件全部保存在本机；STRM 播放地址指向服务端免库 302 接口（可在设置里填写）。随时可在设置中切换。";

    private ModeCards() {
    }

    /**
     * @param localMode current runtime mode (ignored when hasChoice is false)
     * @param hasChoice true when a mode is already active (settings); false on first install
     * @param onChoose  receives true for local mode, false for server mode
     */
    static LinearLayout build(Activity act, boolean localMode, boolean hasChoice, Consumer<Boolean> onChoose) {
        LinearLayout box = Widgets.vbox(act);
        // --- server card ---
        LinearLayout serverCard = Widgets.card(act);
        Widgets.marginTop(serverCard, hasChoice ? 0 : 20);
        serverCard.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        serverCard.addView(Widgets.tv(act, SERVER_TITLE, 16, Widgets.text(), true));
        serverCard.addView(Widgets.hint(act, SERVER_DESC));
        boolean serverCurrent = hasChoice && !localMode;
        String serverBtnLabel = serverCurrent ? "✓ 当前使用 · 服务端媒体库" : (hasChoice ? "切换为服务端媒体库" : "连接服务端");
        MaterialButton serverBtn = Widgets.btn(act, serverBtnLabel, !serverCurrent, v -> {
            if (onChoose != null) onChoose.accept(false);
        });
        if (serverCurrent) {
            serverBtn.setEnabled(false);
            serverBtn.setAlpha(0.7f);
        }
        serverCard.addView(serverBtn);
        box.addView(serverCard);

        // --- local card ---
        LinearLayout localCard = Widgets.card(act);
        Widgets.marginTop(localCard, 14);
        localCard.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        localCard.addView(Widgets.tv(act, LOCAL_TITLE, 16, Widgets.text(), true));
        localCard.addView(Widgets.hint(act, LOCAL_DESC));
        boolean localCurrent = hasChoice && localMode;
        String localBtnLabel = localCurrent ? "✓ 当前使用 · 本地媒体库" : (hasChoice ? "切换为本地媒体库" : "进入本地独立模式");
        MaterialButton localBtn = Widgets.btn(act, localBtnLabel, !localCurrent, v -> {
            if (onChoose != null) onChoose.accept(true);
        });
        if (localCurrent) {
            localBtn.setEnabled(false);
            localBtn.setAlpha(0.7f);
        }
        localCard.addView(localBtn);
        box.addView(localCard);
        return box;
    }
}
