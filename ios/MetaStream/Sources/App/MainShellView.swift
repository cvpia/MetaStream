import SwiftUI

struct MainShellView: View {
    @ObservedObject var state: AppState

    var body: some View {
        ZStack {
            AppBackground(theme: state.theme)

            TabView(selection: $state.selectedTab) {
                NavigationStack(path: $state.discoverPath) {
                    DiscoverView(state: state)
                        .navigationDestination(for: AppRoute.self) { route in
                            routeDestination(route)
                        }
                }
                .tabItem { Label("发现", systemImage: "sparkles.tv") }
                .tag(0)

                NavigationStack(path: $state.libraryPath) {
                    LibraryView(state: state)
                        .navigationDestination(for: AppRoute.self) { route in
                            routeDestination(route)
                        }
                }
                .tabItem { Label("影视库", systemImage: "square.stack.3d.up.fill") }
                .tag(1)

                NavigationStack(path: $state.settingsPath) {
                    SettingsView(state: state)
                        .navigationDestination(for: AppRoute.self) { route in
                            routeDestination(route)
                        }
                }
                .tabItem { Label("设置", systemImage: "gearshape.fill") }
                .tag(2)
            }
            .tint(state.accent)

            // Toast overlay
            if let msg = state.toastText {
                VStack {
                    Spacer()
                    Text(msg)
                        .font(.system(size: 13.5, weight: .medium))
                        .foregroundColor(.white)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 11)
                        .background(Color.black.opacity(0.82))
                        .clipShape(Capsule())
                        .padding(.bottom, 92)
                        .padding(.horizontal, 20)
                        .transition(.opacity.combined(with: .move(edge: .bottom)))
                }
                .allowsHitTesting(false)
                .animation(.easeInOut(duration: 0.25), value: state.toastText)
            }
        }
        .sheet(isPresented: $state.showTVScanner) {
            TVScanSheet(state: state)
        }
        .fullScreenCover(item: $state.playingRequest) { req in
            PlayerScreen(itemId: req.id, state: state)
                .id(req.requestId)
        }
        .toolbarBackground(state.theme.glass ? Color.clear : state.theme.panel.opacity(0.95), for: .tabBar, .navigationBar)
        .toolbarBackground(.visible, for: .tabBar, .navigationBar)
        .preferredColorScheme(state.theme.colorScheme)
    }

    @ViewBuilder
    private func routeDestination(_ route: AppRoute) -> some View {
        switch route {
        case .detail(let source, let type, let id):
            DetailView(state: state, source: source, mediaType: type, itemId: id)
        case .search:
            SearchView(state: state)
        case .settingsTab(let key):
            SettingsView(state: state, forcedTab: key)
        }
    }
}

/// Top bar buttons shared by Discover and Library navigation bars.
struct TopBarTrailing: View {
    let state: AppState
    let stack: String // "discover" or "library"

    var body: some View {
        HStack(spacing: 14) {
            Button {
                if stack == "discover" { state.discoverPath.append(AppRoute.search) }
                else { state.libraryPath.append(AppRoute.search) }
            } label: {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundColor(state.theme.text)
            }
            Button {
                state.showTVScanner = true
            } label: {
                Image(systemName: "qrcode.viewfinder")
                    .font(.system(size: 19, weight: .semibold))
                    .foregroundColor(state.theme.text)
            }
        }
    }
}
