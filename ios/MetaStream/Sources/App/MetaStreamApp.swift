import SwiftUI

@main
struct MetaStreamApp: App {
    @StateObject private var state = AppState.shared
    @State private var didStart = false

    var body: some Scene {
        WindowGroup {
            ZStack {
                AppBackground(theme: state.theme)
                rootContent
            }
            .overlay(alignment: .top) {
                if state.phase != .ready, let msg = state.toastText {
                    Text(msg)
                        .font(.subheadline)
                        .multilineTextAlignment(.center)
                        .foregroundColor(.white)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 11)
                        .background(Color.black.opacity(0.85))
                        .clipShape(Capsule())
                        .padding(.top, 54)
                        .padding(.horizontal, 20)
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.25), value: state.toastText)
            .preferredColorScheme(state.theme.colorScheme)
            .tint(state.accent)
            .task {
                if !didStart {
                    didStart = true
                    await state.startup()
                }
            }
        }
    }

    @ViewBuilder
    private var rootContent: some View {
        switch state.phase {
        case .loading:
            VStack(spacing: 18) {
                LogoMark(size: 84)
                ProgressView("正在连接服务器…").tint(state.accent)
                Text(state.api.server)
                    .font(.caption)
                    .foregroundColor(state.theme.muted)
                    .lineLimit(1)
                Button {
                    state.openServerSetup()
                } label: {
                    Text("更改服务器地址")
                        .font(.subheadline.bold())
                        .padding(.horizontal, 20)
                        .padding(.vertical, 10)
                        .background(state.theme.accent.opacity(0.16))
                        .foregroundColor(state.accent)
                        .clipShape(Capsule())
                }
                .padding(.top, 6)
            }
            .padding(24)
        case .serverSetup:
            ServerSetupView(state: state)
        case .serverError(let msg):
            ServerErrorView(state: state, message: msg)
        case .login:
            LoginView(state: state, isSetup: false)
        case .setup:
            LoginView(state: state, isSetup: true)
        case .ready:
            MainShellView(state: state)
        }
    }
}
