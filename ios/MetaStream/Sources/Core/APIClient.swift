import Foundation

struct ApiError: Error, LocalizedError {
    let message: String
    let code: Int
    var authRequired: Bool = false
    var setupRequired: Bool = false
    var forbidden: Bool = false
    var errorDescription: String? { message }
}

final class APIClient: NSObject {
    static let shared = APIClient()

    private let defaults = UserDefaults.standard
    private let kServer = "ms_server_url"
    private let kCookieBackup = "ms_session_backup_"
    private let lock = NSLock()
    private var _server: String
    private(set) var session: URLSession!

    /// Invoked on main queue when a 401 is received (not during login attempts).
    var onUnauthorized: (() -> Void)?

    override init() {
        _server = APIClient.normalizeServerSafe(defaults.string(forKey: "ms_server_url"))
        super.init()
        let cfg = URLSessionConfiguration.default
        cfg.urlCache = URLCache(memoryCapacity: 16 * 1024 * 1024, diskCapacity: 64 * 1024 * 1024)
        cfg.httpCookieStorage = HTTPCookieStorage.shared
        cfg.httpCookieAcceptPolicy = .always
        cfg.httpShouldSetCookies = true
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 0
        cfg.waitsForConnectivity = false
        cfg.requestCachePolicy = .useProtocolCachePolicy
        session = URLSession(configuration: cfg, delegate: nil, delegateQueue: nil)
        restoreCookieBackup()
    }

    var hasConfiguredServer: Bool {
        let saved = (defaults.string(forKey: kServer) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return !saved.isEmpty
    }

    static func normalizeServerSafe(_ raw: String?) -> String {
        let s = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let candidate = s.isEmpty ? "http://192.168.1.100:8080" : s
        if let n = try? normalizeServer(candidate) { return n }
        return "http://192.168.1.100:8080"
    }

    static func normalizeServer(_ raw: String) throws -> String {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.isEmpty { throw ApiError(message: "请输入服务器地址", code: 0) }
        if !s.hasPrefix("http://") && !s.hasPrefix("https://") { s = "http://" + s }
        while s.hasSuffix("/") { s.removeLast() }
        guard let comps = URLComponents(string: s), let host = comps.host, !host.isEmpty else {
            throw ApiError(message: "服务器地址格式不正确，例如 http://192.168.1.10:8080", code: 0)
        }
        return s
    }

    var server: String {
        lock.lock(); defer { lock.unlock() }
        return _server
    }

    func setServer(_ raw: String) throws {
        let n = try APIClient.normalizeServer(raw)
        lock.lock()
        _server = n
        lock.unlock()
        defaults.set(n, forKey: kServer)
        persistCookies()
    }

    func hostKey(_ urlStr: String? = nil) -> String {
        let u = urlStr ?? server
        if let comps = URLComponents(string: u), let host = comps.host {
            let port = comps.port.map { ":\($0)" } ?? ""
            return host + port
        }
        return u
    }

    /// Cookie header for API requests (restored from backup if URLSession store was pruned).
    func cookieHeader() -> String {
        if let url = URL(string: server) {
            let cookies = HTTPCookieStorage.shared.cookies(for: url) ?? []
            if !cookies.isEmpty {
                return HTTPCookie.requestHeaderFields(with: cookies)["Cookie"] ?? ""
            }
        }
        let backup = defaults.string(forKey: kCookieBackup + hostKey()) ?? ""
        return backup.isEmpty ? "" : "ms_session=\(backup)"
    }

    func sessionCookieValue() -> String {
        if let url = URL(string: server) {
            let cookies = HTTPCookieStorage.shared.cookies(for: url) ?? []
            for c in cookies where c.name == "ms_session" { return c.value }
        }
        return defaults.string(forKey: kCookieBackup + hostKey()) ?? ""
    }

    func persistCookies() {
        guard let url = URL(string: server) else { return }
        let cookies = HTTPCookieStorage.shared.cookies(for: url) ?? []
        for c in cookies where c.name == "ms_session" {
            defaults.set(c.value, forKey: kCookieBackup + hostKey())
            return
        }
    }

    private func restoreCookieBackup() {
        let key = kCookieBackup + hostKey()
        guard let val = defaults.string(forKey: key), !val.isEmpty, let url = URL(string: server) else { return }
        let props: [HTTPCookiePropertyKey: Any] = [
            .name: "ms_session", .value: val, .domain: url.host ?? "", .path: "/",
            .originURL: url, .secure: "FALSE"
        ]
        if let cookie = HTTPCookie(properties: props) {
            HTTPCookieStorage.shared.setCookie(cookie)
        }
    }

    func clearCookies() {
        defaults.removeObject(forKey: kCookieBackup + hostKey())
        if let url = URL(string: server) {
            let cookies = HTTPCookieStorage.shared.cookies(for: url) ?? []
            for c in cookies { HTTPCookieStorage.shared.deleteCookie(c) }
        }
    }

    func clearAllCookies() {
        defaults.removeObject(forKey: kCookieBackup + hostKey())
        if let all = HTTPCookieStorage.shared.cookies { for c in all { HTTPCookieStorage.shared.deleteCookie(c) } }
    }

    func resolve(_ pathOrUrl: String) -> String {
        let p = pathOrUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        if p.isEmpty { return "" }
        if p.hasPrefix("http://") || p.hasPrefix("https://") { return p }
        return server + (p.hasPrefix("/") ? p : "/" + p)
    }

    func buildURL(path: String, query: [String: String]?) -> URL? {
        let base = path.hasPrefix("http://") || path.hasPrefix("https://") ? path : resolve(path)
        guard var comps = URLComponents(string: base) else { return nil }
        // If path contained already-encoded segments (e.g. %20), URLComponents keeps percentEncodedPath.
        if let query, !query.isEmpty {
            var items = comps.queryItems ?? []
            for (k, v) in query {
                items.removeAll { $0.name == k }
                items.append(URLQueryItem(name: k, value: v))
            }
            comps.queryItems = items
        }
        return comps.url
    }

    func makeRequest(method: String, path: String, query: [String: String]?, body: [String: Any]?, timeout: TimeInterval? = nil) throws -> URLRequest {
        guard let url = buildURL(path: path, query: query) else {
            throw ApiError(message: "服务器地址无效：\(server)", code: 0)
        }
        var req = URLRequest(url: url, timeoutInterval: timeout ?? 30)
        req.httpMethod = method
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
        let cookie = cookieHeader()
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        if let body {
            req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            req.httpBody = try JSONSerialization.data(withJSONObject: body, options: [])
        } else if method == "POST" || method == "PATCH" || method == "PUT" {
            req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            req.httpBody = Data("{}".utf8)
        }
        return req
    }

    func raw(method: String, path: String, query: [String: String]? = nil, body: [String: Any]? = nil, timeout: TimeInterval? = nil) async throws -> Data {
        let req: URLRequest
        do {
            req = try makeRequest(method: method, path: path, query: query, body: body, timeout: timeout)
        } catch let e as ApiError {
            throw e
        } catch {
            throw ApiError(message: "请求构造失败：\(error.localizedDescription)", code: 0)
        }
        let data: Data
        let resp: URLResponse
        do {
            (data, resp) = try await session.data(for: req)
        } catch {
            throw ApiError(message: "无法连接服务器：\(error.localizedDescription)", code: 0)
        }
        guard let http = resp as? HTTPURLResponse else {
            throw ApiError(message: "服务器响应异常", code: 0)
        }
        persistCookies()
        if (200..<300).contains(http.statusCode) { return data }

        var message = ""
        var authRequired = false, setupRequired = false, forbidden = false
        if let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            if let e = obj["error"] as? String { message = e }
            if message.isEmpty, let m = obj["message"] as? String { message = m }
            authRequired = (obj["authRequired"] as? Bool) ?? false
            setupRequired = (obj["setupRequired"] as? Bool) ?? false
            forbidden = (obj["forbidden"] as? Bool) ?? false
        }
        if message.isEmpty {
            switch http.statusCode {
            case 401: message = "需要登录才能访问"
            case 403: message = "当前账号无权执行该操作"
            case 404: message = "请求的内容不存在"
            default: message = "请求失败 (HTTP \(http.statusCode))"
            }
        }
        if http.statusCode == 401 { authRequired = true }
        if http.statusCode == 403 { forbidden = true }
        if http.statusCode == 401 && !path.hasPrefix("/api/auth/login") && !path.hasPrefix("/api/auth/setup") && !path.hasPrefix("/api/auth/qr/") {
            DispatchQueue.main.async { [weak self] in self?.onUnauthorized?() }
        }
        throw ApiError(message: message, code: http.statusCode, authRequired: authRequired, setupRequired: setupRequired, forbidden: forbidden)
    }

    func get<T: Decodable>(_ path: String, query: [String: String]? = nil, _ type: T.Type = T.self, timeout: TimeInterval? = nil) async throws -> T {
        let data = try await raw(method: "GET", path: path, query: query, timeout: timeout)
        return try decode(T.self, from: data)
    }

    func post<T: Decodable>(_ path: String, _ type: T.Type, body: [String: Any]? = nil, timeout: TimeInterval? = nil) async throws -> T {
        let data = try await raw(method: "POST", path: path, body: body, timeout: timeout)
        return try decode(T.self, from: data)
    }

    func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        do {
            return try JSONDecoder().decode(T.self, from: data)
        } catch {
            throw ApiError(message: "服务器返回格式错误：\(error.localizedDescription)", code: 500)
        }
    }

    func getData(pathOrUrl: String) async throws -> Data {
        let full = resolve(pathOrUrl)
        guard let url = URL(string: full) else { throw ApiError(message: "链接无效", code: 0) }
        var req = URLRequest(url: url, timeoutInterval: 120)
        req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
        let cookie = cookieHeader()
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        let (data, resp): (Data, URLResponse)
        do {
            (data, resp) = try await session.data(for: req)
        } catch {
            throw ApiError(message: "下载失败：\(error.localizedDescription)", code: 0)
        }
        guard let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw ApiError(message: "下载失败 (HTTP \((resp as? HTTPURLResponse)?.statusCode ?? 0))", code: (resp as? HTTPURLResponse)?.statusCode ?? 0)
        }
        return data
    }

    func uploadBackground(data: Data, filename: String) async throws -> UIState? {
        let boundary = "Boundary-\(UUID().uuidString)"
        guard let url = buildURL(path: "/api/settings/ui/background", query: nil) else {
            throw ApiError(message: "服务器地址无效", code: 0)
        }
        var req = URLRequest(url: url, timeoutInterval: 120)
        req.httpMethod = "POST"
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
        let cookie = cookieHeader()
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
        var body = Data()
        let mime: String = filename.lowercased().hasSuffix(".png") ? "image/png" : "image/jpeg"
        body.append("--\(boundary)\r\n".data(using: .utf8)!)
        body.append("Content-Disposition: form-data; name=\"file\"; filename=\"\(filename)\"\r\n".data(using: .utf8)!)
        body.append("Content-Type: \(mime)\r\n\r\n".data(using: .utf8)!)
        body.append(data)
        body.append("\r\n--\(boundary)--\r\n".data(using: .utf8)!)
        req.httpBody = body

        let (out, resp) = try await session.upload(for: req, from: body)
        guard let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw ApiError(message: "上传失败 (HTTP \((resp as? HTTPURLResponse)?.statusCode ?? 0))", code: (resp as? HTTPURLResponse)?.statusCode ?? 0)
        }
        struct Resp: Codable { let ui: UIState? }
        let r = try decode(Resp.self, from: out)
        persistCookies()
        return r.ui
    }
}

// MARK: - Typed API wrapper

final class MetaAPI {
    private let api = APIClient.shared

    static func enc(_ s: String) -> String {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "%?#")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }

    // Auth
    func authStatus(timeout: TimeInterval? = 8) async throws -> AuthStatus {
        try await api.get("/api/auth/status", AuthStatus.self, timeout: timeout)
    }
    func setup(username: String, password: String) async throws -> LoginResponse {
        try await api.post("/api/auth/setup", LoginResponse.self, body: ["username": username, "password": password])
    }
    func login(username: String, password: String) async throws -> LoginResponse {
        try await api.post("/api/auth/login", LoginResponse.self, body: ["username": username, "password": password])
    }
    func logout() async throws {
        _ = try await api.post("/api/auth/logout", LoginResponse.self, body: [:])
        api.clearCookies()
    }
    func changePassword(old: String, new: String) async throws {
        _ = try await api.raw(method: "POST", path: "/api/auth/password", body: ["oldPassword": old, "newPassword": new])
    }
    func setPlayMode(_ mode: String) async throws -> UserView? {
        struct R: Codable { let user: UserView? }
        return try await api.post("/api/auth/prefs", R.self, body: ["playMode": mode]).user
    }

    // QR login (TV <-> phone)
    func qrLoginStart() async throws -> QRLoginStart { try await api.post("/api/auth/qr/start", QRLoginStart.self, body: [:]) }
    func qrLoginStatus(token: String) async throws -> QRLoginStatus {
        try await api.get("/api/auth/qr/status", query: ["token": token], QRLoginStatus.self)
    }
    func qrLoginApprove(token: String) async throws -> QRLoginApprove {
        try await api.post("/api/auth/qr/approve", QRLoginApprove.self, body: ["token": token])
    }
    func qrLoginClaim(token: String) async throws -> LoginResponse {
        try await api.post("/api/auth/qr/claim", LoginResponse.self, body: ["token": token])
    }

    // Accounts
    func accounts() async throws -> AccountList { try await api.get("/api/accounts", AccountList.self) }
    @discardableResult func createAccount(_ body: [String: Any]) async throws -> Data { try await api.raw(method: "POST", path: "/api/accounts", body: body) }
    @discardableResult func patchAccount(id: String, patch: [String: Any]) async throws -> Data {
        try await api.raw(method: "PATCH", path: "/api/accounts/\(MetaAPI.enc(id))", body: patch)
    }
    func deleteAccount(id: String) async throws { _ = try await api.raw(method: "DELETE", path: "/api/accounts/\(MetaAPI.enc(id))") }

    // Config / settings
    func bootstrap() async throws -> Bootstrap { try await api.get("/api/bootstrap", Bootstrap.self) }
    func meta() async throws -> MetaData { try await api.get("/api/meta", MetaData.self) }

    func saveUi(theme: String, accent: String, bgColor: String?, bgImage: String?) async throws -> UIState? {
        var body: [String: Any] = ["theme": theme, "accent": accent]
        if let bgColor { body["bgColor"] = bgColor }
        if let bgImage { body["bgImage"] = bgImage }
        struct R: Codable { let ui: UIState? }
        return try await api.post("/api/settings/ui", R.self, body: body).ui
    }

    func uploadBackground(_ data: Data, filename: String) async throws -> UIState? {
        try await api.uploadBackground(data: data, filename: filename)
    }

    func deleteBackground() async throws -> UIState? {
        struct R: Codable { let ui: UIState? }
        let data = try await api.raw(method: "DELETE", path: "/api/settings/ui/background")
        return (try? JSONDecoder().decode(R.self, from: data))?.ui
    }

    func saveTmdb(_ cfg: TMDBConfig) async throws -> TMDBConfig? {
        struct R: Codable { let tmdb: TMDBConfig? }
        let body: [String: Any] = [
            "apiKey": cfg.apiKey, "accessToken": cfg.accessToken, "proxy": cfg.proxy,
            "apiBase": cfg.apiBase, "imageBase": cfg.imageBase, "language": cfg.language
        ]
        let data = try await api.raw(method: "POST", path: "/api/settings/tmdb", body: body)
        return (try? JSONDecoder().decode(R.self, from: data))?.tmdb ?? cfg
    }

    func saveJying(baseUrl: String, username: String, password: String) async throws {
        _ = try await api.raw(method: "POST", path: "/api/settings/jying", body: ["baseUrl": baseUrl, "username": username, "password": password])
    }

    func savePlay(_ body: [String: Any]) async throws {
        _ = try await api.raw(method: "POST", path: "/api/settings/play", body: body)
    }

    func saveSubtitleKey(_ key: String) async throws {
        _ = try await api.raw(method: "POST", path: "/api/subtitle/config", body: ["apiKey": key])
    }

    func saveLibraryConfig(mount: String, categoryMode: String, strmDir: String? = nil) async throws {
        var body: [String: Any] = ["mount": mount, "categoryMode": categoryMode]
        if let strmDir { body["strmDir"] = strmDir }
        _ = try await api.raw(method: "POST", path: "/api/settings/library", body: body)
    }

    func savePanCookie(_ cookie: String) async throws {
        _ = try await api.raw(method: "POST", path: "/api/settings/pan115", body: ["cookie": cookie])
    }

    func tmdbPing() async throws -> TMDBCheck { try await api.post("/api/tmdb/ping", TMDBCheck.self) }
    func hwaccel() async throws -> HWCache { try await api.get("/api/hwaccel", HWCache.self) }
    func hwaccelRefresh() async throws -> HWCache { try await api.post("/api/hwaccel/refresh", HWCache.self) }
    func organizeStrm() async throws -> OrganizeResult { try await api.post("/api/library/organize-strm", OrganizeResult.self) }

    // 115
    func qrChannels() async throws -> QRChannels { try await api.get("/api/115/qrcode/channels", QRChannels.self) }
    func qrStart(app: String) async throws -> QRStart { try await api.post("/api/115/qrcode/start", QRStart.self, body: ["app": app]) }
    func qrStatus(uid: String) async throws -> QRStatus { try await api.get("/api/115/qrcode/status", query: ["uid": uid], QRStatus.self) }
    func account115() async throws -> AccountResponse { try await api.get("/api/115/account", AccountResponse.self) }
    func logout115() async throws { _ = try await api.raw(method: "POST", path: "/api/115/logout", body: [:]) }

    // Discover / search / detail
    func discover(_ query: [String: String]) async throws -> DiscoverResponse { try await api.get("/api/discover", query: query, DiscoverResponse.self) }
    func detail(source: String, type: String, id: String) async throws -> Detail {
        try await api.get("/api/detail", query: ["source": source, "type": type, "id": id], Detail.self)
    }
    func search(_ q: String) async throws -> SearchResponse { try await api.get("/api/search", query: ["q": q], SearchResponse.self) }

    // Resources
    func findResources(title: String, originalTitle: String, year: Int, tmdbId: Int, mediaType: String) async throws -> FindResult {
        let body: [String: Any] = ["title": title, "originalTitle": originalTitle, "year": year, "tmdbId": tmdbId, "mediaType": mediaType]
        return try await api.post("/api/resources/find", FindResult.self, body: body)
    }

    func resourceLink(resourceId: Int) async throws -> LinkResponse {
        try await api.post("/api/resources/link", LinkResponse.self, body: ["resourceId": resourceId])
    }

    func transfer(_ body: [String: Any]) async throws -> TransferResponse { try await api.post("/api/transfer", TransferResponse.self, body: body) }
    func offlinePush(_ body: [String: Any]) async throws -> TransferResponse { try await api.post("/api/offline/push", TransferResponse.self, body: body) }

    // Subtitles
    func subSearch(id: String, mode: String, lang: String, q: String) async throws -> SubSearchResponse {
        var params: [String: String] = [:]
        if !mode.isEmpty { params["mode"] = mode }
        if !lang.isEmpty { params["lang"] = lang }
        if !q.isEmpty { params["q"] = q }
        return try await api.get("/api/play/\(MetaAPI.enc(id))/subtitles/search", query: params, SubSearchResponse.self)
    }

    func subDownload(fileId: Int64) async throws -> SubtitleData {
        try await api.post("/api/subtitles/download", SubtitleData.self, body: ["fileId": Int(fileId)])
    }

    func subFetchUrl(url: String) async throws -> SubtitleData {
        try await api.post("/api/subtitles/fetch-url", SubtitleData.self, body: ["url": url])
    }

    func subTracks(id: String) async throws -> SubTrackList {
        try await api.get("/api/play/\(MetaAPI.enc(id))/subtitles", SubTrackList.self)
    }

    // subExtractVtt polls the extraction endpoint until the WebVTT is ready
    // (202 running → wait → retry), reporting progress through the callback.
    func subExtractVtt(id: String, idx: Int, progress: ((String) -> Void)? = nil) async throws -> String {
        let path = "/api/play/\(MetaAPI.enc(id))/subtitles/\(idx)/vtt"
        while true {
            let data = try await api.getData(pathOrUrl: path)
            guard let text = String(data: data, encoding: .utf8) else {
                throw ApiError(message: "字幕数据无效", code: 500)
            }
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("{"),
               let jd = trimmed.data(using: .utf8),
               let o = try? JSONSerialization.jsonObject(with: jd) as? [String: Any],
               (o["status"] as? String) == "running" {
                progress?(o["message"] as? String ?? "字幕提取中…")
                try await Task.sleep(nanoseconds: 3_000_000_000)
                continue
            }
            return text
        }
    }

    // Library
    func library(_ query: [String: String]) async throws -> LibraryResponse { try await api.get("/api/library", query: query, LibraryResponse.self) }
    func libraryStatus() async throws -> LibStatus { try await api.get("/api/library/status", LibStatus.self) }
    func deleteLibraryBatch(ids: [String], deletePan: Bool) async throws {
        _ = try await api.raw(method: "POST", path: "/api/library/delete", body: ["ids": ids, "deletePan": deletePan])
    }
    func saveProgress(id: String, pos: Double, duration: Double) async throws {
        _ = try await api.raw(method: "POST", path: "/api/library/\(MetaAPI.enc(id))/progress", body: ["pos": pos, "duration": duration])
    }
    func makeStrm(id: String) async throws -> Data { try await api.raw(method: "POST", path: "/api/library/\(MetaAPI.enc(id))/strm", body: [:]) }
    func mergeVersions() async throws { _ = try await api.raw(method: "POST", path: "/api/library/merge-versions", body: [:]) }

    func versions(id: String) async throws -> [LibVersion] {
        struct R: Codable { let versions: [LibVersion]? }
        return try await api.get("/api/library/\(MetaAPI.enc(id))/versions", R.self).versions ?? []
    }

    // Playback URLs
    func playInfo(_ id: String) async throws -> PlayInfo { try await api.get("/api/play/\(MetaAPI.enc(id))/info", PlayInfo.self) }
    func isoPlan(id: String, fresh: Bool = false) async throws -> ISOClientPlan {
        try await api.get("/api/play/\(MetaAPI.enc(id))/iso/plan", query: fresh ? ["fresh": "1"] : nil, ISOClientPlan.self, timeout: 45)
    }
    func isoCancel(_ id: String) async throws { _ = try await api.raw(method: "POST", path: "/api/play/\(MetaAPI.enc(id))/iso/cancel", body: [:]) }

    func streamURLPath(id: String, t: Int, quality: String, mode: String, audioIndex: Int, enc: String) -> String {
        var s = "/api/play/\(MetaAPI.enc(id))/stream?t=\(max(0, t))&q=\(MetaAPI.enc(quality))&mode=\(MetaAPI.enc(mode))"
        if !enc.isEmpty { s += "&enc=\(MetaAPI.enc(enc))" }
        s += "&aidx=\(max(0, audioIndex))"
        return s
    }

    func streamUrl(id: String, t: Int, quality: String, mode: String, audioIndex: Int, enc: String) -> String {
        return api.resolve(streamURLPath(id: id, t: t, quality: quality, mode: mode, audioIndex: audioIndex, enc: enc))
    }

    func directUrlPath(id: String, fresh: Bool) -> String {
        return "/api/play/\(MetaAPI.enc(id))/direct" + (fresh ? "?fresh=1" : "")
    }

    func directUrl(id: String, fresh: Bool) -> String { api.resolve(directUrlPath(id: id, fresh: fresh)) }
    func proxyUrlPath(id: String) -> String { "/api/play/\(MetaAPI.enc(id))/proxy" }
    func proxyUrl(id: String) -> String { api.resolve(proxyUrlPath(id: id)) }
    func frameUrlPath(id: String, t: Int) -> String { "/api/play/\(MetaAPI.enc(id))/frame?t=\(max(0, t))" }

    // Auto plan
    func autoPlan() async throws -> AutoPlanGet { try await api.get("/api/autoplan", AutoPlanGet.self) }
    func autoPlanProgress() async throws -> AutoPlanStatus { try await api.get("/api/autoplan/progress", AutoPlanStatus.self) }
    func saveAutoPlan(_ body: [String: Any]) async throws { _ = try await api.raw(method: "POST", path: "/api/autoplan", body: body) }
    func addAutoPlanRule(_ rule: AutoPlanRule) async throws {
        let data = try JSONEncoder().encode(rule)
        let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        _ = try await api.raw(method: "POST", path: "/api/autoplan/rules", body: obj)
    }
    func runAutoPlan() async throws { _ = try await api.raw(method: "POST", path: "/api/autoplan/run", body: [:]) }
    func stopAutoPlan() async throws { _ = try await api.raw(method: "POST", path: "/api/autoplan/stop", body: [:]) }
    func clearAutoPlanSeen() async throws { _ = try await api.raw(method: "POST", path: "/api/autoplan/seen/clear", body: [:]) }

    // Logs / about
    func logs(_ query: [String: String]) async throws -> LogsResponse { try await api.get("/api/logs", query: query, LogsResponse.self) }
    func saveLogsConfig(_ cfg: LogConfig) async throws {
        let data = try JSONEncoder().encode(cfg)
        let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        _ = try await api.raw(method: "POST", path: "/api/logs/config", body: obj)
    }
    func deleteLogs() async throws { _ = try await api.raw(method: "DELETE", path: "/api/logs") }
    func rotateLogs() async throws { _ = try await api.raw(method: "POST", path: "/api/logs/rotate", body: [:]) }
    func logsExportUrl(file: String?) -> String {
        let base = api.resolve("/api/logs/export")
        if let file, !file.isEmpty { return base + "?file=" + MetaAPI.enc(file) }
        return base
    }
    func about() async throws -> AboutInfo { try await api.get("/api/about", AboutInfo.self) }
    func updateInfo() async throws -> UpdateInfo { try await api.get("/api/update", UpdateInfo.self) }
    func checkUpdate() async throws -> UpdateInfo { try await api.post("/api/update/check", UpdateInfo.self, body: [:]) }

    func transfers(limit: Int = 50) async throws -> [TransferRecord] {
        struct R: Codable { let items: [TransferRecord]? }
        return try await api.get("/api/transfers", query: ["limit": String(limit)], R.self).items ?? []
    }
}
