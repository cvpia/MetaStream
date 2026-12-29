import Foundation
import SwiftUI
import AVFoundation

struct EmbeddedSubTrack: Identifiable, Equatable {
    let vlcId: Int32
    let label: String
    var id: Int32 { vlcId }
}

final class PlayerPrefs {
    static let qualities = ["original", "1080", "720", "480"]
    static let rates: [Double] = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 3.0]
    private let defaults = UserDefaults.standard
    private let prefix: String

    init(device: String = "mobile") { self.prefix = "ms-player-\(device)." }

    var quality: String {
        get { let q = defaults.string(forKey: prefix + "quality") ?? "1080"; return Self.qualities.contains(q) ? q : "1080" }
        set { defaults.set(newValue, forKey: prefix + "quality") }
    }
    var rate: Double {
        get { let r = defaults.object(forKey: prefix + "rate") != nil ? defaults.double(forKey: prefix + "rate") : 1.0; return min(4, max(0.25, r)) }
        set { defaults.set(min(4, max(0.25, newValue)), forKey: prefix + "rate") }
    }
    var autoNext: Bool {
        get { defaults.object(forKey: prefix + "autoNext") != nil ? defaults.bool(forKey: prefix + "autoNext") : true }
        set { defaults.set(newValue, forKey: prefix + "autoNext") }
    }
    var colorFix: Bool {
        get { defaults.bool(forKey: prefix + "colorFix") }
        set { defaults.set(newValue, forKey: prefix + "colorFix") }
    }
    var volume: Float {
        get { defaults.object(forKey: prefix + "volume") != nil ? defaults.float(forKey: prefix + "volume") : 1.0 }
        set { defaults.set(min(1, max(0, newValue)), forKey: prefix + "volume") }
    }
    var zoom: CGFloat {
        get { let z = defaults.double(forKey: prefix + "zoom"); return z > 0 ? CGFloat(min(3, max(1, z))) : 1.0 }
        set { defaults.set(Double(newValue), forKey: prefix + "zoom") }
    }
    var seekStep: Int {
        get { let s = defaults.integer(forKey: prefix + "seekStep"); return s >= 5 ? s : 15 }
        set { defaults.set(max(5, newValue), forKey: prefix + "seekStep") }
    }
    var nextCountdown: Int {
        get { defaults.object(forKey: prefix + "nextCountdown") != nil ? min(30, max(0, defaults.integer(forKey: prefix + "nextCountdown"))) : 5 }
        set { defaults.set(min(30, max(0, newValue)), forKey: prefix + "nextCountdown") }
    }
    var subLang: String {
        get { defaults.string(forKey: prefix + "subLang") ?? "zh-CN,zh-TW,en" }
        set { defaults.set(newValue, forKey: prefix + "subLang") }
    }

    func skip(for id: String) -> (intro: Int, outro: Int) {
        let raw = defaults.string(forKey: "skip_\(id)") ?? ""
        let p = raw.components(separatedBy: ",")
        guard p.count >= 2 else { return (0, 0) }
        return (max(0, Int(p[0]) ?? 0), max(0, Int(p[1]) ?? 0))
    }

    func saveSkip(id: String, intro: Int, outro: Int) {
        defaults.set("\(max(0, intro)),\(max(0, outro))", forKey: "skip_\(id)")
    }
}

/// Prevents URLSession from following 302 itself or downloading any video bytes,
/// so we can read the signed `Location` header and hand it straight to native VLC.
private final class RedirectBlocker: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

@MainActor
final class PlayerController: NSObject, ObservableObject, VLCMediaPlayerDelegate {
    let id: String
    let prefs = PlayerPrefs(device: "mobile")
    let meta = MetaAPI()
    let api = APIClient.shared

    @Published var info: PlayInfo?
    @Published var streamKind = ""      // "" | direct | proxy | stream
    @Published var streamMode = ""      // "" | remux | transcode
    @Published var stateLabel = ""
    @Published var quality: String
    @Published var rate: Double
    @Published var colorFix: Bool
    @Published var audioIndex: Int = 0
    @Published var isPlaying = false
    @Published var position: Double = 0
    @Published var duration: Double = 0
    @Published var videoWidth: Int = 0
    @Published var videoHeight: Int = 0

    @Published var showBuffer: Bool = false
    @Published var bufferTitle: String = ""
    @Published var bufferDesc: String = ""
    @Published var bufferBlocking: Bool = false

    @Published var fatal: Bool = false
    @Published var fatalMessage: String = ""
    @Published var fatalAt: Int = 0
    @Published var fatalDirectFailed: Bool = false

    @Published var isoState: IsoState?
    @Published var subtitleText: String = ""
    @Published var embeddedSubs: [EmbeddedSubTrack] = []
    @Published var skipIntro: Int = 0
    @Published var skipOutro: Int = 0

    @Published var nextEpisodePrompt: EpisodeItem?
    @Published var nextCountdownLeft: Int = 0
    @Published var resumeNotice: String = ""

    let player: VLCMediaPlayer
    var subs: SubtitleController!
    var onEndedPlayNext: ((String) -> Void)?
    var onCloseRequest: (() -> Void)?

    private var destroyed = false
    private var started = false
    private var manualServer = false
    private var directRetried = false
    private var seekBase = 0
    private var pendingResume = 0.0
    private var totalDuration = 0.0
    private var encOverride = ""
    private var audioTouched = false
    private var introChecked = false
    private var outroFired = false
    private var hasRendered = false
    private var lastPos: Double = 0
    private var lastSubText: String = ""
    private var progressTicks = 0
    private var pollGen = 0
    private var isoPollGen = 0
    private var isoWaiting = false
    private var watchdogTask: Task<Void, Never>?
    private var timer: Timer?
    private var loadTask: Task<Void, Never>?
    private var directResolveTask: Task<Void, Never>?
    private var sourceGen = 0
    private var mediaGeneration = 0
    private var lastErrorHandledGen = 0
    private var playStartedAt: Date = .distantPast
    private var expectedMediaURL = ""
    private var silentRecoveries = 0
    private var appliedSubKey: String = ""
    private var resumeNoticeShown = false
    private var backgroundObserver: NSObjectProtocol?
    private var foregroundObserver: NSObjectProtocol?
    private var volumePersistTask: Task<Void, Never>?
    private var zoomPersistTask: Task<Void, Never>?

    init(id: String) {
        self.id = id
        self.quality = PlayerPrefs(device: "mobile").quality
        self.rate = PlayerPrefs(device: "mobile").rate
        self.colorFix = PlayerPrefs(device: "mobile").colorFix

        let p = VLCMediaPlayer()
        p.delegate = nil // assigned after super.init
        self.player = p

        super.init()
        self.player.delegate = self

        self.subs = SubtitleController(itemId: id) { [weak self] in
            Task { @MainActor [weak self] in
                self?.applySubtitleMode()
                self?.refreshSubtitleText()
            }
        }

        try? AVAudioSession.sharedInstance().setCategory(.playback, options: [.allowAirPlay, .allowBluetoothA2DP])
        try? AVAudioSession.sharedInstance().setActive(true)
        self.player.audio?.volume = Int32((prefs.volume * 100).rounded())
        self.player.rate = Float(rate)

        timer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.tick() }
        }

        backgroundObserver = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.saveProgress(force: true) }
        }
        foregroundObserver = NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.pollInfoIfNeeded() }
        }
    }

    func setDrawable(_ view: UIView) {
        player.drawable = view
    }

    // MARK: - Policy helpers (mirrors PlayerController.java)

    static func audioTrackDecodable(_ a: StreamInfo) -> Bool {
        let c = (a.codecName ?? "").trimmingCharacters(in: .whitespaces).lowercased()
        return !c.isEmpty && c != "none" && c != "unknown" && !c.hasPrefix("av3a")
    }

    static func preferredAudioIdx(_ probe: ProbeInfo?, _ hint: Int) -> Int {
        let auds = probe?.audios ?? []
        if auds.isEmpty { return 0 }
        if hint >= 0 && hint < auds.count && audioTrackDecodable(auds[hint]) { return hint }
        if audioTrackDecodable(auds[0]) { return 0 }
        for (i, a) in auds.enumerated() where (a.codecName ?? "").lowercased() == "aac" && audioTrackDecodable(a) { return i }
        for (i, a) in auds.enumerated() where audioTrackDecodable(a) { return i }
        return 0
    }

    // MARK: - Loading

    func loadAndBegin() {
        loadTask?.cancel()
        loadTask = Task { [weak self] in
            guard let self else { return }
            do {
                let j = try await self.meta.playInfo(self.id)
                if self.destroyed || Task.isCancelled { return }
                self.info = j
                if j.duration > 0 { self.totalDuration = j.duration }
                self.duration = self.totalDuration
                self.audioIndex = Self.preferredAudioIdx(j.probe, j.preferredAudioIndex)
                let sk = self.prefs.skip(for: self.id)
                self.skipIntro = sk.intro; self.skipOutro = sk.outro
                self.subs.restore()
                self.applySubtitleMode()
                if !j.iso && (self.effectiveDuration() <= 0 || j.probe == nil || j.probePending) {
                    self.pollGen += 1
                    self.pollInfo(tries: 0, gen: self.pollGen)
                }
                self.begin(j)
            } catch let e as ApiError {
                if Task.isCancelled || self.destroyed { return }
                self.fatal(message: "获取播放信息失败：\(e.message)", at: 0, directFailed: false)
            } catch {
                if Task.isCancelled || self.destroyed { return }
                self.fatal(message: "获取播放信息失败：\(error.localizedDescription)", at: 0, directFailed: false)
            }
        }
    }

    private func pollInfoIfNeeded() {
        guard started, effectiveDuration() <= 0 || info?.probe == nil else { return }
        pollGen += 1
        pollInfo(tries: 0, gen: pollGen)
    }

    private func pollInfo(tries: Int, gen: Int) {
        if destroyed || gen != pollGen || tries > 40 { return }
        if info != nil && effectiveDuration() > 0 && info?.probe != nil { return }
        let delay: Double = tries < 8 ? 1.3 : 3.0
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            guard let self, !self.destroyed, gen == self.pollGen else { return }
            if self.info != nil && self.effectiveDuration() > 0 && self.info?.probe != nil { return }
            do {
                let j = try await self.meta.playInfo(self.id)
                if self.destroyed || gen != self.pollGen { return }
                if j.duration > 0 || j.probe != nil {
                    self.applyProbeInfo(j)
                    if self.info?.probe != nil { return }
                }
            } catch { }
            self.pollInfo(tries: tries + 1, gen: gen)
        }
    }

    private func applyProbeInfo(_ j: PlayInfo) {
        var merged = j
        if merged.probe == nil { merged.probe = info?.probe }
        info = merged
        if j.duration > 0 { totalDuration = j.duration; duration = totalDuration }
        if !audioTouched { audioIndex = Self.preferredAudioIdx(merged.probe, merged.preferredAudioIndex) }
    }

    private func begin(_ j: PlayInfo) {
        if j.iso && !j.isoDirect {
            startISOFlow(j)
            return
        }
        var start = 0
        let dur = effectiveDuration()
        if j.position > 20 && (dur <= 0 || j.position < dur - 30) { start = Int(j.position) }
        if start > 0 {
            if !resumeNoticeShown {
                resumeNoticeShown = true
                resumeNotice = "已续播至 \(Fmt.fmtTime(Double(start)))"
                showToast(resumeNotice)
            }
        }
        startPlayback(at: start)
    }

    // MARK: - Sources

    private func playURL(_ urlString: String, startAt: Int) {
        guard !destroyed, let url = URL(string: urlString) else { return }
        mediaGeneration += 1
        playStartedAt = Date()
        expectedMediaURL = urlString
        hasRendered = false
        appliedSubKey = ""
        let media = VLCMedia(url: url)
        media.addOption(":http-user-agent=\(Fmt.userAgent)")
        let caching = streamKind == "iso" ? 6000 : streamKind == "direct" ? 2500 : streamKind == "stream" ? 1800 : 3500
        media.addOption(":network-caching=\(caching)")
        media.addOption(":http-reconnect=true")
        // Pass resume offset directly to demuxer so VLC seeks via native Range at open time.
        if startAt > 0 {
            media.addOption(":start-time=\(startAt)")
        }
        if let host = URL(string: api.server)?.host, !host.isEmpty {
            let cookieVal = api.sessionCookieValue()
            if !cookieVal.isEmpty {
                _ = media.storeCookie("ms_session=\(cookieVal)", forHost: host, path: "/")
            }
        }
        player.media = media
        player.rate = Float(rate)
        pendingSeekMs = nil
        player.play()
        applySubtitleMode(force: false)
    }

    /// Fetches the 302 Location from our server's /direct endpoint without downloading
    /// video bytes. Server signs downurl with the exact UA we send here, and VLC will
    /// use the same UA for the CDN stream, satisfying 115's strict UA check.
    private func resolveDirectTarget(serverURL: String) async throws -> String {
        guard let url = URL(string: serverURL) else {
            throw ApiError(message: "服务器地址无效", code: 0)
        }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 12
        cfg.waitsForConnectivity = false
        cfg.httpCookieStorage = nil
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        let session = URLSession(configuration: cfg, delegate: RedirectBlocker(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }

        var req = URLRequest(url: url, timeoutInterval: 12)
        req.httpMethod = "GET"
        req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("video/*,*/*;q=0.8", forHTTPHeaderField: "Accept")
        let cookie = api.cookieHeader()
        if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }

        let (data, resp): (Data, URLResponse)
        do {
            (data, resp) = try await session.data(for: req)
        } catch {
            throw ApiError(message: "连接服务器获取 302 跳转失败：\(error.localizedDescription)", code: 0)
        }
        guard let http = resp as? HTTPURLResponse else {
            throw ApiError(message: "服务器响应异常", code: 0)
        }
        if (300..<400).contains(http.statusCode), let loc = http.value(forHTTPHeaderField: "Location"), !loc.isEmpty {
            if loc.hasPrefix("/"), let resolved = URL(string: loc, relativeTo: url)?.absoluteURL {
                return resolved.absoluteString
            }
            return loc
        }
        if (200..<300).contains(http.statusCode) {
            return serverURL
        }
        var msg = "获取 115 302 直链失败 (HTTP \(http.statusCode))"
        if let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            if let e = obj["error"] as? String, !e.isEmpty { msg = e }
            else if let m = obj["message"] as? String, !m.isEmpty { msg = m }
        }
        throw ApiError(message: msg, code: http.statusCode)
    }

    private var pendingSeekMs: Int32? = nil

    private func tryISO(at: Int) {
        guard let local = LocalProxy.shared.isoLocalURL(id: id) else {
            fatal(message: "无法启动本机 ISO 直读通道", at: at, directFailed: true)
            return
        }
        manualServer = false
        sourceGen += 1
        directResolveTask?.cancel()
        player.stop()
        streamKind = "iso"
        streamMode = ""
        seekBase = 0
        pendingResume = Double(at)
        lastPos = Double(at)
        position = Double(at)
        hasRendered = false
        stateLabel = "ISO 原画 · 115 CDN 直读"
        setBuffer(true, "正在读取 ISO 主影片…", "视频由 115 CDN 直发本设备，不经过 NAS 转发或转码", true)
        armWatchdog(seconds: 35)
        playURL(local, startAt: at)
        emitTime()
    }

    private func tryDirect(at: Int, fresh: Bool) {
        manualServer = false
        streamKind = "direct"
        streamMode = ""
        seekBase = 0
        pendingResume = Double(at)
        lastPos = Double(at)
        position = Double(at)
        hasRendered = false
        stateLabel = "115 CDN 302 直连"
        setBuffer(true, "正在 302 跳转 115 直链…", "视频流由 115 CDN 直发本设备，不经过服务器中转", true)
        armWatchdog(seconds: 25)

        sourceGen += 1
        let gen = sourceGen
        directResolveTask?.cancel()
        player.stop()
        let serverURL = meta.directUrl(id: id, fresh: fresh)
        directResolveTask = Task { [weak self] in
            guard let self else { return }
            do {
                let target = try await self.resolveDirectTarget(serverURL: serverURL)
                guard !self.destroyed, !Task.isCancelled, gen == self.sourceGen, self.streamKind == "direct" else { return }
                self.playURL(target, startAt: at)
                self.emitTime()
            } catch let e as ApiError {
                guard !self.destroyed, !Task.isCancelled, gen == self.sourceGen else { return }
                if e.code > 0 {
                    // Server rejected (e.g. 403 permission / 502 115 sign failure): report reason directly.
                    self.fatal(message: e.message, at: at, directFailed: true)
                } else {
                    self.onPlaybackError(reason: "timeout", detail: e.message)
                }
            } catch {
                guard !self.destroyed, !Task.isCancelled, gen == self.sourceGen else { return }
                self.onPlaybackError(reason: "timeout", detail: error.localizedDescription)
            }
        }
    }

    private func tryProxy(at: Int) {
        guard info?.canRelay == true else {
            showToast("当前账号未开通 NAS 纯转发权限，不能使用服务器转发")
            return
        }
        sourceGen += 1
        directResolveTask?.cancel()
        streamKind = "proxy"
        streamMode = ""
        seekBase = 0
        pendingResume = Double(at)
        lastPos = Double(at)
        position = Double(at)
        stateLabel = "服务器转发"
        setBuffer(true, "正在切换服务器转发…", "不转码，仅转发原始数据", true)
        armWatchdog(seconds: 15)
        playURL(meta.proxyUrl(id: id), startAt: at)
        emitTime()
    }

    private func startStreamWithMode(_ mode: String, startAt: Int) {
        guard let j = info else { return }
        guard j.canRelay else {
            showToast("当前账号未开通 NAS 纯转发权限，不能使用转封装 / 转码")
            return
        }
        manualServer = true
        sourceGen += 1
        directResolveTask?.cancel()
        let at = max(0, startAt)
        clearWatchdog()
        streamMode = mode
        streamKind = "stream"
        seekBase = at
        pendingResume = 0
        lastPos = Double(at)
        position = Double(at)
        pendingSeekMs = 0

        let tone = j.toneMap
        let encName = encOverride == "software" ? "x264 软件编码" : (Fmt.nonEmpty(j.encoderLabel?.isEmpty == false ? j.encoderLabel : nil, Fmt.nonEmpty(j.encoder, "ffmpeg")))
        let isRemux = mode == "remux"
        let isColorFix = tone && colorFix && !isRemux
        let hdr = Fmt.nonEmpty(j.hdr, "HDR")
        let label = isRemux ? (tone ? "\(hdr) 原画直通" : "无损转封装")
            : isColorFix ? "\(hdr) 转码正色"
            : tone ? "\(hdr) 色调映射"
            : encOverride == "software" ? "软件转码兜底" : "硬件转码兜底"
        stateLabel = label

        let title = (isRemux ? (tone ? "原画直通 · 无损转封装…" : "正在无损转封装…")
            : isColorFix ? "转码正色 · 色调映射处理中…"
            : tone ? "HDR 色调映射处理中…" : "转码兜底起播中…") + (at > 0 ? " · " + Fmt.fmtTime(Double(at)) : "")
        let desc = isRemux ? (tone ? "仅换封装不重新编码，秒开可拖进度" : "仅转换封装格式，秒开无损")
            : tone ? "将 \(hdr) 转换为标准 BT.709 SDR 色彩\(isColorFix ? "（修正直通偏色）" : "")"
            : "由 \(encName) 加速"
        setBuffer(true, title, desc, true)

        let path = meta.streamUrl(id: id, t: at, quality: quality, mode: mode, audioIndex: audioIndex, enc: encOverride)
        playURL(path, startAt: 0)
        ensureDuration()
        emitTime()
    }

    func startPlayback(at startAt: Int) {
        guard let j = info else { return }
        let at = max(0, startAt)
        started = true
        manualServer = false
        directRetried = false
        silentRecoveries = 0
        introChecked = false
        outroFired = false
        clearFatal()
        let relay = j.canRelay
        if relay && !j.iso && encOverride.isEmpty && j.playMode == "relay" {
            tryProxy(at: at)
            return
        }
        if relay && colorFix && j.toneMap {
            startStreamWithMode("transcode", startAt: at)
            return
        }
        if j.iso && encOverride.isEmpty && j.canDirect, let plan = j.isoPlanUrl, !plan.isEmpty {
            tryISO(at: at)
            return
        }
        if !j.iso && encOverride.isEmpty && (j.canDirect || j.directUrl != nil) {
            tryDirect(at: at, fresh: false)
            return
        }
        if !relay {
            fatal(message: "当前账号未开通 NAS 纯转发（转封装 / 转码）权限，无法播放该文件。请联系管理员开通权限。", at: at, directFailed: false)
            return
        }
        let mode = (j.mode.isEmpty || j.mode == "direct") ? "remux" : j.mode
        startStreamWithMode(mode, startAt: at)
    }

    func retryProxy() {
        clearFatal()
        clearWatchdog()
        silentRecoveries = 0
        tryProxy(at: max(0, Int(displayTime())))
    }

    func restartCurrent(at: Int? = nil) {
        encOverride = ""
        introChecked = false
        outroFired = false
        clearFatal()
        startPlayback(at: at ?? Int(displayTime()))
    }

    // MARK: - Error recovery chain (mirrors Android onPlaybackError)

    private func onPlaybackError(reason: String, detail: String = "", hadRendered: Bool = false) {
        clearWatchdog()
        guard let j = info, !destroyed, !fatal else { return }

        // If video already played and dropped later (transient CDN reset), silently resume
        // from the actual current position without flashing scary 302 toasts/popups.
        if hadRendered && (streamKind == "direct" || streamKind == "iso") && !manualServer && silentRecoveries < 2 {
            silentRecoveries += 1
            let resumePos = max(0, Int(floor(max(lastPos, position))))
            if streamKind == "iso" { tryISO(at: resumePos) } else { tryDirect(at: resumePos, fresh: true) }
            return
        }

        let fallbackAt = max(0, Int(floor(
            streamKind == "direct" || streamKind == "proxy" || streamKind == "iso"
                ? (lastPos > 0 ? lastPos : (pendingResume > 0 ? pendingResume : Double(seekBase)))
                : Double(seekBase)
        )))

        if j.toneMap && streamKind == "stream" {
            if streamMode != "transcode" {
                showToast("设备无法解码原画，自动切换 GPU 色调映射转码")
                startStreamWithMode("transcode", startAt: seekBase)
                return
            }
            if encOverride.isEmpty && j.encoder != "software" {
                showToast("HDR 色调映射硬件编码不可用，切换软件编码重试")
                encOverride = "software"
                startStreamWithMode("transcode", startAt: seekBase)
                return
            }
        }

        let relayOK = j.canRelay
        if streamKind == "iso" {
            if !directRetried {
                directRetried = true
                tryISO(at: fallbackAt)
                return
            }
            var message = reason == "decoder" ? "ISO 主影片已直达本设备，但 VLC 暂不支持该光盘封装或编码。" : "115 ISO Range 读取失败或连接超时。"
            if !detail.isEmpty { message += "（\(detail)）" }
            message += relayOK ? " 未自动启动 NAS 转码；可手动选择服务器转码兜底。" : " 请检查 302 播放权限与设备解码能力。"
            fatal(message: message, at: fallbackAt, directFailed: true)
            return
        }
        if streamKind == "direct" {
            if !directRetried {
                directRetried = true
                showToast("302 直链首次连接未成功，正在刷新签名重试（不经服务器中转）")
                tryDirect(at: fallbackAt, fresh: true)
                return
            }
            if j.autoFallback && relayOK {
                showToast("302 直连失败，按设置回退到服务器转封装 / 转码（将占用 NAS 上行带宽）")
                startStreamWithMode(colorFix && j.toneMap ? "transcode" : "remux", startAt: fallbackAt)
                return
            }
            var why: String
            if reason == "timeout" { why = "连接 115 直链超时。" }
            else if reason == "decoder" { why = "115 302 直链已返回，但当前编码/封装暂未能解码。" }
            else { why = "115 302 直链请求失败或被 CDN 拒绝。" }
            if !detail.isEmpty { why += "（\(detail)）" }
            let tail = relayOK
                ? " 已停止自动服务器中转/转码，NAS 不会因此产生上行视频流量。可手动使用服务器转封装 / 转码播放。"
                : " 当前账号未开通 NAS 纯转发权限，请联系管理员开通或更换片源。"
            fatal(message: why + tail, at: fallbackAt, directFailed: true)
            return
        }
        if streamKind == "proxy" {
            if !relayOK {
                fatal(message: "当前账号未开通 NAS 纯转发权限，服务器转发不可用。", at: fallbackAt, directFailed: false)
                return
            }
            showToast("服务器转发仍不可用，切换为无损转封装")
            startStreamWithMode(colorFix && j.toneMap ? "transcode" : "remux", startAt: fallbackAt)
            return
        }
        if streamKind == "stream" && streamMode == "remux" {
            showToast("无损转封装无法解码，自动启用转码兜底")
            startStreamWithMode("transcode", startAt: seekBase)
            return
        }
        if streamKind == "stream" && streamMode == "transcode" && encOverride.isEmpty && j.encoder != "software" {
            showToast("硬件转码不可用，切换软件编码重试")
            encOverride = "software"
            startStreamWithMode("transcode", startAt: seekBase)
            return
        }
        var msg = encOverride == "software"
            ? "转码失败：请确认服务端 ffmpeg 支持 libx264，或查看服务端日志。"
            : "播放失败：可能是硬件编码器不可用、115 直链过期或 ffmpeg 未安装。"
        if !detail.isEmpty { msg += "（\(detail)）" }
        fatal(message: msg, at: fallbackAt, directFailed: false)
    }

    private func fatal(message: String, at: Int, directFailed: Bool) {
        fatal = true
        fatalMessage = message
        fatalAt = max(0, at)
        fatalDirectFailed = directFailed
        clearWatchdog()
        setBuffer(false, "", "", false)
        player.pause()
    }

    private func clearFatal() {
        if !fatal { return }
        fatal = false
        fatalMessage = ""
    }

    private func armWatchdog(seconds: Double) {
        clearWatchdog()
        let srcGen = sourceGen
        watchdogTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard let self, !Task.isCancelled, !self.destroyed, srcGen == self.sourceGen else { return }
            if self.player.isPlaying || self.player.state.rawValue == 5 {
                self.hasRendered = true
                self.setBuffer(false, "", "", false)
                return
            }
            if !self.hasRendered {
                self.lastErrorHandledGen = self.mediaGeneration
                self.onPlaybackError(reason: "timeout")
            }
        }
    }

    private func clearWatchdog() {
        watchdogTask?.cancel()
        watchdogTask = nil
    }

    private func setBuffer(_ show: Bool, _ title: String, _ desc: String, _ blocking: Bool) {
        showBuffer = show
        bufferTitle = title
        bufferDesc = desc
        bufferBlocking = blocking
    }

    // MARK: - Controls

    func displayTime() -> Double {
        if streamKind.isEmpty { return lastPos }
        let t = Double(player.time.value?.int64Value ?? 0) / 1000.0
        if streamKind == "stream" { return Double(seekBase) + max(0, t) }
        // Before direct/proxy segment starts at a resume offset, prefer lastPos until clock advances.
        if t <= 0 && pendingResume > 0 && !hasRendered { return pendingResume }
        return max(0, t)
    }

    private func effectiveDuration() -> Double {
        var d = totalDuration
        if d <= 0, let info = info { d = info.duration }
        if d <= 0 && streamKind != "stream", let len = player.media?.length, let v = len.value?.int64Value, v > 0 {
            d = Double(v) / 1000.0
        }
        return d > 0 ? d : 0
    }

    func seekTo(_ sec: Double) {
        guard info != nil, !destroyed else { return }
        if effectiveDuration() <= 0 { pollInfoIfNeeded() }
        let target = max(0, min(sec, effectiveDuration() > 0 ? effectiveDuration() : Double.greatestFiniteMagnitude))
        if streamKind == "direct" || streamKind == "proxy" || streamKind == "iso" {
            player.time = VLCTime(int: Int32(target * 1000))
            pendingSeekMs = nil
            if !player.isPlaying { player.play() }
            lastPos = target
            position = target
            return
        }
        if streamKind.isEmpty {
            startPlayback(at: Int(target))
            return
        }
        if abs(target - displayTime()) < 2 {
            if !player.isPlaying { player.play() }
            return
        }
        setBuffer(true, "正在定位到 \(Fmt.fmtTime(target))",
                  streamMode == "transcode" ? "从该时间点重新定位片源并起播…" : "从该时间点无损转封装并起播…", true)
        startStreamWithMode(streamMode.isEmpty ? "remux" : streamMode, startAt: Int(target))
    }

    func seekBy(_ delta: Double) {
        seekTo(displayTime() + delta)
    }

    func toggle() {
        if streamKind.isEmpty { startPlayback(at: Int(displayTime())); return }
        if player.state.rawValue == 3 { seekTo(0); return }
        if player.isPlaying { player.pause() } else { player.play() }
    }

    func play() { player.play() }
    func pause() { player.pause() }

    func retry(software: Bool) {
        guard info != nil else { return }
        encOverride = software ? "software" : ""
        let at = max(0, Int(floor(displayTime())))
        clearFatal()
        if software {
            if info?.canRelay == true { startStreamWithMode("transcode", startAt: at) }
            else { showToast("当前账号未开通 NAS 纯转发权限，无法转码") }
        } else {
            startPlayback(at: at)
        }
    }

    func retryDirect() {
        guard info != nil else { return }
        encOverride = ""
        directRetried = false
        silentRecoveries = 0
        clearFatal()
        let at = max(0, Int(floor(displayTime())))
        if info?.iso == true && info?.isoPlanUrl?.isEmpty == false { tryISO(at: at) }
        else { tryDirect(at: at, fresh: true) }
    }

    func startServerFallback(at: Double? = nil, transcode: Bool = false) {
        guard let j = info else { return }
        if !j.canRelay {
            showToast("当前账号未开通 NAS 纯转发权限")
            return
        }
        manualServer = true
        clearFatal()
        let pos = max(0, Int(floor(at ?? displayTime())))
        startStreamWithMode(transcode || (colorFix && j.toneMap) ? "transcode" : "remux", startAt: pos)
    }

    func setRate(_ r: Double) {
        rate = min(4, max(0.25, r))
        prefs.rate = rate
        player.rate = Float(rate)
    }

    func setQuality(_ q: String) {
        guard PlayerPrefs.qualities.contains(q), q != quality else { return }
        quality = q
        prefs.quality = q
        let at = max(0, Int(floor(displayTime())))
        showToast("画质已切换为 \(Fmt.qualityLabel(q))，从 \(Fmt.fmtTime(Double(at))) 继续")
        ensureDuration()
        emitTime()
        guard started, info != nil else { return }
        introChecked = true
        if manualServer && streamKind == "stream" {
            startStreamWithMode(streamMode.isEmpty ? "remux" : streamMode, startAt: at)
        } else {
            startPlayback(at: at)
        }
    }

    func setColorFix(_ v: Bool) {
        guard v != colorFix else { return }
        colorFix = v
        prefs.colorFix = v
        guard let j = info else { return }
        if j.toneMap {
            showToast(v ? "已开启转码正色：\(Fmt.nonEmpty(j.hdr, "HDR")) 色调映射为 SDR BT.709" : "已切回原画直通（不重新编码）")
        }
        guard started else { return }
        introChecked = true
        let at = max(0, Int(floor(displayTime())))
        if v && j.toneMap { startStreamWithMode("transcode", startAt: at) } else { startPlayback(at: at) }
    }

    func setAudio(_ idx: Int) {
        guard let j = info else { return }
        let auds = j.probe?.audios ?? []
        var target = max(0, idx)
        if target == audioIndex { return }
        if !auds.isEmpty && target >= auds.count { target = 0 }
        audioTouched = true
        audioIndex = target
        guard started else { return }
        let at = max(0, Int(floor(displayTime())))
        introChecked = true
        let mode: String
        if colorFix && j.toneMap { mode = "transcode" }
        else if streamKind == "stream" { mode = streamMode == "transcode" ? "transcode" : "remux" }
        else { mode = (j.mode.isEmpty || j.mode == "direct") ? "remux" : j.mode }
        startStreamWithMode(mode, startAt: at)
        if target < auds.count {
            let a = auds[target]
            let lang = a.language ?? "", title = a.title ?? ""
            let label = (lang + (!title.isEmpty ? (!lang.isEmpty ? " · " : "") + title : "")).trimmingCharacters(in: .whitespaces)
            if !label.isEmpty { showToast("已切换音轨：\(label)") }
        }
    }

    func restartFromBeginning() {
        encOverride = ""
        introChecked = true
        outroFired = false
        clearFatal()
        if streamKind == "stream" { startStreamWithMode(streamMode.isEmpty ? "remux" : streamMode, startAt: 0) }
        else if streamKind.isEmpty { startPlayback(at: 0) }
        else { seekTo(0) }
    }

    func playNextNow() {
        nextEpisodePrompt = nil
        if let next = nextEpisode() { onEndedPlayNext?(next.id) }
    }

    func setSkip(intro: Int, outro: Int) {
        skipIntro = max(0, intro)
        skipOutro = max(0, outro)
        prefs.saveSkip(id: id, intro: skipIntro, outro: skipOutro)
        introChecked = false
        outroFired = false
    }

    func setVolume(_ v: Float) {
        let vv = min(1, max(0, v))
        player.audio?.volume = Int32((vv * 100).rounded())
        volumePersistTask?.cancel()
        volumePersistTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard let self, !Task.isCancelled, !self.destroyed else { return }
            self.prefs.volume = vv
        }
    }

    func currentVolume() -> Float { prefs.volume }

    func setZoom(_ z: CGFloat) {
        let value = min(3, max(1, z))
        zoomPersistTask?.cancel()
        zoomPersistTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard let self, !Task.isCancelled, !self.destroyed else { return }
            self.prefs.zoom = value
        }
    }

    func setDolbyPassthrough(_ on: Bool) {
        player.audio?.passthrough = on
        prefsAutoDolby(on)
    }
    private func prefsAutoDolby(_ on: Bool) {
        defaultsDolby = on
    }
    private var defaultsDolby: Bool = false

    // MARK: - URLs / external

    func directExternalURL(fresh: Bool = false) -> String {
        guard let j = info else { return "" }
        let u = Fmt.nonEmpty(j.externalDirectUrl, api.resolve(Fmt.nonEmpty(j.directUrl, "/api/play/\(MetaAPI.enc(id))/direct")))
        if fresh { return u + (u.contains("?") ? "&" : "?") + "fresh=1" }
        return u
    }

    func playUrl() -> String {
        guard let j = info else { return "" }
        if streamKind == "direct" { return directExternalURL(fresh: false) }
        if streamKind == "proxy", let pu = j.proxyUrl { return api.resolve(pu) }
        let base = api.resolve(Fmt.nonEmpty(j.streamUrl, "/api/play/\(MetaAPI.enc(id))/stream"))
        var s = base + (base.contains("?") ? "&" : "?") + "t=\(max(0, seekBase))&q=\(quality)&mode=\(streamMode.isEmpty ? "remux" : streamMode)&aidx=\(audioIndex)"
        if !encOverride.isEmpty { s += "&enc=\(encOverride)" }
        return s
    }

    func nextEpisode() -> EpisodeItem? {
        guard let j = info, let nid = j.nextId, !nid.isEmpty else { return nil }
        return (j.episodes ?? []).first { $0.id == nid }
    }

    // MARK: - Subtitles

    private func applySubtitleMode(force: Bool = false) {
        let embeddedCount = embeddedSubs.count
        subs.setEmbeddedValidCount(embeddedCount)
        if subs.useEmbeddedTrack && !embeddedSubs.isEmpty {
            let idx = min(embeddedSubs.count - 1, max(0, subs.embeddedIndex))
            let vlcId = embeddedSubs[idx].vlcId
            let key = "e\(vlcId)"
            if force || key != appliedSubKey {
                player.currentVideoSubTitleIndex = vlcId
                appliedSubKey = key
            }
        } else {
            let key = "off"
            if force || key != appliedSubKey {
                player.currentVideoSubTitleIndex = -1
                appliedSubKey = key
            }
        }
    }

    private func refreshEmbeddedTracks() {
        let idxArr = (player.videoSubTitlesIndexes as? [NSNumber]) ?? []
        let names = (player.videoSubTitlesNames as? [String]) ?? []
        var list: [EmbeddedSubTrack] = []
        for (i, n) in idxArr.enumerated() {
            let val = n.int32Value
            if val == -1 { continue }
            let label = i < names.count && !names[i].isEmpty ? names[i] : "字幕 \(list.count + 1)"
            list.append(EmbeddedSubTrack(vlcId: val, label: label))
        }
        embeddedSubs = list
        applySubtitleMode()
    }

    private func refreshSubtitleText() {
        let text = subs.textAt(displayTime()) ?? ""
        if text != lastSubText {
            lastSubText = text
            subtitleText = text
        }
    }

    func subDownload(fileId: Int64, label: String) {
        Task { [weak self] in
            guard let self else { return }
            do {
                let res = try await self.meta.subDownload(fileId: fileId)
                try self.subs.applyBase64(res.data, name: res.fileName, labelText: label.isEmpty ? res.fileName : label)
                self.showToast("字幕已加载")
            } catch let e as ApiError {
                self.showToast("字幕下载失败：\(e.message)")
            } catch {
                self.showToast("字幕下载失败")
            }
        }
    }

    func subFetchUrl(url: String) {
        Task { [weak self] in
            guard let self else { return }
            do {
                let res = try await self.meta.subFetchUrl(url: url)
                try self.subs.applyBase64(res.data, name: res.fileName, labelText: res.fileName)
                self.showToast("字幕链接已加载")
            } catch let e as ApiError {
                self.showToast("字幕加载失败：\(e.message)")
            } catch {
                self.showToast("字幕加载失败")
            }
        }
    }

    func subImportFile(url: URL) {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        do {
            let data = try Data(contentsOf: url)
            try subs.applyRaw(bytes: data, name: url.lastPathComponent, labelText: url.lastPathComponent)
            showToast("本地字幕已导入")
        } catch let e as ApiError {
            showToast(e.message)
        } catch {
            showToast("无法读取字幕文件：\(error.localizedDescription)")
        }
    }

    // MARK: - Progress / ISO

    func saveProgress(force: Bool = false) {
        guard let j = info, !(destroyed && !force) else { return }
        let pos = floor(displayTime())
        let dur = floor(effectiveDuration())
        if pos < 1 { return }
        Task.detached { [meta] in
            try? await meta.saveProgress(id: j.id, pos: pos, duration: dur)
        }
    }

    private func startISOFlow(_ j: PlayInfo) {
        isoWaiting = true
        started = true
        clearFatal()
        isoState = j.isoState ?? IsoState()
        setBuffer(true, "ISO 光盘镜像准备中…", "服务器正在按需读取镜像内主视频流或缓存到本地，完成后自动起播", true)
        let triggerUrl = meta.streamUrl(id: id, t: 0, quality: quality, mode: "transcode", audioIndex: audioIndex, enc: encOverride)
        Task.detached { [api] in
            // Trigger server ISO preparation (cancelled shortly after receiving response headers)
            var req = URLRequest(url: URL(string: triggerUrl)!, timeoutInterval: 20)
            req.setValue(Fmt.userAgent, forHTTPHeaderField: "User-Agent")
            let cookie = api.cookieHeader()
            if !cookie.isEmpty { req.setValue(cookie, forHTTPHeaderField: "Cookie") }
            let cfg = URLSessionConfiguration.ephemeral
            let s = URLSession(configuration: cfg)
            let task = s.dataTask(with: req) { _, _, _ in }
            task.resume()
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            task.cancel()
        }

        isoPollGen += 1
        pollIso(gen: isoPollGen)
    }

    private func pollIso(gen: Int) {
        if destroyed || gen != isoPollGen || !isoWaiting { return }
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_300_000_000)
            guard let self, !self.destroyed, gen == self.isoPollGen, self.isoWaiting else { return }
            do {
                let j = try await self.meta.playInfo(self.id)
                if self.destroyed || gen != self.isoPollGen || !self.isoWaiting { return }
                if let st = j.isoState { self.isoState = st }
                let ready = j.isoDirect || (j.isoState?.cached ?? false)
                if ready {
                    self.isoWaiting = false
                    self.info = j
                    if j.duration > 0 { self.totalDuration = j.duration; self.duration = j.duration }
                    if j.probe != nil && !self.audioTouched {
                        self.audioIndex = Self.preferredAudioIdx(j.probe, j.preferredAudioIndex)
                    }
                    self.setBuffer(false, "", "", false)
                    self.startPlayback(at: 0)
                } else {
                    self.pollIso(gen: gen)
                }
            } catch {
                self.pollIso(gen: gen)
            }
        }
    }

    // MARK: - Ticker & lifecycle

    private func emitTime() {
        let nextPosition = displayTime()
        let nextDuration = effectiveDuration()
        let nextPlaying = player.isPlaying
        if abs(position - nextPosition) >= 0.025 || nextPosition == 0 && position != 0 { position = nextPosition }
        if duration != nextDuration { duration = nextDuration }
        if isPlaying != nextPlaying { isPlaying = nextPlaying }
    }

    private func ensureDuration() {
        if effectiveDuration() <= 0 { pollInfoIfNeeded() }
    }

    private func showToast(_ s: String) { AppState.shared.showToast(s) }

    private func tick() {
        if destroyed { return }
        // Fallback based on live player state, independent of delegate delivery:
        // once Playing, dismiss startup/buffer overlay and disarm startup watchdog.
        if player.state.rawValue == 5 || player.isPlaying {
            if !hasRendered { hasRendered = true }
            clearWatchdog()
            if showBuffer && !fatal && !isoWaiting {
                setBuffer(false, "", "", false)
            }
        }
        // Once clock starts advancing, initial resume offset is consumed.
        if player.state.rawValue == 5, let t = player.time.value?.int64Value, t > 1000 {
            pendingResume = 0
            pendingSeekMs = nil
        }
        let pos = displayTime()
        let dur = effectiveDuration()
        let ended = player.state.rawValue == 3
        emitTime()
        refreshSubtitleText()

        if videoWidth == 0 || Int(player.videoSize.width) != videoWidth || Int(player.videoSize.height) != videoHeight {
            if player.videoSize.width > 0 && player.videoSize.height > 0 {
                videoWidth = Int(player.videoSize.width)
                videoHeight = Int(player.videoSize.height)
            }
        }
        refreshEmbeddedTracksIfNeeded()

        if !started || dur <= 0 || ended {
            lastPos = pos
            return
        }
        lastPos = pos
        if !introChecked && pos > 0.8 {
            introChecked = true
            if skipIntro > 0 && pos < Double(skipIntro) - 0.8 {
                showToast("已跳过片头至 \(Fmt.fmtTime(Double(skipIntro)))")
                seekTo(Double(skipIntro))
                return
            }
        }
        if skipOutro > 0 && !outroFired && pos >= dur - Double(skipOutro) {
            outroFired = true
            let next = nextEpisode()
            if let next, prefs.autoNext {
                player.pause()
                onEndedPlayNext?(next.id)
            } else if streamKind == "direct" || streamKind == "proxy" || streamKind == "iso" {
                player.time = VLCTime(int: Int32(max(0, dur - 0.4) * 1000))
            }
        }
        if player.isPlaying {
            progressTicks += 1
            if progressTicks % 10 == 0 { saveProgress() }
        }
    }

    private var lastTrackCount = -1
    private func refreshEmbeddedTracksIfNeeded() {
        let cnt = player.videoSubTitlesIndexes.count
        if cnt != lastTrackCount {
            lastTrackCount = cnt
            refreshEmbeddedTracks()
        }
    }

    private func onEndedInternal() {
        saveProgress()
        let next = nextEpisode()
        if let next, prefs.autoNext {
            // Auto-advance with short countdown like Android
            nextEpisodePrompt = next
            nextCountdownLeft = max(0, prefs.nextCountdown)
            if nextCountdownLeft <= 0 {
                onEndedPlayNext?(next.id)
            } else {
                Task { [weak self] in
                    while let self, self.nextEpisodePrompt != nil, self.nextCountdownLeft > 0 {
                        try? await Task.sleep(nanoseconds: 1_000_000_000)
                        if Task.isCancelled || self.nextEpisodePrompt == nil { return }
                        self.nextCountdownLeft -= 1
                        if self.nextCountdownLeft == 0 {
                            self.nextEpisodePrompt = nil
                            self.onEndedPlayNext?(next.id)
                            return
                        }
                    }
                }
            }
        }
    }

    func destroy() {
        if destroyed { return }
        saveProgress(force: true)
        destroyed = true
        pollGen += 1
        isoPollGen += 1
        loadTask?.cancel()
        clearWatchdog()
        timer?.invalidate()
        timer = nil
        volumePersistTask?.cancel()
        zoomPersistTask?.cancel()
        if let b = backgroundObserver { NotificationCenter.default.removeObserver(b) }
        if let f = foregroundObserver { NotificationCenter.default.removeObserver(f) }

        let isIso = info?.iso == true && info?.isoDirect == false
        let currentId = id
        Task.detached { [meta] in
            if isIso { try? await meta.isoCancel(currentId) }
        }

        sourceGen += 1
        directResolveTask?.cancel()
        loadTask?.cancel()
        player.delegate = nil
        player.stop()
        player.drawable = nil
        if streamKind == "iso" { LocalProxy.shared.closeISO(id: id) }
    }
}

extension PlayerController {
    @objc nonisolated func mediaPlayerStateChanged(_ aNotification: Notification) {
        Task { @MainActor [weak self] in
            guard let self, !self.destroyed else { return }
            switch self.player.state.rawValue {
            case 5:
                self.clearWatchdog()
                if !self.hasRendered {
                    let elapsed = Int(Date().timeIntervalSince(self.playStartedAt) * 1000)
                    NSLog("[Player] firstPlaying=%dms kind=%@ item=%@", elapsed, self.streamKind, self.id)
                }
                self.hasRendered = true
                self.setBuffer(false, "", "", false)
                if self.streamKind != "stream" {
                    let d = self.effectiveDuration()
                    if self.totalDuration <= 0 && d > 0 { self.totalDuration = d }
                }
                self.emitTime()
            case 2, 1:
                if self.started && self.hasRendered && !self.fatal && !self.isoWaiting {
                    self.setBuffer(true, "缓冲中…", self.bufferDescriptionText(), false)
                }
                self.emitTime()
            case 3:
                self.hasRendered = true
                self.clearWatchdog()
                self.setBuffer(false, "", "", false)
                self.emitTime()
                self.onEndedInternal()
            case 4:
                let wasRendered = self.hasRendered
                // Dedupe multiple Error notifications belonging to the same media load.
                // Also ignore early error callbacks that race with a freshly started media.
                guard self.mediaGeneration != self.lastErrorHandledGen,
                      self.started, !self.fatal, !self.streamKind.isEmpty,
                      Date().timeIntervalSince(self.playStartedAt) > 1.0 else {
                    self.emitTime()
                    return
                }
                self.lastErrorHandledGen = self.mediaGeneration
                self.hasRendered = false
                self.onPlaybackError(reason: "decoder", detail: "VLC 解码器报错", hadRendered: wasRendered)
                return
            case 6, 0:
                self.saveProgress()
                self.emitTime()
            default:
                self.emitTime()
            }
            self.refreshEmbeddedTracks()
        }
    }

    @objc nonisolated func mediaPlayerTimeChanged(_ aNotification: Notification) {
        Task { @MainActor [weak self] in
            guard let self, !self.destroyed else { return }
            self.emitTime()
            self.refreshSubtitleText()
        }
    }

    private func bufferDescriptionText() -> String {
        let j = info
        let tone = j?.toneMap ?? false
        let hdr = Fmt.nonEmpty(j?.hdr, "HDR")
        if streamKind == "iso" { return "正在从 115 CDN 预读 ISO 主影片，NAS 不参与视频传输或转码…" }
        if streamKind == "direct" { return tone ? "正在从 115 CDN 缓冲 \(hdr) 原画数据…" : "正在从 115 CDN 缓冲数据…" }
        if streamKind == "proxy" { return "服务器正在转发 115 数据流…" }
        if streamMode == "remux" { return tone ? "正在无损转封装 \(hdr) 原画并传输…" : "正在无损转封装并传输…" }
        return tone ? "正在将 \(hdr) 色调映射为 SDR BT.709 并传输…" : "服务器正在转换并传输数据流（转码兜底）…"
    }
}

private extension SubtitleController {
    func setEmbeddedValidCount(_ count: Int) {
        if mode == SubtitleController.modeEmbedded && (embeddedIndex < 0 || embeddedIndex >= count) {
            embeddedIndex = 0
        }
    }
}
