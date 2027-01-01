import SwiftUI
import UIKit
import PhotosUI

private let ADMIN_TABS: [(String, String)] = [
    ("appearance", "外观皮肤"), ("pan115", "115 网盘"), ("jying", "聚影账号"), ("tmdb", "TMDB 与代理"),
    ("play", "播放与加速"), ("dirs", "目录分类"), ("autoplan", "自动转存"), ("accounts", "账号管理"),
    ("security", "访问安全"), ("logs", "日志中心"), ("about", "关于"), ("server", "服务器地址")
]

struct SettingsView: View {
    @ObservedObject var state: AppState
    var forcedTab: String? = nil

    @State private var tab = "appearance"

    private var theme: ThemeColors { state.theme }

    var body: some View {
        ZStack {
            AppBackground(theme: theme)
            VStack(spacing: 0) {
                if state.isAdmin {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(ADMIN_TABS, id: \.0) { item in
                                ChipView(label: item.1, selected: tab == item.0, theme: theme) {
                                    withAnimation(.easeInOut(duration: 0.15)) { tab = item.0 }
                                }
                            }
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                    }
                }
                ScrollView {
                    Group {
                        if state.isAdmin {
                            adminContent
                                .id(tab)
                        } else {
                            ProfilePane(state: state)
                        }
                    }
                    .padding(14)
                    .frame(maxWidth: 980, alignment: .topLeading)
                    .frame(maxWidth: .infinity)
                    .padding(.bottom, 28)
                }
            }
        }
        .navigationTitle("设置")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    state.showTVScanner = true
                } label: {
                    Image(systemName: "qrcode.viewfinder").foregroundColor(theme.text)
                }
            }
        }
        .onAppear {
            applyPendingTabs()
        }
        .onChange(of: forcedTab) { _ in applyPendingTabs() }
        .onChange(of: state.pendingSettingsTab) { _ in applyPendingTabs() }
        .onChange(of: state.isAdmin) { _ in if !state.isAdmin { tab = "profile" } else if tab == "profile" { tab = "appearance" } }
    }

    @ViewBuilder
    private var adminContent: some View {
        switch tab {
        case "appearance": AppearancePane(state: state)
        case "pan115": Pan115Pane(state: state)
        case "jying": JyingPane(state: state)
        case "tmdb": TmdbPane(state: state)
        case "play": PlayPane(state: state)
        case "dirs": DirsPane(state: state)
        case "autoplan": AutoPlanPane(state: state)
        case "accounts": AccountsPane(state: state)
        case "security":
            VStack(spacing: 14) { PasswordChangeCard(state: state); Spacer(minLength: 40) }
        case "logs": LogsPane(state: state)
        case "about": AboutPane(state: state)
        default: ServerPane(state: state)
        }
    }

    private func applyPendingTabs() {
        if let f = forcedTab, ADMIN_TABS.contains(where: { $0.0 == f }), state.isAdmin { tab = f }
        if let p = state.pendingSettingsTab {
            if state.isAdmin && ADMIN_TABS.contains(where: { $0.0 == p }) { tab = p }
            state.pendingSettingsTab = nil
        }
    }
}

// MARK: - Shared building blocks

struct SettingsCard<Content: View>: View {
    let title: String
    var subtitle: String = ""
    let theme: ThemeColors
    let content: () -> Content

    init(title: String, subtitle: String = "", theme: ThemeColors, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self.subtitle = subtitle
        self.theme = theme
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.headline).foregroundColor(theme.text)
            if !subtitle.isEmpty { Text(subtitle).font(.caption).foregroundColor(theme.muted).fixedSize(horizontal: false, vertical: true) }
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard(theme, radius: 14, pad: 14)
    }
}

struct LabeledInput: View {
    let label: String
    let placeholder: String
    @Binding var text: String
    var isSecure: Bool = false
    var keyboard: UIKeyboardType = .default

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(label).font(.caption).foregroundColor(.secondary)
            Group {
                if isSecure { SecureField(placeholder, text: $text) }
                else { TextField(placeholder, text: $text) }
            }
            .textFieldStyle(.roundedBorder)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .keyboardType(keyboard)
        }
    }
}

struct PrimaryAction: View {
    let title: String
    let theme: ThemeColors
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: 13.5, weight: .semibold)).foregroundColor(.black)
                .padding(.horizontal, 18).padding(.vertical, 9)
                .background(theme.accent.opacity(enabled ? 1 : 0.45)).clipShape(Capsule())
        }
        .disabled(!enabled)
    }
}

struct SecondaryAction: View {
    let title: String
    let theme: ThemeColors
    var roleDanger: Bool = false
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: 13, weight: .medium)).foregroundColor(roleDanger ? theme.danger : theme.text)
                .padding(.horizontal, 14).padding(.vertical, 8)
                .background(theme.panel2).clipShape(Capsule())
                .overlay(Capsule().stroke(theme.border, lineWidth: 1))
        }
        .disabled(!enabled)
    }
}

func kvLine(_ k: String, _ v: String, _ theme: ThemeColors, okColor: Color? = nil) -> some View {
    HStack {
        Text(k).font(.subheadline).foregroundColor(theme.muted)
        Spacer()
        Text(v).font(.subheadline).foregroundColor(okColor ?? theme.text).multilineTextAlignment(.trailing)
    }
}

// MARK: - Personal profile & security

struct ProfilePane: View {
    @ObservedObject var state: AppState
    @State private var playMode = "302"
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "\(state.user?.username ?? "") · \(Fmt.roleLabel(state.user?.role ?? "guest"))", subtitle: "当前账号能做什么由管理员在「账号管理」中配置；后台配置仅管理员可见。", theme: theme) {
                kvLine("播放视频", state.user?.canPlay == true ? "✓ 已开通" : "未开通", theme, okColor: state.user?.canPlay == true ? theme.ok : theme.muted)
                kvLine("发现页添加资源（查找 / 转存 / 云下载）", state.user?.canAdd == true ? "✓ 已开通" : "未开通", theme, okColor: state.user?.canAdd == true ? theme.ok : theme.muted)
                kvLine("NAS 纯转发（服务器转发 / 转封装 / 转码）", state.user?.canRelay == true ? "✓ 已开通" : "未开通", theme, okColor: state.user?.canRelay == true ? theme.ok : theme.muted)
            }
            SettingsCard(title: "默认播放方式", subtitle: state.user?.canRelay == true ? "起播时优先走 115 CDN 302 直连，或由 NAS 纯转发视频流。" : "当前账号未开通 NAS 纯转发权限，固定使用 115 CDN 302 直连。", theme: theme) {
                HStack(spacing: 8) {
                    ChipView(label: "115 CDN 302 直连", selected: playMode == "302", theme: theme) { if state.user?.canRelay == true { playMode = "302" } else { state.showToast("当前账号未开通 NAS 纯转发权限") } }
                    ChipView(label: "NAS 纯转发", selected: playMode == "relay", theme: theme) { if state.user?.canRelay == true { playMode = "relay" } else { state.showToast("当前账号未开通 NAS 纯转发权限") } }
                }
                PrimaryAction(title: "保存默认播放方式", theme: theme) {
                    Task {
                        do {
                            let u = try await state.meta.setPlayMode(playMode)
                            if let u { state.auth?.user = u }
                            state.showToast("默认播放方式已保存")
                        } catch let e as ApiError { state.showToast(e.message) } catch { state.showToast("保存失败") }
                    }
                }
            }
            PasswordChangeCard(state: state)
            ServerPane(state: state)
            SettingsCard(title: "退出登录", subtitle: "退出后需要重新输入账号密码才能访问。", theme: theme) {
                SecondaryAction(title: "退出当前账号", theme: theme, roleDanger: true) { Task { await state.logout() } }
            }
        }
        .onAppear { playMode = state.user?.playMode == "relay" ? "relay" : "302" }
    }
}

struct PasswordChangeCard: View {
    @ObservedObject var state: AppState
    @State private var oldPw = ""
    @State private var newPw = ""
    @State private var newPw2 = ""
    private var theme: ThemeColors { state.theme }

    var body: some View {
        SettingsCard(title: "修改密码", subtitle: "修改后其它设备上该账号的登录会失效，当前设备保持登录。", theme: theme) {
            LabeledInput(label: "当前密码", placeholder: "输入当前密码", text: $oldPw, isSecure: true)
            LabeledInput(label: "新密码（4–64 位）", placeholder: "输入新密码", text: $newPw, isSecure: true)
            LabeledInput(label: "确认新密码", placeholder: "再次输入新密码", text: $newPw2, isSecure: true)
            PrimaryAction(title: "修改密码", theme: theme, enabled: !oldPw.isEmpty && newPw.count >= 4) {
                guard newPw.count >= 4 && newPw.count <= 64 else { state.showToast("新密码长度需为 4–64 位"); return }
                guard newPw == newPw2 else { state.showToast("两次新密码不一致"); return }
                Task {
                    do {
                        try await state.meta.changePassword(old: oldPw, new: newPw)
                        oldPw = ""; newPw = ""; newPw2 = ""
                        state.showToast("密码已修改")
                    } catch let e as ApiError { state.showToast("修改失败：" + e.message) } catch { state.showToast("修改失败") }
                }
            }
        }
    }
}

// MARK: - Appearance

struct AppearancePane: View {
    @ObservedObject var state: AppState
    @State private var bgColorDraft = ""
    @State private var hexAccent = ""
    @State private var busy = false
    @State private var photoItem: PhotosPickerItem?
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "主题模式与主题色", subtitle: "设置会同步到服务端，所有设备共享同一套外观。", theme: theme) {
                HStack(spacing: 8) {
                    ForEach([("dark", "深色"), ("light", "浅色"), ("system", "跟随系统")], id: \.0) { k, label in
                        ChipView(label: label, selected: state.ui.theme == k, theme: theme) {
                            Task { await save(theme: k) }
                        }
                    }
                }
                Text("主题强调色").font(.caption).foregroundColor(theme.muted)
                HStack(spacing: 12) {
                    ForEach(ThemeColors.accentOptions, id: \.self) { hex in
                        Button { Task { await save(accent: hex) } } label: {
                            Circle().fill(Color(hex: hex)).frame(width: 32, height: 32)
                                .overlay(Circle().stroke(state.ui.accent.lowercased() == hex ? Color.white : Color.clear, lineWidth: 3))
                        }
                    }
                }
                HStack {
                    LabeledInput(label: "自定义主题色 Hex", placeholder: "#00c8a0", text: $hexAccent)
                    Button("应用") {
                        var h = hexAccent.trimmingCharacters(in: .whitespaces)
                        if !h.hasPrefix("#") { h = "#" + h }
                        Task { await save(accent: h) }
                    }.buttonStyle(.borderedProminent).tint(theme.accent).padding(.top, 18)
                }
            }

            SettingsCard(title: "自定义背景色", subtitle: "留空使用默认背景色；填写后自动按亮度匹配深浅文字。", theme: theme) {
                LabeledInput(label: "背景色 Hex", placeholder: "#0B0F14（留空恢复默认）", text: $bgColorDraft)
                HStack(spacing: 8) {
                    ForEach(["#0B0F14", "#122033", "#1A1712", "#101B16", "#F2F5F8"], id: \.self) { c in
                        Button { bgColorDraft = c; Task { await save(bgColor: c) } } label: {
                            RoundedRectangle(cornerRadius: 6).fill(Color(hex: c)).frame(width: 32, height: 32).overlay(RoundedRectangle(cornerRadius: 6).stroke(theme.border))
                        }
                    }
                }
                HStack(spacing: 10) {
                    PrimaryAction(title: "保存背景色", theme: theme, enabled: !busy) { Task { await save(bgColor: bgColorDraft) } }
                    SecondaryAction(title: "恢复默认背景色", theme: theme, enabled: !busy) { bgColorDraft = ""; Task { await save(bgColor: "") } }
                }
            }

            SettingsCard(title: "液态玻璃背景图", subtitle: "上传一张高清壁纸开启液态玻璃毛玻璃卡片效果；移除后回到纯色主题。", theme: theme) {
                if !state.ui.bgImage.isEmpty {
                    CachedImageView(path: state.ui.bgImage, contentMode: .fill).frame(height: 140).clipShape(RoundedRectangle(cornerRadius: 10))
                }
                HStack(spacing: 10) {
                    PhotosPicker(selection: $photoItem, matching: .images, photoLibrary: .shared()) {
                        Text(busy ? "上传中…" : "从相册选择并上传").font(.system(size: 13, weight: .semibold)).foregroundColor(.black)
                            .padding(.horizontal, 14).padding(.vertical, 9).background(theme.accent).clipShape(Capsule())
                    }
                    if !state.ui.bgImage.isEmpty {
                        SecondaryAction(title: "移除背景图", theme: theme, roleDanger: true, enabled: !busy) {
                            Task {
                                busy = true
                                do {
                                    if let ui = try await state.meta.deleteBackground() { applyUI(ui) }
                                    state.showToast("已移除自定义背景图")
                                } catch { state.showToast("移除失败") }
                                busy = false
                            }
                        }
                    }
                }
            }
        }
        .onAppear { bgColorDraft = state.ui.bgColor }
        .onChange(of: photoItem) { item in
            guard let item else { return }
            Task {
                busy = true
                if let data = try? await item.loadTransferable(type: Data.self) {
                    do {
                        if let ui = try await state.meta.uploadBackground(data, filename: "bg.jpg") { applyUI(ui) }
                        state.showToast("背景图已应用，液态玻璃皮肤已开启")
                    } catch { state.showToast("背景图上传失败") }
                }
                photoItem = nil
                busy = false
            }
        }
    }

    private func applyUI(_ ui: UIState) {
        state.boot?.ui = ui
        state.auth?.ui = ui
        state.objectWillChange.send()
    }

    private func save(theme th: String? = nil, accent ac: String? = nil, bgColor bc: String? = nil) async {
        let cur = state.ui
        do {
            if let ui = try await state.meta.saveUi(theme: th ?? cur.theme, accent: ac ?? cur.accent, bgColor: bc, bgImage: nil) {
                applyUI(ui)
            }
            state.showToast("外观设置已保存")
        } catch let e as ApiError { state.showToast(e.message) } catch { state.showToast("保存失败") }
    }
}

// MARK: - 115 Pan

struct Pan115Pane: View {
    @ObservedObject var state: AppState
    @State private var channels: [QRChannel] = []
    @State private var channel = "wechatmini"
    @State private var qrUid = ""
    @State private var qrPayload = ""
    @State private var qrImageData: Data?
    @State private var qrMsg = "请选择扫码渠道后生成二维码"
    @State private var qrActive = false
    @State private var qrGen = 0
    @State private var cookieText = ""
    @State private var busy = false
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "115 网盘账号", subtitle: "Cookie 保存在服务端，用于 115 分享转存、取直链和云下载。", theme: theme) {
                if let acc = state.boot?.pan115.account {
                    kvLine("昵称", acc.userName.isEmpty ? (acc.userId.isEmpty ? "已登录" : acc.userId) : acc.userName, theme)
                    kvLine("会员有效期", Fmt.expireText115(acc), theme)
                    if acc.spaceTotal > 0 {
                        kvLine("空间使用", "\(Fmt.fmtSize(acc.spaceUse)) / \(Fmt.fmtSize(acc.spaceTotal))", theme)
                    }
                } else {
                    Text(state.boot?.pan115.hasCookie == true ? "已配置 Cookie" : "尚未登录 115 网盘").font(.subheadline).foregroundColor(theme.muted)
                }
                HStack(spacing: 10) {
                    SecondaryAction(title: "刷新账号信息", theme: theme) {
                        Task {
                            do { _ = try await state.meta.account115(); try? await state.refreshBoot() }
                            catch { state.showToast("刷新失败") }
                        }
                    }
                    SecondaryAction(title: "退出 115 登录", theme: theme, roleDanger: true) {
                        Task {
                            do { try await state.meta.logout115(); try? await state.refreshBoot(); state.showToast("已退出 115 登录") }
                            catch { state.showToast("操作失败") }
                        }
                    }
                }
            }

            SettingsCard(title: "扫码登录 115", subtitle: "使用 115 官方 App 或指定渠道 App 扫码。", theme: theme) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        let chs = channels.isEmpty ? [QRChannel(key: "wechatmini", label: "微信小程序"), QRChannel(key: "android", label: "115 安卓"), QRChannel(key: "ios", label: "115 iOS")] : channels
                        ForEach(chs, id: \.key) { c in
                            ChipView(label: c.label, selected: channel == c.key, theme: theme) { channel = c.key }
                        }
                    }
                }
                if let imgData = qrImageData, let uiImg = UIImage(data: imgData) {
                    Image(uiImage: uiImg).interpolation(.none).resizable().aspectRatio(contentMode: .fit)
                        .frame(width: 210, height: 210).padding(12).background(Color.white).clipShape(RoundedRectangle(cornerRadius: 14))
                        .frame(maxWidth: .infinity)
                } else if !qrPayload.isEmpty {
                    QRCodeView(payload: qrPayload, size: 210).frame(maxWidth: .infinity)
                }
                Text(qrMsg).font(.caption).foregroundColor(qrMsg.contains("成功") ? theme.ok : theme.muted)
                PrimaryAction(title: qrActive ? "正在等待扫码…" : "生成登录二维码", theme: theme, enabled: !qrActive) { startQR() }
            }

            SettingsCard(title: "手动粘贴 Cookie", subtitle: "高级选项：可直接粘贴包含 UID、CID、SEID 的 115 Cookie。", theme: theme) {
                TextEditor(text: $cookieText).frame(height: 96).scrollContentBackground(.hidden).background(theme.panel2).clipShape(RoundedRectangle(cornerRadius: 8))
                PrimaryAction(title: "保存 Cookie", theme: theme, enabled: !cookieText.trimmingCharacters(in: .whitespaces).isEmpty && !busy) {
                    Task {
                        busy = true
                        do {
                            try await state.meta.savePanCookie(cookieText)
                            cookieText = ""
                            try? await state.refreshBoot()
                            state.showToast("115 Cookie 已保存")
                        } catch let e as ApiError { state.showToast(e.message) } catch { state.showToast("保存失败") }
                        busy = false
                    }
                }
            }
        }
        .task { try? await state.ensureBoot(); try? await state.refreshBoot(); channels = (try? await state.meta.qrChannels())?.channels ?? [] }
        .onDisappear { qrActive = false; qrGen += 1 }
    }

    private func startQR() {
        qrActive = true; qrBusyReset()
        qrGen += 1
        let gen = qrGen
        qrMsg = "正在生成二维码…"
        Task {
            do {
                let s = try await state.meta.qrStart(app: channel)
                if gen != qrGen { return }
                qrUid = s.uid
                qrImageData = SubtitleParser.decodeBase64(s.image)
                qrPayload = s.qrcode.isEmpty ? s.image : s.qrcode
                qrMsg = "请使用对应 App 扫描二维码"
                pollQR(uid: s.uid, gen: gen)
            } catch {
                qrActive = false
                qrMsg = "二维码生成失败，请检查网络"
            }
        }
    }

    private func qrBusyReset() { qrUid = ""; qrPayload = ""; qrImageData = nil }

    private func pollQR(uid: String, gen: Int) {
        Task {
            while gen == qrGen && qrActive {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                if gen != qrGen || !qrActive { return }
                do {
                    let r = try await state.meta.qrStatus(uid: uid)
                    if r.status == 0 { qrMsg = r.msg?.isEmpty == false ? r.msg! : "等待手机扫码…" }
                    else if r.status == 1 { qrMsg = "已扫码，请在手机上点击「确认登录」" }
                    else if r.status == 2 && r.done {
                        qrActive = false
                        qrMsg = r.cookieSaved ? "登录成功，正在刷新账号信息…" : "已确认，正在保存 Cookie…"
                        try? await Task.sleep(nanoseconds: 1_200_000_000)
                        try? await state.refreshBoot()
                        _ = try? await state.meta.account115()
                        qrMsg = "115 扫码登录成功"
                        qrUid = ""; qrImageData = nil; qrPayload = ""
                        return
                    } else if r.status >= 3 || (r.retry && r.status != 0) {
                        qrActive = false
                        qrMsg = r.msg?.isEmpty == false ? r.msg! : "二维码已过期或扫码被取消，请重新生成"
                        return
                    } else {
                        qrMsg = r.msg?.isEmpty == false ? r.msg! : "等待扫码确认…"
                    }
                } catch { }
            }
        }
    }
}

// MARK: - Jying / TMDB / Play / Dirs

struct JyingPane: View {
    @ObservedObject var state: AppState
    @State private var baseUrl = "https://www.jying.top"
    @State private var username = ""
    @State private var password = ""
    private var theme: ThemeColors { state.theme }

    var body: some View {
        SettingsCard(title: "聚影账号", subtitle: "聚影用于查找影片对应的 115 分享、磁力与电驴资源。密码保存在服务端，留空表示保持原密码。", theme: theme) {
            LabeledInput(label: "聚影站点地址", placeholder: "https://www.jying.top", text: $baseUrl, keyboard: .URL)
            LabeledInput(label: "账号（邮箱 / 用户名）", placeholder: "聚影账号", text: $username)
            LabeledInput(label: "密码", placeholder: state.boot?.jying.hasPassword == true ? "已设置（留空保持不变）" : "请输入密码", text: $password, isSecure: true)
            PrimaryAction(title: "保存聚影账号", theme: theme, enabled: !username.trimmingCharacters(in: .whitespaces).isEmpty) {
                Task {
                    do {
                        try await state.meta.saveJying(baseUrl: baseUrl, username: username, password: password)
                        password = ""
                        try? await state.refreshBoot()
                        state.showToast("聚影账号已保存")
                    } catch let e as ApiError { state.showToast("保存失败：" + e.message) } catch { state.showToast("保存失败") }
                }
            }
        }
        .task {
            try? await state.ensureBoot()
            if let j = state.boot?.jying { baseUrl = j.baseUrl; username = j.username }
        }
    }
}

struct TmdbPane: View {
    @ObservedObject var state: AppState
    @State private var cfg = TMDBConfig()
    @State private var pingText = ""
    private var theme: ThemeColors { state.theme }

    var body: some View {
        SettingsCard(title: "TMDB 与代理", subtitle: "用于发现页元数据、海报与演职员信息。也可直接使用豆瓣源无需 Key。", theme: theme) {
            LabeledInput(label: "API Key (v3)", placeholder: "32 位 API Key", text: $cfg.apiKey)
            LabeledInput(label: "Access Token (v4，可选)", placeholder: "Bearer Token", text: $cfg.accessToken)
            LabeledInput(label: "网络代理（可选）", placeholder: "http://127.0.0.1:7890", text: $cfg.proxy, keyboard: .URL)
            LabeledInput(label: "API 域名", placeholder: "https://api.themoviedb.org/3", text: $cfg.apiBase, keyboard: .URL)
            LabeledInput(label: "图片域名", placeholder: "https://image.tmdb.org/t/p/", text: $cfg.imageBase, keyboard: .URL)
            VStack(alignment: .leading, spacing: 6) {
                Text("界面与元数据语言").font(.caption).foregroundColor(theme.muted)
                HStack(spacing: 8) {
                    ForEach(["zh-CN", "zh-TW", "en-US"], id: \.self) { l in
                        ChipView(label: l, selected: cfg.language == l, theme: theme) { cfg.language = l }
                    }
                }
            }
            HStack(spacing: 10) {
                PrimaryAction(title: "保存 TMDB 设置", theme: theme) {
                    Task {
                        do {
                            _ = try await state.meta.saveTmdb(cfg)
                            try? await state.refreshBoot()
                            state.showToast("TMDB 配置已保存")
                        } catch let e as ApiError { state.showToast(e.message) } catch { state.showToast("保存失败") }
                    }
                }
                SecondaryAction(title: "测试连接", theme: theme) {
                    Task {
                        pingText = "检测中…"
                        do {
                            let r = try await state.meta.tmdbPing()
                            pingText = r.ok ? "连接正常（\(r.latencyMs) ms）\(r.message ?? "")" : "连接失败：\(r.error ?? r.message ?? "")"
                        } catch { pingText = "检测请求失败" }
                    }
                }
            }
            if !pingText.isEmpty { Text(pingText).font(.caption).foregroundColor(theme.ok) }
        }
        .task { try? await state.ensureBoot(); if let t = state.boot?.tmdb { cfg = t } }
    }
}

struct PlayPane: View {
    @ObservedObject var state: AppState
    @State private var encoder = "auto"
    @State private var quality = "1080"
    @State private var strmDir = ""
    @State private var cacheDir = ""
    @State private var publicUrl = ""
    @State private var directFallback = false
    @State private var subKey = ""
    @State private var hw: HWCache?
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "播放行为", subtitle: "非 ISO 文件默认先 302 跳转 115 CDN；302 失败默认不自动回退到服务器中转/转码。", theme: theme) {
                Toggle("302 失败自动回退服务器转封装 / 转码（会占用 NAS 上行带宽）", isOn: $directFallback)
                    .font(.subheadline).tint(theme.accent)
            }
            SettingsCard(title: "转码与硬件加速", subtitle: "已内置 ffmpeg / ffprobe；自动优先独显 NVENC，其次核显 QSV / AMF。", theme: theme) {
                Text("硬件编码器").font(.caption).foregroundColor(theme.muted)
                FlowChips(options: [("auto", "自动选择"), ("nvenc", "NVIDIA NVENC"), ("qsv", "Intel QSV"), ("amf", "AMD AMF"), ("videotoolbox", "Apple VideoToolbox"), ("software", "软件编码 x264")], selected: $encoder, theme: theme)
                Text("转码画质上限").font(.caption).foregroundColor(theme.muted)
                HStack(spacing: 8) {
                    ForEach(PlayerPrefs.qualities, id: \.self) { q in
                        ChipView(label: Fmt.qualityLabel(q), selected: quality == q, theme: theme) { quality = q }
                    }
                }
                LabeledInput(label: "STRM 生成目录", placeholder: "./data/strm", text: $strmDir)
                LabeledInput(label: "缓存目录", placeholder: "./data/cache", text: $cacheDir)
                LabeledInput(label: "服务器外部访问地址（用于 STRM / 外部播放器）", placeholder: "http://192.168.31.178:8080", text: $publicUrl, keyboard: .URL)
                PrimaryAction(title: "保存播放设置", theme: theme) {
                    Task {
                        do {
                            try await state.meta.savePlay(["encoder": encoder, "quality": quality, "strmDir": strmDir, "cacheDir": cacheDir, "publicUrl": publicUrl, "directFallback": directFallback])
                            try? await state.refreshBoot()
                            state.showToast("播放设置已保存")
                        } catch { state.showToast("保存失败") }
                    }
                }
            }

            SettingsCard(title: "OpenSubtitles 在线字幕 Key", subtitle: "配置后播放器内可在线搜索并加载简繁中英文外挂字幕。", theme: theme) {
                LabeledInput(label: "OpenSubtitles API Key", placeholder: "输入新的 API Key 后点击保存", text: $subKey, isSecure: true)
                PrimaryAction(title: "保存字幕 Key", theme: theme, enabled: !subKey.trimmingCharacters(in: .whitespaces).isEmpty) {
                    Task {
                        do { try await state.meta.saveSubtitleKey(subKey); subKey = ""; try? await state.refreshBoot(); state.showToast("字幕 API Key 已保存") }
                        catch { state.showToast("保存失败") }
                    }
                }
            }

            SettingsCard(title: "硬件加速检测结果", theme: theme) {
                let curHw = hw ?? state.boot?.hw ?? state.boot?.play.hwCache
                if let h = curHw {
                    kvLine("FFmpeg 状态", h.ffmpegOk ? "可用" : "异常", theme)
                    if let ver = h.ffmpegVersion { Text(ver).font(.caption2).foregroundColor(theme.muted) }
                    if let rec = h.recommended { kvLine("推荐编码器", Fmt.encoderLabel(rec), theme) }
                    if let gpus = h.gpus, !gpus.isEmpty {
                        ForEach(Array(gpus.enumerated()), id: \.offset) { _, g in
                            kvLine(g.vendor.isEmpty ? "GPU" : g.vendor, g.name, theme)
                        }
                    }
                    if let encs = h.encoders, !encs.isEmpty {
                        Text("编码器支持：" + encs.filter { $0.value }.keys.sorted().map { Fmt.encoderLabel($0) }.joined(separator: "、")).font(.caption).foregroundColor(theme.muted)
                    }
                    if let checked = h.checkedAt { Text("检测时间：\(Fmt.fmtDateTime(checked))").font(.caption2).foregroundColor(theme.muted) }
                } else {
                    Text("尚未进行硬件检测").font(.subheadline).foregroundColor(theme.muted)
                }
                SecondaryAction(title: "重新检测硬件加速", theme: theme) {
                    Task {
                        do { hw = try await state.meta.hwaccelRefresh(); state.showToast("硬件检测已完成") }
                        catch { state.showToast("检测失败") }
                    }
                }
            }
        }
        .task {
            try? await state.ensureBoot()
            if let pl = state.boot?.play {
                encoder = pl.encoder.isEmpty ? "auto" : pl.encoder
                quality = pl.quality.isEmpty ? "1080" : pl.quality
                strmDir = pl.strmDir; cacheDir = pl.cacheDir; publicUrl = pl.publicUrl; directFallback = pl.directFallback
            }
            if hw == nil { hw = try? await state.meta.hwaccel() }
        }
    }
}

struct FlowChips: View {
    let options: [(String, String)]
    @Binding var selected: String
    let theme: ThemeColors

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 108, maximum: 190), alignment: .leading)], alignment: .leading, spacing: 8) {
            ForEach(options, id: \.0) { opt in
                ChipView(label: opt.1, selected: selected == opt.0, theme: theme) { selected = opt.0 }
            }
        }
    }
}

struct DirsPane: View {
    @ObservedObject var state: AppState
    @State private var mount = "MetaStream"
    @State private var categoryMode = "moviepilot"
    @State private var strmDir = ""
    @State private var msg = ""
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "网盘与 STRM 目录分类", subtitle: "参考 MoviePilot 默认规则，将转存、云下载和 STRM 放入 电影/电视剧 → 二级分类 → 片名 (年份) 目录。", theme: theme) {
                LabeledInput(label: "115 挂载目录名", placeholder: "MetaStream", text: $mount)
                Text("分类模式").font(.caption).foregroundColor(theme.muted)
                HStack(spacing: 8) {
                    ChipView(label: "MoviePilot 分类（推荐）", selected: categoryMode == "moviepilot", theme: theme) { categoryMode = "moviepilot" }
                    ChipView(label: "平铺（仅挂载目录）", selected: categoryMode == "flat", theme: theme) { categoryMode = "flat" }
                }
                LabeledInput(label: "STRM 本地目录（可选）", placeholder: "./data/strm", text: $strmDir)
                PrimaryAction(title: "保存目录设置", theme: theme) {
                    Task {
                        do {
                            try await state.meta.saveLibraryConfig(mount: mount, categoryMode: categoryMode, strmDir: strmDir.isEmpty ? nil : strmDir)
                            try? await state.refreshBoot()
                            state.showToast("目录分类设置已保存")
                        } catch { state.showToast("保存失败") }
                    }
                }
            }
            SettingsCard(title: "整理 STRM 目录", subtitle: "扫描现有影视库记录，为缺失或未同步的影片重新生成 STRM 文件。", theme: theme) {
                SecondaryAction(title: "立即整理 STRM", theme: theme) {
                    Task {
                        do { let r = try await state.meta.organizeStrm(); msg = "整理完成：更新 \(r.updated) 项 · 根目录 \(r.root)"; state.showToast("STRM 整理完成") }
                        catch { state.showToast("整理失败") }
                    }
                }
                if !msg.isEmpty { Text(msg).font(.caption).foregroundColor(theme.ok) }
            }
        }
        .task {
            try? await state.ensureBoot()
            if let b = state.boot { mount = b.mount; categoryMode = b.categoryMode; strmDir = b.play.strmDir }
        }
    }
}

// MARK: - AutoPlan

struct AutoPlanPane: View {
    @ObservedObject var state: AppState
    @State private var ap = AutoPlanGet()
    @State private var showRuleSheet = false
    @State private var editingRule: AutoPlanRule?
    @State private var priorityDraft = AutoPriority()
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "自动转存任务", subtitle: "按规则定时扫描发现页，自动检索资源并转存到 115 影视库。", theme: theme) {
                Toggle("启用自动转存", isOn: Binding(get: { ap.config.enabled }, set: { v in ap.config.enabled = v; saveGlobal() }))
                    .tint(theme.accent)
                Toggle("仅转存影视库中没有的影片", isOn: Binding(get: { ap.config.onlyMissing }, set: { v in ap.config.onlyMissing = v; saveGlobal() })).tint(theme.accent)
                Toggle("试运行（只匹配资源不实际转存）", isOn: Binding(get: { ap.config.dryRun }, set: { v in ap.config.dryRun = v; saveGlobal() })).tint(theme.accent)
                Stepper("两次转存间隔：\(ap.config.intervalSec) 秒", value: Binding(get: { ap.config.intervalSec }, set: { ap.config.intervalSec = $0 }), in: 10...3600, step: 10)
                Stepper("发现页扫描间隔：\(ap.config.scanIntervalSec) 秒", value: Binding(get: { ap.config.scanIntervalSec }, set: { ap.config.scanIntervalSec = $0 }), in: 60...86400, step: 60)
                Stepper("每轮最多转存：\(ap.config.maxPerRun) 部", value: Binding(get: { ap.config.maxPerRun }, set: { ap.config.maxPerRun = max(1, $0) }), in: 1...50)
                PrimaryAction(title: "保存运行参数", theme: theme) { saveGlobal() }
            }

            SettingsCard(title: "运行状态与队列", theme: theme) {
                kvLine("任务状态", ap.status.running ? "运行中（\(ap.status.stage ?? "扫描")）" : "空闲", theme, okColor: ap.status.running ? theme.accent : theme.muted)
                if ap.status.running && ap.status.total > 0 {
                    ProgressView(value: Double(ap.status.processed), total: Double(max(1, ap.status.total))).tint(theme.accent)
                    Text("已处理 \(ap.status.processed) / \(ap.status.total) · \(ap.status.current ?? "")").font(.caption).foregroundColor(theme.muted)
                }
                Text("已扫描 \(ap.status.scanned) · 已转存 \(ap.status.transferred) · 跳过 \(ap.status.skipped) · 失败 \(ap.status.failed) · 历史跳过缓存 \(ap.seenCount)")
                    .font(.caption).foregroundColor(theme.muted)
                if let lr = ap.status.lastResult { Text("上次结果：\(lr)").font(.caption).foregroundColor(theme.muted) }
                HStack(spacing: 8) {
                    PrimaryAction(title: "立即执行一轮", theme: theme, enabled: !ap.status.running) {
                        Task { try? await state.meta.runAutoPlan(); try? await Task.sleep(nanoseconds: 800_000_000); await reload() }
                    }
                    SecondaryAction(title: "停止", theme: theme, enabled: ap.status.running) {
                        Task { try? await state.meta.stopAutoPlan(); await reload() }
                    }
                    SecondaryAction(title: "清空跳过缓存", theme: theme) {
                        Task { try? await state.meta.clearAutoPlanSeen(); state.showToast("跳过缓存已清空"); await reload() }
                    }
                }
            }

            SettingsCard(title: "资源优先策略", subtitle: "同一影片命中多个资源时按优先策略择优转存。", theme: theme) {
                priorityPicker("优先分辨率", [("any", "不限分辨率"), ("2160p", "4K / 2160P"), ("1080p", "1080P"), ("720p", "720P")], $priorityDraft.resolution)
                priorityPicker("最低分辨率", [("any", "不限"), ("2160p", "4K / 2160P"), ("1080p", "1080P"), ("720p", "720P")], $priorityDraft.minResolution)
                priorityPicker("优先格式", [("any", "不限格式"), ("mkv", "MKV"), ("mp4", "MP4"), ("iso", "ISO 原盘镜像"), ("ts", "TS")], $priorityDraft.format)
                priorityPicker("优先盘型", [("any", "不限盘型"), ("原盘", "原盘 / ISO"), ("remux", "REMUX"), ("web", "WEB")], $priorityDraft.disc)
                priorityPicker("优先音轨", [("any", "不限音轨"), ("atmos", "杜比全景声 Atmos"), ("truehd", "TrueHD"), ("dts-hd", "DTS-HD MA"), ("dts", "DTS"), ("dd+", "DD+ / EAC3"), ("ac3", "AC3"), ("aac", "AAC")], $priorityDraft.audio)
                priorityPicker("优先链接类型", [("any", "不限链接"), ("115", "115 直链"), ("magnet", "磁力"), ("ed2k", "电驴 ed2k"), ("cloud", "115 云下载")], $priorityDraft.kind)
                Toggle("启用资源优先策略", isOn: $priorityDraft.enabled).tint(theme.accent)
                Toggle("同分时优先 115 直链", isOn: $priorityDraft.prefer115).tint(theme.accent)
                PrimaryAction(title: "保存优先设置", theme: theme) {
                    Task {
                        do { try await state.meta.saveAutoPlan(["priority": priorityObject(priorityDraft)]); state.showToast("优先设置已保存"); await reload() }
                        catch { state.showToast("保存失败") }
                    }
                }
            }

            SettingsCard(title: "转存规则（\(ap.config.rules.count)）", subtitle: "规则可按数据来源、分类、年度、类型、地区、评分与排序筛选发现页内容。", theme: theme) {
                HStack {
                    PrimaryAction(title: "新增规则", theme: theme) { editingRule = nil; showRuleSheet = true }
                    Spacer()
                    SecondaryAction(title: "刷新", theme: theme) { Task { await reload() } }
                }
                ForEach(ap.config.rules) { rule in
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text(rule.name.isEmpty ? "\(rule.source) · \(rule.category)" : rule.name).font(.subheadline.bold()).foregroundColor(theme.text)
                            Spacer()
                            Toggle("", isOn: Binding(get: { rule.enabled }, set: { v in toggleRule(rule, enabled: v) })).labelsHidden().tint(theme.accent)
                        }
                        Text("\(rule.source == "tmdb" ? "TMDB" : "豆瓣") · \(rule.mediaType == "tv" ? "电视剧" : "电影") · 分类 \(rule.category)\(rule.year.isEmpty ? "" : " · " + rule.year)\(rule.rating.isEmpty ? "" : " · ≥" + rule.rating) · \(rule.kind)")
                            .font(.caption).foregroundColor(theme.muted)
                        HStack(spacing: 10) {
                            SecondaryAction(title: "编辑", theme: theme) { editingRule = rule; showRuleSheet = true }
                            SecondaryAction(title: "删除", theme: theme, roleDanger: true) { deleteRule(rule) }
                        }
                    }
                    .padding(10).background(theme.panel2.opacity(0.8)).clipShape(RoundedRectangle(cornerRadius: 10))
                }
            }

            if !ap.status.history.isEmpty {
                SettingsCard(title: "最近转存历史", theme: theme) {
                    ForEach(Array(ap.status.history.prefix(20).enumerated()), id: \.offset) { _, h in
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(h.title) · \(h.action)").font(.system(size: 12.5, weight: .medium)).foregroundColor(theme.text)
                            if !h.reason.isEmpty { Text(h.reason).font(.caption2).foregroundColor(theme.muted) }
                            Text(Fmt.fmtDateTime(h.at)).font(.system(size: 10.5)).foregroundColor(theme.muted)
                        }
                        Divider()
                    }
                }
            }
        }
        .task {
            await reload()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                if Task.isCancelled { break }
                if ap.status.running, let st = try? await state.meta.autoPlanProgress() { ap.status = st }
            }
        }
        .sheet(isPresented: $showRuleSheet) {
            RuleEditSheet(initial: editingRule, metaData: state.metaData, theme: theme) { rule in
                saveRule(rule)
            }
        }
    }

    private func priorityPicker(_ label: String, _ opts: [(String, String)], _ binding: Binding<String>) -> some View {
        HStack {
            Text(label).font(.caption).foregroundColor(theme.muted)
            Spacer()
            Picker(label, selection: binding) {
                ForEach(opts, id: \.0) { o in Text(o.1).tag(o.0) }
            }.pickerStyle(.menu).tint(theme.accent)
        }
    }

    private func priorityObject(_ p: AutoPriority) -> [String: Any] {
        ["enabled": p.enabled, "resolution": p.resolution, "minResolution": p.minResolution, "format": p.format, "disc": p.disc, "audio": p.audio, "kind": p.kind, "prefer115": p.prefer115]
    }

    private func ruleDicts(_ rules: [AutoPlanRule]) -> [[String: Any]] {
        guard let data = try? JSONEncoder().encode(rules),
              let arr = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] else { return [] }
        return arr
    }

    private func reload() async {
        if let r = try? await state.meta.autoPlan() {
            ap = r
            priorityDraft = r.config.priority
        }
        _ = try? await state.ensureMeta()
    }

    private func saveGlobal() {
        let c = ap.config
        let body: [String: Any] = [
            "enabled": c.enabled, "intervalSec": c.intervalSec, "scanIntervalSec": c.scanIntervalSec,
            "maxPerRun": max(1, c.maxPerRun), "onlyMissing": c.onlyMissing, "dryRun": c.dryRun
        ]
        Task {
            do { try await state.meta.saveAutoPlan(body); state.showToast("自动转存参数已保存"); await reload() }
            catch { state.showToast("保存失败") }
        }
    }

    private func saveRule(_ rule: AutoPlanRule) {
        if let editingRule, let idx = ap.config.rules.firstIndex(where: { $0.id == editingRule.id }) {
            var next = ap.config.rules
            var updated = rule
            updated.id = editingRule.id
            next[idx] = updated
            Task {
                do { try await state.meta.saveAutoPlan(["rules": ruleDicts(next)]); state.showToast("规则已更新"); await reload() }
                catch { state.showToast("保存规则失败") }
            }
        } else {
            var r = rule
            if r.id.isEmpty { r.id = UUID().uuidString }
            Task {
                do { try await state.meta.addAutoPlanRule(r); state.showToast("规则已添加"); await reload() }
                catch { state.showToast("添加规则失败") }
            }
        }
    }

    private func toggleRule(_ rule: AutoPlanRule, enabled: Bool) {
        var next = ap.config.rules
        if let idx = next.firstIndex(where: { $0.id == rule.id }) {
            next[idx].enabled = enabled
            ap.config.rules = next
            Task { try? await state.meta.saveAutoPlan(["rules": ruleDicts(next)]) }
        }
    }

    private func deleteRule(_ rule: AutoPlanRule) {
        let next = ap.config.rules.filter { $0.id != rule.id }
        Task {
            do { try await state.meta.saveAutoPlan(["rules": ruleDicts(next)]); state.showToast("规则已删除"); await reload() }
            catch { state.showToast("删除失败") }
        }
    }
}

struct RuleEditSheet: View {
    let initial: AutoPlanRule?
    let metaData: MetaData?
    let theme: ThemeColors
    let onSave: (AutoPlanRule) -> Void
    @Environment(\.dismiss) private var dismiss

    @State private var r = AutoPlanRule()
    private var cats: [(String, String)] {
        if r.source == "douban" {
            let list = (metaData?.douban?[r.mediaType] ?? []).map { ($0.key, $0.label) }
            return [("all", "全部（综合）")] + list
        }
        let list = (metaData?.tmdb?[r.mediaType] ?? []).map { ($0.key, $0.label) }
        return [("all", "全部")] + list
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("基础信息") {
                    TextField("规则名称（可选）", text: $r.name)
                    Picker("来源", selection: $r.source) { Text("TMDB").tag("tmdb"); Text("豆瓣").tag("douban") }
                    Picker("类型", selection: $r.mediaType) { Text("电影").tag("movie"); Text("电视剧").tag("tv") }
                    Picker("分类", selection: $r.category) { ForEach(cats, id: \.0) { Text($0.1).tag($0.0) } }
                    TextField("年度（如 2025，可留空）", text: $r.year)
                    TextField("类型 Genre（如 action，可留空）", text: $r.genre)
                    TextField("地区（如 chinese，可留空）", text: $r.region)
                    TextField("最低评分（如 7 或 8，可留空）", text: $r.rating)
                    TextField("排序（如 popularity.desc）", text: $r.sort)
                    Stepper("每次最多转存：\(r.maxItems == 0 ? "不限" : "\(r.maxItems)")", value: $r.maxItems, in: 0...50)
                    Picker("链接偏好", selection: $r.kind) {
                        Text("不限").tag("any"); Text("115 直链").tag("115"); Text("磁力").tag("magnet"); Text("电驴").tag("ed2k"); Text("云下载").tag("cloud")
                    }
                    Toggle("启用该规则", isOn: $r.enabled)
                }
            }
            .navigationTitle(initial == nil ? "新增规则" : "编辑规则")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("保存") { var out = r; if out.category.isEmpty { out.category = "all" }; onSave(out); dismiss() }
                }
            }
        }
        .onAppear {
            if let initial { r = initial }
            else { r.category = "all"; r.sort = "popularity.desc" }
        }
    }
}

// MARK: - Accounts

struct AccountsPane: View {
    @ObservedObject var state: AppState
    @State private var users: [UserView] = []
    @State private var selfId = ""
    @State private var username = ""
    @State private var password = ""
    @State private var role = "member"
    @State private var canAdd = false
    @State private var allow302 = true
    @State private var allowRelay = false
    @State private var permanent = true
    @State private var expireDate = Date()
    @State private var resetUser: UserView?
    @State private var deleteUser: UserView?
    @State private var expanded: Set<String> = []
    private var theme: ThemeColors { state.theme }

    private static let df: DateFormatter = {
        let f = DateFormatter(); f.dateFormat = "yyyy-MM-dd"; f.locale = Locale(identifier: "en_US_POSIX"); return f
    }()

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "新建账号", subtitle: "角色可选管理员 / 成员 / 访客；权限可细化控制添加资源、302 直连与 NAS 转发。", theme: theme) {
                LabeledInput(label: "用户名", placeholder: "新用户名", text: $username)
                LabeledInput(label: "登录密码", placeholder: "4–64 位密码", text: $password, isSecure: true)
                HStack(spacing: 8) {
                    ForEach([("member", "成员"), ("guest", "访客"), ("admin", "管理员")], id: \.0) { k, label in
                        ChipView(label: label, selected: role == k, theme: theme) { role = k }
                    }
                }
                if role != "admin" {
                    Toggle("允许添加资源（查找 / 转存）", isOn: $canAdd).tint(theme.accent)
                    Toggle("允许 115 302 直连", isOn: $allow302).tint(theme.accent)
                    Toggle("允许 NAS 纯转发（转发 / 转封装 / 转码）", isOn: $allowRelay).tint(theme.accent)
                }
                Toggle("永不过期", isOn: $permanent).tint(theme.accent)
                if !permanent {
                    DatePicker("到期日期", selection: $expireDate, displayedComponents: .date).tint(theme.accent)
                }
                PrimaryAction(title: "创建账号", theme: theme, enabled: !username.trimmingCharacters(in: .whitespaces).isEmpty && password.count >= 4) {
                    Task {
                        let isAdm = role == "admin"
                        var body: [String: Any] = [
                            "username": username.trimmingCharacters(in: .whitespaces), "password": password, "role": role,
                            "canAdd": isAdm || canAdd, "allow302": isAdm || allow302, "allowRelay": isAdm || allowRelay,
                            "expireAt": permanent ? "" : Self.df.string(from: expireDate)
                        ]
                        do {
                            _ = try await state.meta.createAccount(body)
                            username = ""; password = ""
                            state.showToast("账号已创建")
                            await load()
                        } catch let e as ApiError { state.showToast("创建失败：" + e.message) } catch { state.showToast("创建失败") }
                    }
                }
            }

            SettingsCard(title: "已有账号（\(users.count)）", theme: theme) {
                ForEach(users) { u in
                    VStack(alignment: .leading, spacing: 8) {
                        Button {
                            if expanded.contains(u.id) { expanded.remove(u.id) } else { expanded.insert(u.id) }
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    HStack(spacing: 6) {
                                        Text(u.username).font(.subheadline.bold()).foregroundColor(theme.text)
                                        BadgeView(text: Fmt.roleLabel(u.role), fg: theme.accent, bg: theme.accent.opacity(0.15))
                                        if u.disabled { BadgeView(text: "已停用", fg: theme.danger, bg: theme.danger.opacity(0.15)) }
                                        if u.isSelf { BadgeView(text: "我", fg: .white, bg: theme.accent.opacity(0.7)) }
                                    }
                                    Text("到期：\(Fmt.expireText(u)) · \(u.playMode == "relay" ? "NAS 转发" : "302 直连")").font(.caption2).foregroundColor(theme.muted)
                                }
                                Spacer()
                                Image(systemName: expanded.contains(u.id) ? "chevron.up" : "chevron.down").foregroundColor(theme.muted)
                            }
                        }
                        .buttonStyle(.plain)

                        if expanded.contains(u.id) {
                            Divider()
                            Picker("角色", selection: Binding(get: { u.role }, set: { r in patch(u, ["role": r]) })) {
                                Text("管理员").tag("admin"); Text("成员").tag("member"); Text("访客").tag("guest")
                            }.pickerStyle(.segmented)
                            if u.role != "admin" {
                                Toggle("允许添加资源", isOn: Binding(get: { u.canAdd }, set: { patch(u, ["canAdd": $0]) })).tint(theme.accent)
                                Toggle("允许 302 直连", isOn: Binding(get: { u.canDirect }, set: { patch(u, ["allow302": $0]) })).tint(theme.accent)
                                Toggle("允许 NAS 纯转发", isOn: Binding(get: { u.canRelay }, set: { patch(u, ["allowRelay": $0]) })).tint(theme.accent)
                                Picker("默认播放方式", selection: Binding(get: { u.playMode }, set: { patch(u, ["playMode": $0]) })) {
                                    Text("302 直连").tag("302"); Text("NAS 转发").tag("relay")
                                }
                            }
                            HStack {
                                SecondaryAction(title: "重置密码", theme: theme) { resetUser = u }
                                if !u.isSelf {
                                    SecondaryAction(title: u.disabled ? "启用账号" : "停用账号", theme: theme) { patch(u, ["disabled": !u.disabled]) }
                                    SecondaryAction(title: "删除", theme: theme, roleDanger: true) { deleteUser = u }
                                }
                            }
                        }
                    }
                    .padding(10).background(theme.panel2.opacity(0.8)).clipShape(RoundedRectangle(cornerRadius: 10))
                }
            }
        }
        .task { await load() }
        .sheet(item: $resetUser) { u in
            ResetPasswordSheet(username: u.username) { pw in
                resetPassword(u, pw)
            }
        }
        .alert(item: $deleteUser) { u in
            Alert(title: Text("删除账号"), message: Text("确定删除账号「\(u.username)」？该账号会立即失效，历史数据不受影响。"),
                  primaryButton: .destructive(Text("删除")) {
                      Task { try? await state.meta.deleteAccount(id: u.id); await load() }
                  }, secondaryButton: .cancel())
        }
    }

    private func load() async {
        if let r = try? await state.meta.accounts() { users = r.users; selfId = r.selfId }
    }

    private func patch(_ u: UserView, _ patch: [String: Any]) {
        Task {
            do { _ = try await state.meta.patchAccount(id: u.id, patch: patch); await load() }
            catch { state.showToast("修改失败") }
        }
    }

    private func resetPassword(_ u: UserView, _ pw: String) {
        Task {
            do { _ = try await state.meta.patchAccount(id: u.id, patch: ["password": pw]); state.showToast("密码已重置，该账号其它登录已失效"); await load() }
            catch let e as ApiError { state.showToast(e.message) } catch { state.showToast("重置失败") }
        }
    }
}

struct ResetPasswordSheet: View {
    let username: String
    let onSubmit: (String) -> Void
    @State private var pw = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("为「\(username)」设置新密码") {
                    SecureField("新密码（4–64 位）", text: $pw)
                }
            }
            .navigationTitle("重置密码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .navigationBarTrailing) { Button("确认") { onSubmit(pw); dismiss() }.disabled(pw.count < 4) }
            }
        }
        .presentationDetents([.height(260)])
    }
}

// MARK: - Logs

struct LogsPane: View {
    @ObservedObject var state: AppState
    @State private var data = LogsResponse()
    @State private var level = ""
    @State private var category = ""
    @State private var q = ""
    @State private var limit = 50
    @State private var offset = 0
    @State private var expandedLog: Int64?
    @State private var cfgLevel = "info"
    @State private var cfgConsole = true
    @State private var cfgFile = true
    @State private var retainDays = "30"
    @State private var maxFileMB = "20"
    @State private var maxRecords = "20000"
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "日志中心", subtitle: "结构化日志、请求追踪、敏感字段脱敏与轮转文件。", theme: theme) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        BadgeView(text: "总数 \(data.stats.total)", fg: theme.accent, bg: theme.accent.opacity(0.15))
                        BadgeView(text: "24h 错误 \(data.stats.error24h)", fg: theme.danger, bg: theme.panel2)
                        BadgeView(text: "24h 请求 \(data.stats.requests24h)", fg: theme.text, bg: theme.panel2)
                        BadgeView(text: "均耗 \(data.stats.avgMs24h)ms", fg: theme.text, bg: theme.panel2)
                        BadgeView(text: "文件 \(Fmt.fmtSize(data.files.totalBytes))", fg: theme.muted, bg: theme.panel2)
                    }
                }
            }

            SettingsCard(title: "筛选与记录", theme: theme) {
                HStack(spacing: 8) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach([("", "全部"), ("DEBUG", "DEBUG"), ("INFO", "INFO"), ("WARN", "WARN"), ("ERROR", "ERROR"), ("FATAL", "FATAL")], id: \.0) { k, label in
                                ChipView(label: label, selected: level == k, theme: theme) { level = k; offset = 0; Task { await load() } }
                            }
                        }
                    }
                }
                HStack {
                    TextField("搜索消息 / 路径 / IP…", text: $q).textFieldStyle(.roundedBorder)
                    Button("查询") { offset = 0; Task { await load() } }.buttonStyle(.borderedProminent).tint(theme.accent)
                }
                Picker("模块", selection: Binding(get: { category }, set: { category = $0; offset = 0; Task { await load() } })) {
                    Text("全部模块").tag("")
                    ForEach(categories, id: \.self) { Text("\($0)\(countForCat($0) > 0 ? " (\(countForCat($0)))" : "")").tag($0) }
                }
                ForEach(data.items) { row in
                    VStack(alignment: .leading, spacing: 5) {
                        HStack(spacing: 6) {
                            BadgeView(text: (row.level ?? "INFO").uppercased(), fg: levelColor(row.level), bg: levelColor(row.level).opacity(0.15))
                            Text(row.category ?? "").font(.caption).foregroundColor(theme.muted)
                            Spacer()
                            Text(Fmt.fmtDateTime(row.time)).font(.system(size: 10.5)).foregroundColor(theme.muted)
                        }
                        Text(row.message ?? "").font(.system(size: 12.5, weight: .medium)).foregroundColor(theme.text)
                        if row.path != nil || row.status != 0 {
                            Text("\(row.method ?? "") \(row.path ?? "") · \(row.status) · \(row.durationMs)ms").font(.caption2).foregroundColor(theme.muted).lineLimit(1)
                        }
                        if expandedLog == row.id {
                            if let err = row.error, !err.isEmpty { Text("错误：\(err)").font(.caption).foregroundColor(theme.danger) }
                            if let ip = row.ip, !ip.isEmpty { Text("IP：\(ip) · 请求ID：\(row.requestId ?? "-")").font(.caption2).foregroundColor(theme.muted) }
                            if let tr = row.trace, !tr.isEmpty { Text(tr).font(.caption2).foregroundColor(theme.muted).textSelection(.enabled) }
                        }
                    }
                    .padding(10).background(theme.panel2.opacity(0.7)).clipShape(RoundedRectangle(cornerRadius: 10))
                    .onTapGesture { expandedLog = expandedLog == row.id ? nil : row.id }
                }
                HStack {
                    SecondaryAction(title: "上一页", theme: theme, enabled: offset > 0) { offset = max(0, offset - limit); Task { await load() } }
                    Spacer()
                    Text("\(data.total == 0 ? 0 : offset + 1)–\(min(data.total, offset + limit)) / \(data.total)").font(.caption).foregroundColor(theme.muted)
                    Spacer()
                    SecondaryAction(title: "下一页", theme: theme, enabled: offset + limit < data.total) { offset += limit; Task { await load() } }
                }
                HStack(spacing: 10) {
                    SecondaryAction(title: "导出日志 JSONL", theme: theme) { exportLogs() }
                    SecondaryAction(title: "轮转文件", theme: theme) { Task { try? await state.meta.rotateLogs(); state.showToast("已触发日志轮转"); await load() } }
                    SecondaryAction(title: "清空索引", theme: theme, roleDanger: true) { Task { try? await state.meta.deleteLogs(); offset = 0; state.showToast("日志索引已清空"); await load() } }
                }
            }

            SettingsCard(title: "日志配置", theme: theme) {
                Picker("日志级别", selection: $cfgLevel) {
                    ForEach(["debug", "info", "warn", "error"], id: \.self) { Text($0.uppercased()).tag($0) }
                }
                Toggle("输出到控制台", isOn: $cfgConsole).tint(theme.accent)
                Toggle("写入轮转文件", isOn: $cfgFile).tint(theme.accent)
                LabeledInput(label: "文件保留天数", placeholder: "30", text: $retainDays, keyboard: .numberPad)
                LabeledInput(label: "单文件轮转上限（MB）", placeholder: "20", text: $maxFileMB, keyboard: .numberPad)
                LabeledInput(label: "SQLite 最多保留条数", placeholder: "20000", text: $maxRecords, keyboard: .numberPad)
                PrimaryAction(title: "保存日志配置", theme: theme) {
                    var c = LogConfig()
                    c.level = cfgLevel; c.console = cfgConsole; c.file = cfgFile
                    c.retainDays = min(365, max(1, Int(retainDays) ?? 30))
                    c.maxFileMB = min(500, max(1, Int(maxFileMB) ?? 20))
                    c.maxRecords = min(500000, max(100, Int(maxRecords) ?? 20000))
                    Task { do { try await state.meta.saveLogsConfig(c); state.showToast("日志配置已保存"); await load() } catch { state.showToast("保存失败") } }
                }
            }

            if !data.files.files.isEmpty {
                SettingsCard(title: "日志文件（\(data.files.fileCount)）", subtitle: "存储目录：\(data.files.dir)", theme: theme) {
                    ForEach(data.files.files, id: \.name) { f in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(f.name).font(.system(size: 12.5, weight: .medium)).foregroundColor(theme.text)
                                Text("\(Fmt.fmtSize(f.size)) · \(Fmt.fmtDateTime(f.modifiedAt))").font(.caption2).foregroundColor(theme.muted)
                            }
                            Spacer()
                            SecondaryAction(title: "导出", theme: theme) { exportLogs(file: f.name) }
                        }
                    }
                }
            }
        }
        .task { await load(); try? await Task.sleep(nanoseconds: 5_000_000_000) }
    }

    private var categories: [String] {
        var base = ["http", "audit", "jying", "transfer", "offline", "autoplan", "library", "play", "logs", "system", "legacy", "panic"]
        for k in (data.stats.byCategory ?? [:]).keys where !base.contains(k) { base.append(k) }
        return base
    }

    private func countForCat(_ c: String) -> Int { data.stats.byCategory?[c] ?? 0 }

    private func levelColor(_ lv: String?) -> Color {
        switch (lv ?? "").lowercased() {
        case "error", "fatal": return theme.danger
        case "warn": return theme.warn
        case "debug": return theme.muted
        default: return theme.accent
        }
    }

    private func load() async {
        var query: [String: String] = ["limit": String(limit), "offset": String(offset)]
        if !level.isEmpty { query["level"] = level }
        if !category.isEmpty { query["category"] = category }
        if !q.trimmingCharacters(in: .whitespaces).isEmpty { query["q"] = q.trimmingCharacters(in: .whitespaces) }
        if let r = try? await state.meta.logs(query) {
            data = r
            cfgLevel = r.config.level.isEmpty ? "info" : r.config.level
            cfgConsole = r.config.console; cfgFile = r.config.file
            retainDays = String(r.config.retainDays); maxFileMB = String(r.config.maxFileMB); maxRecords = String(r.config.maxRecords)
        }
    }

    private func exportLogs(file: String? = nil) {
        Task {
            do {
                let urlStr = state.meta.logsExportUrl(file: file)
                let bytes = try await state.api.getData(pathOrUrl: urlStr)
                let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(file ?? "metastream-logs-\(Int(Date().timeIntervalSince1970)).jsonl")
                try bytes.write(to: tmp)
                ShareHelper.present([tmp])
            } catch { state.showToast("日志导出失败") }
        }
    }
}

// MARK: - About / Server

struct AboutPane: View {
    @ObservedObject var state: AppState
    @State private var info: AboutInfo?
    @State private var transfers: [TransferRecord] = []
    @State private var upd: UpdateInfo?
    @State private var updBusy = false
    private var theme: ThemeColors { state.theme }

    var body: some View {
        VStack(spacing: 14) {
            SettingsCard(title: "关于 MetaStream", theme: theme) {
                HStack(spacing: 14) { LogoMark(size: 54); VStack(alignment: .leading, spacing: 3) { Text("MetaStream").font(.headline); Text("服务端版本 \(info?.version ?? state.boot?.version ?? "-") · iOS 原生客户端").font(.caption).foregroundColor(theme.muted) } }
                kvLine("运行平台", info?.platform ?? "—", theme)
                kvLine("Go 版本", info?.goVersion ?? "—", theme)
                kvLine("挂载目录", info?.mount ?? state.boot?.mount ?? "MetaStream", theme)
                kvLine("分类模式", (info?.categoryMode ?? state.boot?.categoryMode) == "flat" ? "平铺" : "MoviePilot", theme)
                kvLine("STRM 目录", info?.strmDir ?? "—", theme)
                if let db = info?.database {
                    kvLine("数据库引擎", "\(db.engine) (\(db.journalMode))", theme)
                    kvLine("数据库大小", Fmt.fmtSize(db.sizeBytes), theme)
                    kvLine("影视库条目 / 转存记录", "\(db.libraryCount) / \(db.transferCount)", theme)
                }
                SecondaryAction(title: "打开 GitHub 项目仓库", theme: theme) {
                    ShareHelper.openURL(info?.repo ?? "https://github.com/cvpia/MetaStream")
                }
            }
            SettingsCard(title: "版本更新", subtitle: "服务端每 6 小时自动检测 GitHub Releases，也可手动立即检查。", theme: theme) {
                if let u = upd {
                    HStack {
                        Text(u.hasUpdate == true ? "发现新版本 \(u.latest ?? "")" : "版本已是最新").font(.system(size: 14, weight: .semibold)).foregroundColor(u.hasUpdate == true ? theme.accent : theme.text)
                        Spacer()
                        Text("当前 \(u.current ?? info?.version ?? "-")").font(.caption).foregroundColor(theme.muted)
                    }
                    if let err = u.error, !err.isEmpty {
                        Text("检查失败：\(err)").font(.caption).foregroundColor(.red)
                    }
                    if let p = u.publishedAt, !p.isEmpty { kvLine("发布时间", String(p.prefix(10)), theme) }
                    if let n = u.notes, !n.isEmpty {
                        Text(n).font(.caption).foregroundColor(theme.muted).lineLimit(12).fixedSize(horizontal: false, vertical: true)
                    }
                    SecondaryAction(title: "打开发布页", theme: theme) {
                        let url = (u.htmlUrl?.isEmpty == false) ? u.htmlUrl! : "https://github.com/cvpia/MetaStream/releases"
                        ShareHelper.openURL(url)
                    }
                } else {
                    Text("正在检查新版本…").font(.caption).foregroundColor(theme.muted)
                }
                SecondaryAction(title: updBusy ? "检查中…" : "立即检查", theme: theme, enabled: !updBusy) {
                    updBusy = true
                    Task {
                        upd = try? await state.meta.checkUpdate()
                        updBusy = false
                    }
                }
            }
            SettingsCard(title: "最近转存记录", theme: theme) {
                if transfers.isEmpty { Text("暂无转存记录").font(.subheadline).foregroundColor(theme.muted) }
                ForEach(transfers.prefix(20)) { t in
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Text(t.title?.isEmpty == false ? t.title! : (t.category ?? "转存任务")).font(.system(size: 13, weight: .medium)).foregroundColor(theme.text)
                            Spacer()
                            Text(t.status ?? "").font(.caption).foregroundColor(theme.accent)
                        }
                        Text("\(t.kind ?? "") · \(t.panPath ?? "") · \(Fmt.fmtDateTime(t.createdAt))").font(.caption2).foregroundColor(theme.muted).lineLimit(2)
                    }
                    Divider()
                }
            }
        }
        .task {
            info = try? await state.meta.about()
            transfers = (try? await state.meta.transfers(limit: 30)) ?? info?.recentTransfers ?? []
            upd = try? await state.meta.updateInfo()
        }
    }
}

struct ServerPane: View {
    @ObservedObject var state: AppState
    @State private var addr = APIClient.shared.server
    @State private var busy = false
    private var theme: ThemeColors { state.theme }

    var body: some View {
        SettingsCard(title: "服务器地址", subtitle: "当前连接：\(state.api.server)。切换服务器不会清空原服务器上的数据（访问密码、115 账号、影视库都在服务端）；新服务器需要单独输入密码。", theme: theme) {
            LabeledInput(label: "服务器地址", placeholder: "http://192.168.31.178:8080", text: $addr, keyboard: .URL)
            PrimaryAction(title: busy ? "连接中…" : "保存并重新检测", theme: theme, enabled: !busy) {
                busy = true
                Task {
                    _ = await state.changeServer(addr)
                    busy = false
                }
            }
        }
    }
}
