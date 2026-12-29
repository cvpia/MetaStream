import Foundation
import SwiftUI

enum AppPhase: Equatable {
    case loading
    case serverSetup
    case serverError(String)
    case login
    case setup
    case ready
}

private struct LibLookup {
    let tmdb: Set<String>
    let titles: Set<String>
    let titleYears: Set<String>

    init(_ st: LibStatus) {
        tmdb = Set(st.tmdb)
        titles = Set(st.titles)
        titleYears = Set(st.titleYears)
    }
}

struct PlayRequest: Identifiable, Equatable {
    let id: String
    var identity: String { id }
    var requestId: UUID = UUID()
}

enum AppRoute: Hashable {
    case detail(source: String, type: String, id: String)
    case search
    case settingsTab(String)
}

@MainActor
final class AppState: ObservableObject {
    static let shared = AppState()

    let api = APIClient.shared
    let meta = MetaAPI()

    @Published var phase: AppPhase = .loading
    @Published var auth: AuthStatus?
    @Published var boot: Bootstrap?
    @Published var metaData: MetaData?
    @Published var libStatus: LibStatus? {
        didSet { libIndex = nil }
    }
    private var libIndex: LibLookup?
    @Published var toastText: String?
    @Published var selectedTab: Int = 0
    @Published var discoverPath = NavigationPath()
    @Published var libraryPath = NavigationPath()
    @Published var settingsPath = NavigationPath()
    @Published var pendingSettingsTab: String?
    @Published var playingRequest: PlayRequest?
    @Published var showTVScanner: Bool = false
    @Published var serverInput: String = APIClient.shared.server

    private var toastTask: Task<Void, Never>?
    private var sessionEpoch = 0

    var ui: UIState {
        if let u = boot?.ui { return u }
        if let u = auth?.ui { return u }
        return UIState()
    }

    var theme: ThemeColors { ThemeColors(ui: ui) }
    var accent: Color { theme.accent }

    var user: UserView? { auth?.user }
    var isAdmin: Bool { user?.isAdmin == true }
    var canAdd: Bool { user?.canAdd == true }
    var canPlay: Bool { user?.canPlay == true }
    var isGuest: Bool { user?.role == "guest" }

    var constantsQualities: [String] { ["original", "1080", "720", "480"] }
    var rates: [Double] { [0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 3.0] }

    func setupCallbacks() {
        api.onUnauthorized = { [weak self] in
            guard let self else { return }
            Task { @MainActor in
                if self.phase == .ready {
                    self.auth?.authenticated = false
                    self.playingRequest = nil
                    self.phase = .login
                    self.showToast("登录已失效，请重新登录")
                }
            }
        }
    }

    func startup() async {
        LocalProxy.shared.startIfNeeded()
        setupCallbacks()
        if !api.hasConfiguredServer {
            phase = .serverSetup
            return
        }
        await reloadSession()
    }

    func reloadSession() async {
        sessionEpoch += 1
        let epoch = sessionEpoch
        phase = .loading
        do {
            let a = try await meta.authStatus(timeout: 8)
            guard epoch == sessionEpoch else { return }
            auth = a
            if a.setupRequired || !a.configured {
                phase = .setup
                return
            }
            if !a.authenticated {
                phase = .login
                return
            }
            try? await refreshBoot()
            guard epoch == sessionEpoch else { return }
            phase = .ready
        } catch let e as ApiError {
            guard epoch == sessionEpoch else { return }
            phase = .serverError(e.message)
        } catch {
            guard epoch == sessionEpoch else { return }
            phase = .serverError(error.localizedDescription)
        }
    }

    func openServerSetup() {
        sessionEpoch += 1
        phase = .serverSetup
    }

    /// Saves and connects to a server. Returns an inline error message only when
    /// the address format is invalid; network errors transition to .serverError.
    func connectServer(_ raw: String) async -> String? {
        do {
            try api.setServer(raw)
        } catch let e as ApiError {
            return e.message
        } catch {
            return error.localizedDescription
        }
        serverInput = api.server
        resetSessionState()
        await reloadSession()
        return nil
    }

    @discardableResult
    func changeServer(_ raw: String) async -> Bool {
        let err = await connectServer(raw)
        if let err {
            showToast(err)
            return false
        }
        return true
    }

    private func resetSessionState() {
        sessionEpoch += 1
        auth = nil; boot = nil; metaData = nil; libStatus = nil
        discoverPath = NavigationPath()
        libraryPath = NavigationPath()
        settingsPath = NavigationPath()
    }

    func login(username: String, password: String) async throws {
        _ = try await meta.login(username: username, password: password)
        auth = try await meta.authStatus()
        try? await refreshBoot()
        phase = .ready
    }

    func setupAccount(username: String, password: String) async throws {
        _ = try await meta.setup(username: username, password: password)
        auth = try await meta.authStatus()
        try? await refreshBoot()
        phase = .ready
    }

    func logout() async {
        do { try await meta.logout() } catch { api.clearCookies() }
        resetSessionState()
        auth = try? await meta.authStatus()
        phase = .login
    }

    @discardableResult
    func refreshBoot() async throws -> Bootstrap {
        let b = try await meta.bootstrap()
        boot = b
        if auth != nil { auth?.ui = b.ui }
        return b
    }

    func ensureBoot() async throws -> Bootstrap {
        if let b = boot { return b }
        return try await refreshBoot()
    }

    func ensureMeta() async throws -> MetaData {
        if let m = metaData { return m }
        let m = try await meta.meta()
        metaData = m
        return m
    }

    func ensureLibStatus(force: Bool = false) async throws -> LibStatus {
        if let s = libStatus, !force { return s }
        let s = try await meta.libraryStatus()
        libStatus = s
        return s
    }

    func applyPublicUi(_ u: UIState?) {
        guard let u else { return }
        if auth == nil { auth = AuthStatus(configured: true, authenticated: false, setupRequired: false, ui: u, user: nil) }
        else { auth?.ui = u }
        objectWillChange.send()
    }

    func markInLibrary(_ items: inout [UnifiedItem]) {
        guard libStatus != nil else { return }
        for i in items.indices where isInLibrary(items[i]) {
            items[i].inLibrary = true
        }
    }

    func isInLibrary(_ it: UnifiedItem, _ st: LibStatus? = nil) -> Bool {
        let idx: LibLookup
        if let st {
            idx = LibLookup(st)
        } else {
            guard let cur = libStatus else { return false }
            if let cached = libIndex {
                idx = cached
            } else {
                let built = LibLookup(cur)
                libIndex = built
                idx = built
            }
        }
        let mt = it.mediaType == "tv" ? "tv" : "movie"
        if it.source == "tmdb" && it.id > 0 && idx.tmdb.contains("\(mt):\(it.id)") { return true }
        let nt = Fmt.normTitle(it.title)
        guard !nt.isEmpty, idx.titles.contains(nt) else { return false }
        let yr: String = {
            if let y = it.year, !y.isEmpty { return y }
            if let d = it.date, d.count >= 4 { return String(d.prefix(4)) }
            return ""
        }()
        return yr.isEmpty || idx.titleYears.contains("\(nt)|\(yr)")
    }

    func play(itemId: String) {
        guard !itemId.isEmpty else { return }
        if !canPlay {
            showToast("当前账号未开通播放权限")
            return
        }
        playingRequest = PlayRequest(id: itemId)
    }

    func openSettings(tab: String) {
        pendingSettingsTab = tab
        selectedTab = 2
        settingsPath = NavigationPath()
    }

    func showToast(_ msg: String) {
        guard !msg.isEmpty else { return }
        toastTask?.cancel()
        toastText = msg
        toastTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            if !Task.isCancelled { self?.toastText = nil }
        }
    }
}
