package app.metastream.tv;

import android.app.Activity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;

/** Shared TV "run mode" cards, identical copy to the phone chooser and settings pane. */
final class TvModeCards {
    static final String SERVER_TITLE = "连接本项目服务端";
    static final String SERVER_DESC = "手机与 TV 共用服务端上的 115 账号、影视库、STRM 与自动转存配置；需先部署 Go 服务端。";
    static final String LOCAL_TITLE = "本地独立运行";
    static final String LOCAL_DESC = "无需服务端：TV 内直连 115、Cue 网关与 PanSou，扫描转存与 SQLite 影视库、STRM 文件全部保存在本机；STRM 播放地址指向服务端免库 302 接口（可在设置里填写）。随时可在设置中切换。";

    private TvModeCards() {
    }

    static LinearLayout build(Activity act, boolean localMode, boolean hasChoice, Consumer<Boolean> onChoose) {
        LinearLayout box = TvUi.vbox(act);
        // --- server card ---
        LinearLayout serverCard = TvUi.card(act);
        serverCard.addView(TvUi.tv(act, SERVER_TITLE, 19, TvUi.TEXT, true));
        serverCard.addView(TvUi.hint(act, SERVER_DESC));
        serverCard.addView(TvUi.vgap(act, 10));
        boolean serverCurrent = hasChoice && !localMode;
        String serverLabel = serverCurrent ? "✓ 当前使用 · 服务端媒体库" : (hasChoice ? "切换为服务端媒体库" : "连接服务端");
        TextView serverBtn = TvUi.btn(act, serverLabel, !serverCurrent, v -> {
            if (!serverCurrent && onChoose != null) onChoose.accept(false);
        });
        if (serverCurrent) {
            serverBtn.setEnabled(false);
            serverBtn.setAlpha(0.7f);
        }
        serverCard.addView(serverBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(serverCard, TvUi.matchWrap());
        box.addView(TvUi.vgap(act, 14));
        // --- local card ---
        LinearLayout localCard = TvUi.card(act);
        localCard.addView(TvUi.tv(act, LOCAL_TITLE, 19, TvUi.TEXT, true));
        localCard.addView(TvUi.hint(act, LOCAL_DESC));
        localCard.addView(TvUi.vgap(act, 10));
        boolean localCurrent = hasChoice && localMode;
        String localLabel = localCurrent ? "✓ 当前使用 · 本地媒体库" : (hasChoice ? "切换为本地媒体库" : "进入本地独立模式");
        TextView localBtn = TvUi.btn(act, localLabel, !localCurrent, v -> {
            if (!localCurrent && onChoose != null) onChoose.accept(true);
        });
        if (localCurrent) {
            localBtn.setEnabled(false);
            localBtn.setAlpha(0.7f);
        }
        localCard.addView(localBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(localCard, TvUi.matchWrap());
        return box;
    }
}
