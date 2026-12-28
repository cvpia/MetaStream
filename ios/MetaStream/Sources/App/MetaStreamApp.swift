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
            VStack(spacing: 16) {
                LogoMark(size: 84)
                ProgressView("正在连接服务器…").tint(state.accent)
            }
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
