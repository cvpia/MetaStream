import SwiftUI

struct LogoMark: View {
    var size: CGFloat = 64

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.22)
                .fill(Color(hex: "#0B0F14"))
            GeometryReader { geo in
                let s = geo.size.width / 108.0
                ZStack {
                    Path { p in
                        p.move(to: CGPoint(x: 18*s, y: 30*s))
                        p.addLine(to: CGPoint(x: 18*s, y: 78*s))
                        p.addLine(to: CGPoint(x: 28*s, y: 78*s))
                        p.addLine(to: CGPoint(x: 28*s, y: 47*s))
                        p.addLine(to: CGPoint(x: 40*s, y: 64*s))
                        p.addLine(to: CGPoint(x: 52*s, y: 47*s))
                        p.addLine(to: CGPoint(x: 52*s, y: 78*s))
                        p.addLine(to: CGPoint(x: 62*s, y: 78*s))
                        p.addLine(to: CGPoint(x: 62*s, y: 30*s))
                        p.addLine(to: CGPoint(x: 50*s, y: 30*s))
                        p.addLine(to: CGPoint(x: 40*s, y: 45*s))
                        p.addLine(to: CGPoint(x: 30*s, y: 30*s))
                        p.closeSubpath()
                    }
                    .fill(Color(hex: "#00C8A0"))
                    Path { p in
                        p.move(to: CGPoint(x: 70*s, y: 34*s))
                        p.addLine(to: CGPoint(x: 92*s, y: 54*s))
                        p.addLine(to: CGPoint(x: 70*s, y: 74*s))
                        p.closeSubpath()
                    }
                    .fill(Color(hex: "#E6EDF3"))
                }
            }
        }
        .frame(width: size, height: size)
    }
}

struct ServerSetupView: View {
    @ObservedObject var state: AppState
    @State private var addr: String = ""
    @State private var formatErr: String = ""
    @State private var busy = false

    var body: some View {
        ZStack {
            AppBackground(theme: state.theme)
            ScrollView {
                VStack(spacing: 20) {
                    VStack(spacing: 12) {
                        LogoMark(size: 78)
                        Text("连接 MetaStream 服务器")
                            .font(.title2.bold())
                            .foregroundColor(state.theme.text)
                        Text("请输入你的电脑或 NAS 上 MetaStream 服务的地址\n（默认端口 8080）")
                            .font(.subheadline)
                            .foregroundColor(state.theme.muted)
                            .multilineTextAlignment(.center)
                    }
                    .padding(.top, 36)

                    VStack(alignment: .leading, spacing: 10) {
                        Text("服务器地址")
                            .font(.caption.bold())
                            .foregroundColor(state.theme.muted)
                        TextField("http://192.168.1.100:8080", text: $addr)
                            .keyboardType(.URL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .padding(13)
                            .background(state.theme.panel2)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .foregroundColor(state.theme.text)
                        if !formatErr.isEmpty {
                            Text(formatErr)
                                .font(.footnote)
                                .foregroundColor(state.theme.danger)
                        }
                    }
                    .glassCard(state.theme, radius: 14, pad: 16)

                    Button {
                        guard !busy else { return }
                        busy = true
                        formatErr = ""
                        Task {
                            let err = await state.connectServer(addr)
                            if let err { formatErr = err }
                            busy = false
                        }
                    } label: {
                        HStack {
                            if busy { ProgressView().tint(.black) }
                            Text(busy ? "正在连接…" : "连接服务器")
                                .font(.headline)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(state.theme.accent)
                        .foregroundColor(.black)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    }
                    .disabled(busy || addr.trimmingCharacters(in: .whitespaces).isEmpty)

                    VStack(alignment: .leading, spacing: 8) {
                        Text("连接提示")
                            .font(.caption.bold())
                            .foregroundColor(state.theme.muted)
                        Text("• 地址示例：http://192.168.1.10:8080（不带 http:// 会自动补上）")
                        Text("• 手机/平板通常需要与服务器连接同一个 Wi-Fi")
                        Text("• 若系统弹出「允许访问本地网络」，请点击允许")
                    }
                    .font(.caption)
                    .foregroundColor(state.theme.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .glassCard(state.theme, radius: 12, pad: 14)
                    .padding(.bottom, 24)
                }
                .padding(.horizontal, 24)
                .frame(maxWidth: 480)
                .frame(maxWidth: .infinity)
            }
        }
        .onAppear {
            if addr.isEmpty, state.api.hasConfiguredServer { addr = state.api.server }
        }
    }
}

struct ServerErrorView: View {
    @ObservedObject var state: AppState
    let message: String
    @State private var addr: String = APIClient.shared.server
    @State private var formatErr: String = ""
    @State private var busy = false

    var body: some View {
        ZStack {
            AppBackground(theme: state.theme)
            ScrollView {
                VStack(spacing: 18) {
                    LogoMark(size: 70)
                        .padding(.top, 20)
                    Text("无法连接 MetaStream 服务器")
                        .font(.title3.bold())
                        .foregroundColor(state.theme.text)
                    Text(message)
                        .font(.subheadline)
                        .foregroundColor(state.theme.muted)
                        .multilineTextAlignment(.center)

                    VStack(alignment: .leading, spacing: 8) {
                        Text("服务器地址")
                            .font(.caption)
                            .foregroundColor(state.theme.muted)
                        TextField("http://192.168.1.100:8080", text: $addr)
                            .keyboardType(.URL)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .padding(11)
                            .background(state.theme.panel2)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .foregroundColor(state.theme.text)
                        if !formatErr.isEmpty {
                            Text(formatErr)
                                .font(.footnote)
                                .foregroundColor(state.theme.danger)
                        }
                    }
                    .glassCard(state.theme, radius: 14, pad: 14)

                    Button {
                        guard !busy else { return }
                        busy = true
                        formatErr = ""
                        Task {
                            let err = await state.connectServer(addr)
                            if let err { formatErr = err }
                            busy = false
                        }
                    } label: {
                        HStack {
                            if busy { ProgressView().tint(.black) }
                            Text(busy ? "正在连接…" : "连接此服务器")
                                .font(.headline)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 13)
                        .background(state.theme.accent)
                        .foregroundColor(.black)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    }
                    .disabled(busy)

                    Button("重试当前地址") {
                        Task { await state.reloadSession() }
                    }
                    .foregroundColor(state.theme.accent)
                    .padding(.bottom, 24)
                }
                .padding(.horizontal, 24)
                .frame(maxWidth: 480)
                .frame(maxWidth: .infinity)
            }
        }
        .onAppear { addr = state.api.server }
    }
}

struct LoginView: View {
    @ObservedObject var state: AppState
    let isSetup: Bool

    @State private var username: String = "admin"
    @State private var password: String = ""
    @State private var server: String = APIClient.shared.server
    @State private var showServerEditor = false
    @State private var busy = false
    @State private var errorMsg = ""

    var body: some View {
        ZStack {
            AppBackground(theme: state.theme)
            ScrollView {
                VStack(spacing: 20) {
                    VStack(spacing: 12) {
                        LogoMark(size: 78)
                        Text("MetaStream")
                            .font(.system(size: 30, weight: .bold))
                            .foregroundColor(state.theme.text)
                        Text(isSetup ? "初始化管理员账号 · 115 网盘影视中心" : "115 网盘影视中心 · 登录你的账号")
                            .font(.subheadline)
                            .foregroundColor(state.theme.muted)
                    }
                    .padding(.top, 40)

                    VStack(spacing: 14) {
                        if isSetup {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("管理员用户名")
                                    .font(.caption)
                                    .foregroundColor(state.theme.muted)
                                TextField("默认 admin", text: $username)
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled()
                                    .padding(12)
                                    .background(state.theme.panel2)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                                    .foregroundColor(state.theme.text)
                            }
                        } else {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("用户名")
                                    .font(.caption)
                                    .foregroundColor(state.theme.muted)
                                TextField("请输入用户名", text: $username)
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled()
                                    .padding(12)
                                    .background(state.theme.panel2)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                                    .foregroundColor(state.theme.text)
                            }
                        }

                        VStack(alignment: .leading, spacing: 6) {
                            Text(isSetup ? "设置访问密码（4–64 位）" : "密码")
                                .font(.caption)
                                .foregroundColor(state.theme.muted)
                            SecureField("请输入密码", text: $password)
                                .padding(12)
                                .background(state.theme.panel2)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                                .foregroundColor(state.theme.text)
                        }

                        if !errorMsg.isEmpty {
                            Text(errorMsg)
                                .font(.footnote)
                                .foregroundColor(state.theme.danger)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }

                        Button {
                            submit()
                        } label: {
                            HStack {
                                if busy { ProgressView().tint(.black) }
                                Text(busy ? "请稍候…" : (isSetup ? "创建管理员并进入" : "登 录"))
                                    .font(.headline)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 13)
                            .background(state.theme.accent)
                            .foregroundColor(.black)
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                        .disabled(busy || password.isEmpty || username.isEmpty)
                    }
                    .glassCard(state.theme, radius: 18, pad: 18)

                    VStack(spacing: 10) {
                        Button {
                            showServerEditor.toggle()
                        } label: {
                            HStack(spacing: 6) {
                                Image(systemName: "server.rack")
                                Text(state.api.server)
                                    .lineLimit(1)
                                Image(systemName: showServerEditor ? "chevron.up" : "chevron.down")
                            }
                            .font(.footnote)
                            .foregroundColor(state.theme.muted)
                        }
                        if showServerEditor {
                            VStack(spacing: 10) {
                                TextField("http://192.168.1.10:8080", text: $server)
                                    .keyboardType(.URL)
                                    .textInputAutocapitalization(.never)
                                    .autocorrectionDisabled()
                                    .padding(11)
                                    .background(state.theme.panel2)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                                    .foregroundColor(state.theme.text)
                                Button {
                                    Task {
                                        _ = await state.changeServer(server)
                                        server = state.api.server
                                        showServerEditor = false
                                    }
                                } label: {
                                    Text("保存并切换服务器")
                                        .font(.subheadline.bold())
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 10)
                                        .background(state.theme.accent.opacity(0.2))
                                        .foregroundColor(state.theme.accent)
                                        .clipShape(RoundedRectangle(cornerRadius: 10))
                                }
                            }
                            .glassCard(state.theme, radius: 12, pad: 12)
                        }
                    }

                    Text("支持手机与平板横竖屏自适应 · 支持 115 扫码与 302 直连")
                        .font(.caption2)
                        .foregroundColor(state.theme.muted)
                        .padding(.bottom, 24)
                }
                .padding(.horizontal, 24)
                .frame(maxWidth: 460)
                .frame(maxWidth: .infinity)
            }
        }
        .onAppear {
            if username.isEmpty { username = "admin" }
            server = state.api.server
        }
    }

    private func submit() {
        errorMsg = ""
        busy = true
        Task {
            do {
                if isSetup { try await state.setupAccount(username: username, password: password) }
                else { try await state.login(username: username, password: password) }
            } catch let e as ApiError {
                errorMsg = e.message
            } catch {
                errorMsg = error.localizedDescription
            }
            busy = false
        }
    }
}

// MARK: - TV QR Approval Sheet (phone approves TV login, like Android ScanActivity)

struct TVScanSheet: View {
    @ObservedObject var state: AppState
    @Environment(\.dismiss) private var dismiss

    @State private var scannedText: String = ""
    @State private var pendingToken: String = ""
    @State private var statusText = "请对准 TV 登录二维码"
    @State private var success = false
    @State private var working = false
    @State private var nonce = 0

    static func tokenFrom(_ scanned: String) -> String {
        let prefix = "metastream://tv-login?t="
        let s = scanned.trimmingCharacters(in: .whitespacesAndNewlines)
        guard s.hasPrefix(prefix) else { return "" }
        var rest = String(s.dropFirst(prefix.count))
        if let amp = rest.firstIndex(of: "&") { rest = String(rest[..<amp]) }
        rest = rest.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !rest.isEmpty, rest.count <= 128 else { return "" }
        for ch in rest.unicodeScalars {
            let v = ch.value
            let ok = (v >= 48 && v <= 57) || (v >= 65 && v <= 90) || (v >= 97 && v <= 122) || ch == "-" || ch == "_"
            if !ok { return "" }
        }
        return rest
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            QRScannerView(onScan: handleScan, onClose: { dismiss() })
                .ignoresSafeArea()

            VStack {
                Spacer()
                VStack(spacing: 10) {
                    Text(statusText)
                        .font(.subheadline.bold())
                        .foregroundColor(.white)
                        .multilineTextAlignment(.center)
                    if !pendingToken.isEmpty {
                        HStack(spacing: 14) {
                            Button("取消") {
                                pendingToken = ""
                                statusText = "请对准 TV 登录二维码"
                            }
                            .padding(.horizontal, 18)
                            .padding(.vertical, 10)
                            .background(Color.white.opacity(0.2))
                            .foregroundColor(.white)
                            .clipShape(Capsule())

                            Button(working ? "处理中…" : "允许登录") {
                                approve(token: pendingToken)
                            }
                            .disabled(working)
                            .padding(.horizontal, 24)
                            .padding(.vertical, 10)
                            .background(state.accent)
                            .foregroundColor(.black)
                            .clipShape(Capsule())
                        }
                    }
                }
                .padding(18)
                .background(Color.black.opacity(0.72))
                .clipShape(RoundedRectangle(cornerRadius: 18))
                .padding(.horizontal, 20)
                .padding(.bottom, 44)
            }
        }
        .id(nonce)
    }

    private func handleScan(_ text: String) {
        if !pendingToken.isEmpty || working || success { return }
        let token = Self.tokenFrom(text)
        guard !token.isEmpty else {
            scannedText = text
            statusText = "这不是 MetaStream TV 登录二维码，请重扫"
            return
        }
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        pendingToken = token
        statusText = "检测到 TV 登录请求\n确认以「\(state.user?.username ?? "")」的身份允许 TV 端登录？"
    }

    private func approve(token: String) {
        working = true
        Task {
            do {
                let r = try await state.meta.qrLoginApprove(token: token)
                statusText = r.ok ? "已授权，TV 端即将自动登录（\(r.username)）" : "授权已提交"
                success = true
                try? await Task.sleep(nanoseconds: 1_200_000_000)
                dismiss()
            } catch let e as ApiError {
                statusText = "授权失败：" + e.message + "（请重新扫码）"
                pendingToken = ""
            } catch {
                statusText = "授权失败，请重试"
                pendingToken = ""
            }
            working = false
        }
    }
}
