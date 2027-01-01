import SwiftUI
import UIKit
import UniformTypeIdentifiers
import Photos

enum OrientationHelper {
    static func setLandscape(_ landscape: Bool) {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let mask: UIInterfaceOrientationMask = landscape ? .landscape : (UIDevice.current.userInterfaceIdiom == .pad ? .all : .portrait)
        for s in scenes {
            s.requestGeometryUpdate(.iOS(interfaceOrientations: mask))
            for w in s.windows { w.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations() }
        }
    }
}

private enum PlayerSheetKind: Identifiable {
    case settings, episodes, subtitles, details
    var id: Int {
        switch self { case .settings: return 1; case .episodes: return 2; case .subtitles: return 3; case .details: return 4 }
    }
}

struct PlayerScreen: View {
    let itemId: String
    @ObservedObject var state: AppState
    @StateObject private var controller: PlayerController

    @State private var controlsVisible = true
    @State private var activeSheet: PlayerSheetKind?
    @State private var scrubValue: Double? = nil
    @State private var hideControlsTask: Task<Void, Never>?
    @State private var landscapeMode = false
    @State private var zoomValue: CGFloat = 1.0
    @State private var toastBanner: String?

    init(itemId: String, state: AppState) {
        self.itemId = itemId
        self.state = state
        _controller = StateObject(wrappedValue: PlayerController(id: itemId))
    }

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black.ignoresSafeArea()

                PlayerVideoSurface(
                    controller: controller,
                    onSingleTap: { toggleControls() },
                    onDoubleTapSeek: { delta in controller.seekBy(delta); flashSeek(delta) }
                )
                .scaleEffect(zoomValue)
                .clipped()
                .ignoresSafeArea()

                if !controller.subtitleText.isEmpty {
                    VStack {
                        Spacer()
                        Text(controller.subtitleText)
                            .font(.system(size: landscapeMode || geo.size.height < 500 ? 17 : 19, weight: .semibold))
                            .foregroundColor(.white)
                            .multilineTextAlignment(.center)
                            .shadow(color: .black, radius: 2, x: 0, y: 1)
                            .shadow(color: .black, radius: 4, x: 0, y: 2)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 7)
                            .background(Color.black.opacity(0.38))
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                            .padding(.bottom, controlsVisible ? (geo.size.height < 500 ? 92 : 128) : 40)
                            .padding(.horizontal, 20)
                    }
                    .allowsHitTesting(false)
                }

                if controller.showBuffer {
                    bufferOverlay
                }

                if controller.fatal {
                    fatalOverlay
                }

                if let next = controller.nextEpisodePrompt {
                    nextEpisodeOverlay(next)
                }

                if controlsVisible && !controller.fatal {
                    VStack {
                        topBar
                        Spacer()
                        bottomControls(compact: geo.size.height < 520)
                    }
                    .transition(.opacity)
                }

                if let msg = state.toastText {
                    VStack {
                        Spacer()
                        Text(msg).font(.system(size: 13.5, weight: .medium)).foregroundColor(.white)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 16).padding(.vertical, 10)
                            .background(Color.black.opacity(0.85)).clipShape(Capsule())
                            .padding(.bottom, controlsVisible ? 170 : 56).padding(.horizontal, 24)
                    }
                    .allowsHitTesting(false)
                    .transition(.opacity)
                }

                if let banner = toastBanner {
                    VStack {
                        Spacer().frame(height: 74)
                        Text(banner).font(.system(size: 13, weight: .medium)).foregroundColor(.white)
                            .padding(.horizontal, 14).padding(.vertical, 8)
                            .background(Color.black.opacity(0.75)).clipShape(Capsule())
                        Spacer()
                    }
                    .allowsHitTesting(false)
                }
            }
        }
        .ignoresSafeArea()
        .statusBarHidden(true)
        .preferredColorScheme(.dark)
        .task {
            controller.onEndedPlayNext = { nextId in
                switchToItem(nextId)
            }
            zoomValue = controller.prefs.zoom
            controller.loadAndBegin()
            scheduleHideControls()
        }
        .onChange(of: controller.showBuffer) { isBuffering in
            if isBuffering && !controlsVisible {
                withAnimation(.easeInOut(duration: 0.2)) { controlsVisible = true }
            }
            if isBuffering { hideControlsTask?.cancel() }
        }
        .onDisappear {
            hideControlsTask?.cancel()
            controller.destroy()
        }
        .sheet(item: $activeSheet) { kind in
            sheetContent(kind)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
        .fileImporter(isPresented: Binding(get: { showFileImporter }, set: { showFileImporter = $0 }),
                      allowedContentTypes: subtitleTypes, allowsMultipleSelection: false) { result in
            if case .success(let urls) = result, let url = urls.first { controller.subImportFile(url: url) }
        }
    }

    @State private var showFileImporter = false
    private var subtitleTypes: [UTType] {
        var arr: [UTType] = [.plainText, .text]
        for ext in ["srt", "ass", "ssa", "vtt"] { if let t = UTType(filenameExtension: ext) { arr.append(t) } }
        return arr
    }

    // MARK: - Controls & bars

    private var topBar: some View {
        HStack(spacing: 12) {
            Button { closePlayer() } label: {
                Image(systemName: "chevron.left").font(.system(size: 20, weight: .semibold)).foregroundColor(.white)
                    .frame(width: 36, height: 36).background(Color.black.opacity(0.4)).clipShape(Circle())
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(controller.info?.title.isEmpty == false ? controller.info!.title : (controller.info?.fileName ?? "正在播放"))
                    .font(.system(size: 15, weight: .semibold)).foregroundColor(.white).lineLimit(1)
                HStack(spacing: 8) {
                    Text(controller.stateLabel.isEmpty ? "加载中" : controller.stateLabel)
                        .font(.system(size: 11)).foregroundColor(Color(hex: "#5EE0B8")).lineLimit(1)
                    if let j = controller.info, j.toneMap, let hdr = j.hdr, !hdr.isEmpty {
                        BadgeView(text: hdr, fg: .black, bg: Color.orange.opacity(0.9))
                    }
                }
            }
            Spacer(minLength: 6)
            AirPlayButton(tint: .white)
                .frame(width: 32, height: 32)
            Button {
                takeSnapshot(saveToAlbum: true)
            } label: {
                Image(systemName: "camera").font(.system(size: 17)).foregroundColor(.white)
                    .frame(width: 34, height: 34).background(Color.black.opacity(0.35)).clipShape(Circle())
            }
            Button {
                takeSnapshot(saveToAlbum: false)
            } label: {
                Image(systemName: "square.and.arrow.up").font(.system(size: 16)).foregroundColor(.white)
                    .frame(width: 34, height: 34).background(Color.black.opacity(0.35)).clipShape(Circle())
            }
            Button {
                landscapeMode.toggle()
                OrientationHelper.setLandscape(landscapeMode)
            } label: {
                Image(systemName: landscapeMode ? "rectangle.portrait" : "rectangle.landscape.rotate")
                    .font(.system(size: 16)).foregroundColor(.white)
                    .frame(width: 34, height: 34).background(Color.black.opacity(0.35)).clipShape(Circle())
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 10)
        .padding(.bottom, 22)
        .background(LinearGradient(colors: [Color.black.opacity(0.7), Color.black.opacity(0)], startPoint: .top, endPoint: .bottom))
    }

    @ViewBuilder
    private func bottomControls(compact: Bool) -> some View {
        VStack(spacing: compact ? 4 : 8) {
            HStack {
                if controller.skipIntro > 0 && controller.position < Double(controller.skipIntro) && controller.position > 1 {
                    Button {
                        controller.seekTo(Double(controller.skipIntro))
                    } label: {
                        Text("跳过片头 (\(Fmt.fmtTime(Double(controller.skipIntro))))")
                            .font(.system(size: 12, weight: .semibold)).foregroundColor(.white)
                            .padding(.horizontal, 10).padding(.vertical, 5).background(Color.white.opacity(0.22)).clipShape(Capsule())
                    }
                }
                Spacer()
                if let next = controller.nextEpisode(), !controller.prefs.autoNext {
                    Button {
                        switchToItem(next.id)
                    } label: {
                        Text("下一集").font(.system(size: 12, weight: .semibold)).foregroundColor(.white)
                            .padding(.horizontal, 10).padding(.vertical, 5).background(Color.white.opacity(0.22)).clipShape(Capsule())
                    }
                }
            }

            HStack(spacing: 10) {
                Text(Fmt.fmtTime(scrubValue ?? controller.position)).font(.system(size: 12, weight: .medium)).monospacedDigit().foregroundColor(.white)
                Slider(
                    value: Binding(get: { scrubValue ?? min(max(0, controller.position), max(1, controller.duration)) }, set: { scrubValue = $0 }),
                    in: 0...max(1, controller.duration > 0 ? controller.duration : max(1, controller.position)),
                    onEditingChanged: { editing in
                        if !editing, let v = scrubValue { controller.seekTo(v) }
                        scrubValue = nil
                        scheduleHideControls()
                    }
                )
                .tint(Color(hex: "#00C8A0"))
                Text(Fmt.fmtTime(controller.duration)).font(.system(size: 12)).monospacedDigit().foregroundColor(Color.white.opacity(0.8))
            }
            .padding(.horizontal, 16)

            // Android-style pure icon control row
            HStack(spacing: 0) {
                iconButton(controller.isPlaying ? "pause.fill" : "play.fill", tint: .white) { controller.toggle(); scheduleHideControls() }
                textIconButton(String(format: "%gx", controller.rate)) { setNextRate() }
                textIconButton(controller.quality == "original" ? "原画" : Fmt.qualityLabel(controller.quality)) { activeSheet = .settings }

                let audCount = controller.info?.probe?.audios?.count ?? 0
                if audCount > 1 {
                    iconButton("waveform", tint: .white) { cycleAudio() }
                }
                let subActive = controller.subs.active
                iconButton("captions.bubble.fill", tint: subActive ? Color(hex: "#00C8A0") : .white) { activeSheet = .subtitles }

                let epCount = controller.info?.episodes?.count ?? 0
                if epCount > 1 || (controller.info?.versions?.count ?? 0) > 1 {
                    iconButton("list.bullet.rectangle", tint: .white) { activeSheet = .episodes }
                }
                iconButton("info.circle", tint: .white) { activeSheet = .details }
                iconButton("gearshape.fill", tint: .white) { activeSheet = .settings }
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 12)
            .padding(.bottom, compact ? 6 : 14)
        }
        .padding(.top, 22)
        .background(LinearGradient(colors: [Color.black.opacity(0), Color.black.opacity(0.82)], startPoint: .top, endPoint: .bottom))
    }

    private func iconButton(_ name: String, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: name).font(.system(size: 20, weight: .medium)).foregroundColor(tint)
                .frame(maxWidth: .infinity).frame(height: 42)
        }
    }

    private func textIconButton(_ text: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(text).font(.system(size: 13, weight: .semibold)).foregroundColor(.white)
                .lineLimit(1).minimumScaleFactor(0.7)
                .frame(maxWidth: .infinity).frame(height: 42)
        }
    }

    private var bufferOverlay: some View {
        ZStack {
            if controller.bufferBlocking { Color.black.opacity(0.38) }
            VStack(spacing: 12) {
                ProgressView().progressViewStyle(.circular).tint(.white).scaleEffect(1.25)
                Text(controller.bufferTitle.isEmpty ? "加载中…" : controller.bufferTitle)
                    .font(.system(size: 15, weight: .semibold)).foregroundColor(.white)
                if !controller.bufferDesc.isEmpty {
                    Text(controller.bufferDesc).font(.system(size: 12)).foregroundColor(Color.white.opacity(0.75)).multilineTextAlignment(.center)
                }
                if let st = controller.isoState, st.total > 0 {
                    let pct = Double(st.downloaded) / Double(st.total) * 100.0
                    Text(String(format: "ISO 已缓存 %.1f%%（%@ / %@）", pct, Fmt.fmtSize(st.downloaded), Fmt.fmtSize(st.total)))
                        .font(.caption).foregroundColor(.white)
                }
            }
            .padding(22).background(Color.black.opacity(0.62)).clipShape(RoundedRectangle(cornerRadius: 16))
            .padding(32)
        }
        .allowsHitTesting(false)
    }

    private var fatalOverlay: some View {
        ZStack {
            Color.black.opacity(0.85)
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 32)).foregroundColor(.yellow)
                    Text("播放遇到问题").font(.title3.bold()).foregroundColor(.white)
                    Text(controller.fatalMessage).font(.system(size: 14)).foregroundColor(Color.white.opacity(0.82))
                    let relayOK = controller.info?.canRelay == true
                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                        fallbackButton("重试 302 直连") { controller.retryDirect() }
                        fallbackButton("服务器无损转封装") { controller.startServerFallback(transcode: false) }
                        fallbackButton("服务器转码兜底") { controller.startServerFallback(transcode: true) }
                        fallbackButton("软件编码 x264") { controller.retry(software: true) }
                    }
                    Text("外部播放器打开当前流").font(.caption).foregroundColor(Color.white.opacity(0.6))
                    HStack(spacing: 10) {
                        fallbackButton("Infuse") { ShareHelper.openExternalPlayer(urlString: controller.playUrl(), app: "infuse") }
                        fallbackButton("VLC") { ShareHelper.openExternalPlayer(urlString: controller.playUrl(), app: "vlc") }
                        fallbackButton("nPlayer") { ShareHelper.openExternalPlayer(urlString: controller.playUrl(), app: "nPlayer") }
                    }
                    HStack(spacing: 12) {
                        Button {
                            UIPasteboard.general.string = controller.directExternalURL(fresh: true)
                            showBanner("直链已复制（若链接已过期请先刷新）")
                        } label: {
                            Text("复制 302 链接").font(.subheadline).foregroundColor(.white)
                        }
                        Spacer()
                        Button { closePlayer() } label: {
                            Text("返回").font(.subheadline.bold()).foregroundColor(.black)
                                .padding(.horizontal, 22).padding(.vertical, 8).background(Color.white).clipShape(Capsule())
                        }
                    }
                }
                .padding(24)
            }
        }
    }

    private func fallbackButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.system(size: 13, weight: .semibold)).foregroundColor(.white)
                .frame(maxWidth: .infinity).padding(.vertical, 10)
                .background(Color.white.opacity(0.14)).clipShape(RoundedRectangle(cornerRadius: 10))
        }
    }

    private func nextEpisodeOverlay(_ next: EpisodeItem) -> some View {
        VStack {
            Spacer()
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text("即将播放下一集（\(controller.nextCountdownLeft)s）").font(.caption).foregroundColor(Color.white.opacity(0.8))
                    Text(next.label.isEmpty ? (next.title ?? next.fileName) : next.label).font(.headline).foregroundColor(.white).lineLimit(2)
                }
                Spacer()
                Button("取消") { controller.nextEpisodePrompt = nil }
                    .foregroundColor(.white).padding(.horizontal, 14).padding(.vertical, 8).background(Color.white.opacity(0.18)).clipShape(Capsule())
                Button("立即播放") { controller.nextEpisodePrompt = nil; switchToItem(next.id) }
                    .font(.system(size: 14, weight: .semibold)).foregroundColor(.black).padding(.horizontal, 16).padding(.vertical, 8)
                    .background(Color(hex: "#00C8A0")).clipShape(Capsule())
            }
            .padding(16).background(Color.black.opacity(0.82)).clipShape(RoundedRectangle(cornerRadius: 16))
            .padding(24)
        }
    }

    // MARK: - Sheets

    @ViewBuilder
    private func sheetContent(_ kind: PlayerSheetKind) -> some View {
        NavigationStack {
            ZStack {
                Color(hex: "#0F151D").ignoresSafeArea()
                switch kind {
                case .settings: settingsSheet
                case .episodes: episodesSheet
                case .subtitles: subtitlesSheet
                case .details: detailsSheet
                }
            }
            .navigationTitle(sheetTitle(kind))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .navigationBarTrailing) { Button("完成") { activeSheet = nil }.foregroundColor(Color(hex: "#00C8A0")) } }
            .preferredColorScheme(.dark)
        }
    }

    private func sheetTitle(_ k: PlayerSheetKind) -> String {
        switch k { case .settings: return "播放设置"; case .episodes: return "选集与多版本"; case .subtitles: return "字幕"; case .details: return "影片详情" }
    }

    private var settingsSheet: some View {
        List {
            Section("画质") {
                Picker("画质", selection: Binding(get: { controller.quality }, set: { controller.setQuality($0) })) {
                    ForEach(PlayerPrefs.qualities, id: \.self) { q in Text(Fmt.qualityLabel(q)).tag(q) }
                }
                .pickerStyle(.segmented).listRowBackground(Color.clear).tint(Color(hex: "#00C8A0"))
            }
            Section("倍速") {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(PlayerPrefs.rates, id: \.self) { r in
                            ChipView(label: String(format: "%gx", r), selected: abs(controller.rate - r) < 0.01, theme: playerTheme) {
                                controller.setRate(r)
                            }
                        }
                    }
                }.listRowBackground(Color.clear)
            }
            Section("播放线路") {
                Button("默认策略（优先 302 直连）") { controller.restartCurrent(); activeSheet = nil }
                Button("302 直连（115 CDN）") { controller.retryDirect(); activeSheet = nil }
                Button("NAS 纯转发（不转码）") { controller.retryProxy(); activeSheet = nil }
                Button("服务器无损转封装（remux）") { controller.startServerFallback(transcode: false); activeSheet = nil }
                Button("服务器转码兜底（transcode）") { controller.startServerFallback(transcode: true); activeSheet = nil }
                Button("软件编码 x264 转码") { controller.retry(software: true); activeSheet = nil }
            }
            Section("画面与音频") {
                if controller.info?.toneMap == true {
                    Toggle("转码正色（HDR 色调映射为 SDR）", isOn: Binding(get: { controller.colorFix }, set: { controller.setColorFix($0) }))
                }
                Toggle("杜比全景声源码直通", isOn: Binding(get: { UserDefaults.standard.bool(forKey: "ms-dolby-passthrough") }, set: {
                    UserDefaults.standard.set($0, forKey: "ms-dolby-passthrough")
                    controller.setDolbyPassthrough($0)
                }))
                HStack {
                    Text("音量")
                    Slider(value: Binding(get: { Double(controller.currentVolume()) }, set: { controller.setVolume(Float($0)) }), in: 0...1)
                    Text("\(Int(controller.currentVolume() * 100))%").font(.caption).frame(width: 40)
                }
                HStack {
                    Text("画面缩放")
                    Slider(value: Binding(get: { zoomValue }, set: { zoomValue = $0; controller.setZoom($0) }), in: 1...2.5)
                    Button("复位") { zoomValue = 1; controller.setZoom(1) }.font(.caption)
                }
                HStack {
                    Text("双击快进步长")
                    Spacer()
                    Picker("", selection: Binding(get: { controller.prefs.seekStep }, set: { controller.prefs.seekStep = $0 })) {
                        Text("10s").tag(10); Text("15s").tag(15); Text("30s").tag(30); Text("60s").tag(60)
                    }.pickerStyle(.segmented).frame(width: 210)
                }
            }
            Section("片头片尾与自动连播") {
                Toggle("自动连播下一集", isOn: Binding(get: { controller.prefs.autoNext }, set: { controller.prefs.autoNext = $0 }))
                Stepper("片头跳过：\(controller.skipIntro) 秒", value: Binding(get: { controller.skipIntro }, set: { controller.setSkip(intro: $0, outro: controller.skipOutro) }), in: 0...600, step: 5)
                Stepper("片尾跳过：\(controller.skipOutro) 秒", value: Binding(get: { controller.skipOutro }, set: { controller.setSkip(intro: controller.skipIntro, outro: $0) }), in: 0...600, step: 5)
                if let next = controller.nextEpisode() {
                    Button("立即播放下一集：\(next.label.isEmpty ? next.fileName : next.label)") { activeSheet = nil; switchToItem(next.id) }
                }
            }
        }
        .scrollContentBackground(.hidden)
    }

    private var episodesSheet: some View {
        List {
            if let eps = controller.info?.episodes, !eps.isEmpty {
                Section("剧集（共 \(eps.count) 集）") {
                    ForEach(eps) { ep in
                        Button {
                            if ep.id != controller.id { switchToItem(ep.id) }
                        } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(ep.label.isEmpty ? (ep.season > 0 ? "S\(ep.season)E\(ep.episode)" : "第 \(ep.episode) 集") : ep.label)
                                        .font(.system(size: 14, weight: ep.id == controller.id ? .bold : .regular))
                                        .foregroundColor(ep.id == controller.id ? Color(hex: "#00C8A0") : .white)
                                    if !ep.fileName.isEmpty { Text(ep.fileName).font(.caption).foregroundColor(Color.gray).lineLimit(1) }
                                }
                                Spacer()
                                if ep.duration > 0 {
                                    VStack(alignment: .trailing, spacing: 2) {
                                        Text(Fmt.fmtTime(ep.duration)).font(.caption).foregroundColor(Color.gray)
                                        if ep.playPos > 0 { Text("已看 \(Int(min(100, ep.playPos / ep.duration * 100)))%").font(.system(size: 10)).foregroundColor(Color(hex: "#00C8A0")) }
                                    }
                                }
                                if ep.id == controller.id { Image(systemName: "play.circle.fill").foregroundColor(Color(hex: "#00C8A0")) }
                            }
                        }
                    }
                }
            }
            if let vers = controller.info?.versions, !vers.isEmpty {
                Section("多版本（\(vers.count)）") {
                    ForEach(vers, id: \.id) { v in
                        Button {
                            if v.id != controller.id { switchToItem(v.id) }
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(v.fileName).font(.system(size: 13, weight: .medium)).foregroundColor(v.id == controller.id ? Color(hex: "#00C8A0") : .white)
                                HStack(spacing: 8) {
                                    if let r = v.resolution, !r.isEmpty { Text(r) }
                                    if let f = v.format, !f.isEmpty { Text(f) }
                                    if let a = v.audio, !a.isEmpty { Text(a) }
                                    Text(Fmt.fmtSize(v.size))
                                }
                                .font(.caption).foregroundColor(Color.gray)
                            }
                        }
                    }
                }
            }
        }
        .scrollContentBackground(.hidden)
    }

    @State private var subQuery = ""
    @State private var subLang = "zh-CN,zh-TW,en"
    @State private var subResults: [SubResult] = []
    @State private var subKeyConfigured = true
    @State private var subSearchBusy = false
    @State private var subSearchMsg = ""
    @State private var subUrlInput = ""
    @State private var subSearchMode = "auto"
    @State private var srvSubTracks: [SubTrack]? = nil
    @State private var srvTracksLoaded = false
    @State private var srvExtracting: Int? = nil
    @State private var srvMsg = ""

    private var subtitlesSheet: some View {
        let sub = controller.subs!
        return List {
            Section("当前字幕") {
                HStack {
                    Text(sub.label.isEmpty ? sub.stateLabel : sub.label)
                    Spacer()
                    Text(sub.mode == SubtitleController.modeFile ? "外挂文件" : (sub.mode == SubtitleController.modeEmbedded ? "内嵌轨" : "已关闭"))
                        .font(.caption).foregroundColor(Color.gray)
                }
                Button("关闭字幕") { sub.disable(); controller.objectWillChange.send() }
                    .foregroundColor(sub.mode == SubtitleController.modeOff ? Color(hex: "#00C8A0") : .white)
            }

            if !controller.embeddedSubs.isEmpty {
                Section("内嵌字幕轨") {
                    ForEach(Array(controller.embeddedSubs.enumerated()), id: \.element.id) { idx, t in
                        Button {
                            sub.useEmbedded(idx)
                            controller.objectWillChange.send()
                        } label: {
                            HStack {
                                Text(t.label).foregroundColor(.white)
                                Spacer()
                                if sub.useEmbeddedTrack && sub.embeddedIndex == idx {
                                    Image(systemName: "checkmark").foregroundColor(Color(hex: "#00C8A0"))
                                }
                            }
                        }
                    }
                }
            }

            Section("内封字幕轨（服务器提取）") {
                if srvSubTracks != nil && !(srvSubTracks ?? []).isEmpty {
                    ForEach(srvSubTracks ?? []) { t in
                        Button {
                            if t.usable { extractSrvTrack(t) }
                            else { srvMsg = "图形字幕（PGS/VOB）无法提取为文本字幕" }
                        } label: {
                            HStack {
                                Text(t.usable ? t.display : t.display + " · 图形")
                                    .foregroundColor(t.usable ? .white : Color.gray)
                                Spacer()
                                if srvExtracting == t.index {
                                    ProgressView().controlSize(.small)
                                } else if sub.mode == SubtitleController.modeFile && sub.label == t.display {
                                    Image(systemName: "checkmark").foregroundColor(Color(hex: "#00C8A0"))
                                }
                            }
                        }
                    }
                    Text(srvMsg.isEmpty ? "点击轨道即提取并加载；结果缓存后秒开。" : srvMsg)
                        .font(.caption).foregroundColor(Color.gray)
                } else if srvTracksLoaded {
                    Text("该影片没有可提取的内封文本字幕轨。").font(.caption).foregroundColor(Color.gray)
                } else if srvExtracting != nil {
                    Text(srvMsg.isEmpty ? "正在提取…" : srvMsg).font(.caption).foregroundColor(Color.gray)
                } else {
                    Text("正在读取内封字幕轨列表…").font(.caption).foregroundColor(Color.gray)
                        .onAppear { loadSrvTracks() }
                }
            }

            Section("在线字幕（OpenSubtitles）") {
                Picker("匹配方式", selection: $subSearchMode) {
                    Text("自动（哈希优先）").tag("auto"); Text("按片名").tag("title")
                }
                HStack {
                    TextField("影片名 / 关键词（可选）", text: $subQuery)
                        .textFieldStyle(.roundedBorder)
                    Button(subSearchBusy ? "搜索中" : "搜索") { runSubSearch() }
                        .disabled(subSearchBusy)
                        .buttonStyle(.borderedProminent).tint(Color(hex: "#00C8A0"))
                }
                HStack(spacing: 8) {
                    ForEach([("简中", "zh-CN"), ("繁中", "zh-TW"), ("英", "en"), ("中日英", "zh-CN,zh-TW,en")], id: \.0) { label, code in
                        ChipView(label: label, selected: subLang == code, theme: playerTheme) { subLang = code }
                    }
                }
                if !subKeyConfigured {
                    Text("服务端未配置 OpenSubtitles API Key，可前往 设置 → 播放与加速 配置。")
                        .font(.caption).foregroundColor(.orange)
                }
                if !subSearchMsg.isEmpty {
                    Text(subSearchMsg).font(.caption).foregroundColor(Color.gray)
                }
                ForEach(subResults) { r in
                    Button { controller.subDownload(fileId: r.fileId, label: "\(r.langLabel.isEmpty ? r.lang : r.langLabel) · \(r.fileName)") } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(r.fileName).font(.system(size: 13, weight: .medium)).foregroundColor(.white).lineLimit(2)
                            HStack(spacing: 8) {
                                Text(r.langLabel.isEmpty ? r.lang : r.langLabel)
                                Text("下载 \(r.downloads)")
                                if r.ratings > 0 { Text(String(format: "评分 %.1f", r.ratings)) }
                                if r.hd { BadgeView(text: "HD", fg: .black, bg: Color.green) }
                            }.font(.caption).foregroundColor(Color.gray)
                        }
                    }
                }
            }

            Section("链接导入（SRT/ASS/ZIP）") {
                HStack {
                    TextField("https://…", text: $subUrlInput).textFieldStyle(.roundedBorder).keyboardType(.URL)
                    Button("导入") {
                        let u = subUrlInput.trimmingCharacters(in: .whitespaces)
                        if !u.isEmpty { controller.subFetchUrl(url: u); subUrlInput = "" }
                    }
                    .buttonStyle(.borderedProminent).tint(Color(hex: "#00C8A0"))
                }
            }

            Section("本地字幕文件") {
                Button("从文件选择字幕（SRT / ASS / SSA / VTT）") { showFileImporter = true }
                    .foregroundColor(Color(hex: "#00C8A0"))
            }

            if sub.mode == SubtitleController.modeFile {
                Section("字幕时间轴偏移（当前 \(sub.offsetText)）") {
                    HStack(spacing: 10) {
                        offsetBtn("-5s") { sub.addOffset(-5); controller.objectWillChange.send() }
                        offsetBtn("-0.5s") { sub.addOffset(-0.5); controller.objectWillChange.send() }
                        offsetBtn("重置") { sub.setOffset(0); controller.objectWillChange.send() }
                        offsetBtn("+0.5s") { sub.addOffset(0.5); controller.objectWillChange.send() }
                        offsetBtn("+5s") { sub.addOffset(5); controller.objectWillChange.send() }
                    }
                }
            }
        }
        .scrollContentBackground(.hidden)
        .onAppear { if subLang.isEmpty { subLang = controller.prefs.subLang } }
    }

    private func offsetBtn(_ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(label).font(.system(size: 12, weight: .semibold)).foregroundColor(.white)
                .frame(maxWidth: .infinity).padding(.vertical, 8).background(Color.white.opacity(0.12)).clipShape(Capsule())
        }
    }

    private var detailsSheet: some View {
        let j = controller.info
        let p = j?.probe
        let v = p?.video
        let dur = controller.duration
        let rawBr = p?.bitRate ?? 0
        let estBr: Int64 = rawBr > 0 ? rawBr : (Int64(p?.size ?? 0) > 0 && dur > 0 ? Int64(Double(p!.size) * 8.0 / dur) : 0)
        let auds = p?.audios ?? []
        return List {
            Section("文件与码流") {
                detailRow("文件名", j?.fileName.isEmpty == false ? j!.fileName : j?.title ?? "")
                detailRow("文件大小", Fmt.fmtSize(Int64(p?.size ?? 0) > 0 ? Int64(p?.size ?? 0) : (j?.size ?? 0)))
                detailRow("封装格式", Fmt.nonEmpty(p?.formatLong, Fmt.nonEmpty(p?.format, "—")))
                detailRow("时长", Fmt.fmtTime(dur))
                detailRow("平均码率", estBr > 0 ? (Fmt.fmtBitrate(estBr) + (rawBr <= 0 ? "（按大小估算）" : "")) : "—")
                detailRow("播放策略", controller.stateLabel + (j?.reason.map { $0.isEmpty ? "" : " · \($0)" } ?? ""))
            }
            Section("视频流") {
                detailRow("分辨率", v != nil && v!.width > 0 ? "\(v!.width) × \(v!.height)" : (controller.videoWidth > 0 ? "\(controller.videoWidth) × \(controller.videoHeight)" : "解析中…"))
                detailRow("编码 / Profile", [Fmt.nonEmpty(v?.codecName, "—").uppercased(), v?.profile ?? ""].filter { !$0.isEmpty }.joined(separator: " "))
                detailRow("HDR 信息", Fmt.nonEmpty(v?.hdrType, Fmt.nonEmpty(j?.hdr, "SDR")))
                if let dv = v?.dvProfile, dv > 0 { detailRow("杜比视界 Profile", "Profile \(dv)\(v?.dvBlCompatId == 1 ? "（兼容 HDR10）" : "")") }
                detailRow("像素格式 / 位深", "\(Fmt.nonEmpty(v?.pixFmt, "—")) · \(bitDepthText(v))")
                detailRow("帧率", Fmt.fmtFps(v?.fps ?? 0))
            }
            Section("音轨（\(auds.count)）") {
                if auds.isEmpty { Text("正在解析音轨…").foregroundColor(Color.gray) }
                ForEach(Array(auds.enumerated()), id: \.offset) { idx, a in
                    Button { controller.setAudio(idx) } label: {
                        HStack(alignment: .top, spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(Fmt.audioLabel(a, idx)).font(.system(size: 13, weight: .semibold)).foregroundColor(.white)
                                Text([a.codecName?.uppercased() ?? "", a.profile ?? "", a.channels > 0 ? "\(a.channels) 声道" : "", a.channelLayout ?? "", Fmt.nonEmpty(a.language, "")].filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.caption).foregroundColor(Color.gray)
                            }
                            Spacer()
                            if idx == controller.audioIndex { Image(systemName: "checkmark.circle.fill").foregroundColor(Color(hex: "#00C8A0")) }
                        }
                    }
                }
            }
            Section("字幕轨") {
                detailRow("内嵌字幕", "\(controller.embeddedSubs.count) 条")
                detailRow("当前字幕", controller.subs.label.isEmpty ? controller.subs.stateLabel : controller.subs.label)
            }
            if let strm = j?.strm, !strm.isEmpty {
                Section("STRM") { Text(strm).font(.caption).foregroundColor(Color.gray).textSelection(.enabled) }
            }
        }
        .scrollContentBackground(.hidden)
    }

    private func bitDepthText(_ v: StreamInfo?) -> String {
        let bd = v?.bitDepth ?? 8
        return bd > 8 ? "\(bd)-bit" : "8-bit"
    }

    private func detailRow(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top) {
            Text(k).foregroundColor(Color.gray)
            Spacer(minLength: 12)
            Text(v).foregroundColor(.white).multilineTextAlignment(.trailing).textSelection(.enabled)
        }
    }

    private var playerTheme: ThemeColors { ThemeColors(ui: UIState(theme: "dark", accent: "#00c8a0")) }

    // MARK: - Interactions

    private func toggleControls() {
        withAnimation(.easeInOut(duration: 0.2)) { controlsVisible.toggle() }
        scheduleHideControls()
    }

    private func scheduleHideControls() {
        hideControlsTask?.cancel()
        hideControlsTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 4_200_000_000)
            if !Task.isCancelled && !controller.fatal && controller.nextEpisodePrompt == nil && !controller.showBuffer {
                withAnimation(.easeInOut(duration: 0.25)) { controlsVisible = false }
            }
        }
    }

    private func flashSeek(_ delta: Double) {
        showBanner("\(delta > 0 ? "+" : "")\(Int(delta))s")
        scheduleHideControls()
    }

    private func showBanner(_ s: String) {
        toastBanner = s
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if toastBanner == s { toastBanner = nil }
        }
    }

    private func setNextRate() {
        let rates = PlayerPrefs.rates
        let idx = rates.firstIndex(where: { abs($0 - controller.rate) < 0.01 }) ?? 2
        controller.setRate(rates[(idx + 1) % rates.count])
    }

    private func cycleAudio() {
        let n = controller.info?.probe?.audios?.count ?? 0
        guard n > 1 else { return }
        controller.setAudio((controller.audioIndex + 1) % n)
    }

    private func switchToItem(_ nextId: String) {
        guard !nextId.isEmpty else { return }
        activeSheet = nil
        if landscapeMode { landscapeMode = false; OrientationHelper.setLandscape(false) }
        controller.saveProgress(force: true)
        controller.destroy()
        // Dismiss the current fullScreenCover first and present a fresh one afterwards,
        // instead of swapping a different .id inside an already-presented modal.
        state.playingRequest = nil
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 250_000_000)
            if state.playingRequest == nil {
                state.playingRequest = PlayRequest(id: nextId)
            }
        }
    }

    private func closePlayer() {
        if !landscapeMode { OrientationHelper.setLandscape(false) } else { OrientationHelper.setLandscape(false); landscapeMode = false }
        controller.saveProgress(force: true)
        controller.destroy()
        state.playingRequest = nil
        Task { _ = try? await state.ensureLibStatus(force: true) }
    }

    private func takeSnapshot(saveToAlbum: Bool) {
        let path = NSTemporaryDirectory() + "ms_snap_\(UUID().uuidString.prefix(8)).jpg"
        controller.player.saveVideoSnapshot(at: path, withWidth: 0, andHeight: 0)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) {
            if let img = UIImage(contentsOfFile: path) {
                if saveToAlbum {
                    UIImageWriteToSavedPhotosAlbum(img, nil, nil, nil)
                    showBanner("截图已保存到相册")
                } else {
                    ShareHelper.present([img])
                }
            } else {
                showBanner("截图失败，请稍后再试")
            }
            try? FileManager.default.removeItem(atPath: path)
        }
    }

    private func loadSrvTracks() {
        guard !srvTracksLoaded else { return }
        srvTracksLoaded = true
        Task {
            do {
                let res = try await state.meta.subTracks(id: controller.id)
                srvSubTracks = res.tracks
            } catch {
                srvSubTracks = nil
            }
        }
    }

    private func extractSrvTrack(_ t: SubTrack) {
        guard srvExtracting == nil, let sub = controller.subs else { return }
        srvExtracting = t.index
        srvMsg = "正在提取，首次需读取整个文件（视大小可能需要几分钟）…"
        let label = t.display
        Task {
            do {
                let vtt = try await state.meta.subExtractVtt(id: controller.id, idx: t.index) { msg in
                    DispatchQueue.main.async { if srvExtracting == t.index { srvMsg = msg } }
                }
                try sub.applyRawText(vtt, name: label, labelText: label)
                await MainActor.run {
                    srvExtracting = nil
                    srvMsg = "内封字幕已加载并自动记忆"
                    controller.objectWillChange.send()
                }
            } catch let e as ApiError {
                await MainActor.run { srvExtracting = nil; srvMsg = e.message }
            } catch {
                await MainActor.run { srvExtracting = nil; srvMsg = "字幕提取失败" }
            }
        }
    }

    private func runSubSearch() {
        subSearchBusy = true; subSearchMsg = ""
        controller.prefs.subLang = subLang
        Task {
            do {
                let res = try await state.meta.subSearch(id: controller.id, mode: subSearchMode, lang: subLang, q: subQuery.trimmingCharacters(in: .whitespaces))
                subResults = res.results
                subKeyConfigured = res.keyConfigured
                if let m = res.message, !m.isEmpty { subSearchMsg = m }
                else if res.results.isEmpty { subSearchMsg = res.keyConfigured ? "未找到匹配字幕，可尝试切换为「按片名」或调整关键词" : "请先配置 OpenSubtitles Key" }
            } catch let e as ApiError {
                subSearchMsg = e.message
            } catch {
                subSearchMsg = "搜索失败"
            }
            subSearchBusy = false
        }
    }
}

// MARK: - Native UIView surface for VLCMediaPlayer drawable

private struct PlayerVideoSurface: UIViewRepresentable {
    let controller: PlayerController
    let onSingleTap: () -> Void
    let onDoubleTapSeek: (Double) -> Void

    func makeUIView(context: Context) -> UIView {
        let v = UIView(frame: .zero)
        v.backgroundColor = .black
        v.isOpaque = true
        context.coordinator.attach(to: v, controller: controller)
        DispatchQueue.main.async { [weak controller] in
            if let c = controller { c.setDrawable(v) }
        }
        return v
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.controller = controller
        context.coordinator.onSingleTap = onSingleTap
        context.coordinator.onDoubleTapSeek = onDoubleTapSeek
        if (controller.player.drawable as? UIView) !== uiView {
            controller.setDrawable(uiView)
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(controller: controller, onSingleTap: onSingleTap, onDoubleTapSeek: onDoubleTapSeek) }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        weak var controller: PlayerController?
        var onSingleTap: () -> Void
        var onDoubleTapSeek: (Double) -> Void
        private var brightnessBase: CGFloat = 1
        private var volumeBase: Float = 1

        init(controller: PlayerController, onSingleTap: @escaping () -> Void, onDoubleTapSeek: @escaping (Double) -> Void) {
            self.controller = controller; self.onSingleTap = onSingleTap; self.onDoubleTapSeek = onDoubleTapSeek
        }

        func attach(to view: UIView, controller: PlayerController) {
            let single = UITapGestureRecognizer(target: self, action: #selector(singleTapped))
            single.numberOfTapsRequired = 1
            single.delegate = self
            let double = UITapGestureRecognizer(target: self, action: #selector(doubleTapped(_:)))
            double.numberOfTapsRequired = 2
            double.delegate = self
            single.require(toFail: double)
            view.addGestureRecognizer(single)
            view.addGestureRecognizer(double)

            let pan = UIPanGestureRecognizer(target: self, action: #selector(panned(_:)))
            pan.maximumNumberOfTouches = 1
            pan.delegate = self
            view.addGestureRecognizer(pan)
        }

        @objc private func singleTapped() { onSingleTap() }

        @objc private func doubleTapped(_ g: UITapGestureRecognizer) {
            let w = g.view?.bounds.width ?? 1
            let x = g.location(in: g.view).x
            let step = Double(controller?.prefs.seekStep ?? 15)
            if x < w * 0.35 { onDoubleTapSeek(-step) }
            else if x > w * 0.65 { onDoubleTapSeek(step) }
            else { controller?.toggle() }
        }

        @objc private func panned(_ g: UIPanGestureRecognizer) {
            guard let view = g.view, let controller else { return }
            let loc = g.location(in: view)
            let isLeft = loc.x < view.bounds.width * 0.3
            let isRight = loc.x > view.bounds.width * 0.7
            if g.state == .began {
                brightnessBase = UIScreen.main.brightness
                volumeBase = controller.currentVolume()
            } else if g.state == .changed {
                let dy = g.translation(in: view).y
                if isLeft {
                    UIScreen.main.brightness = max(0.05, min(1.0, brightnessBase - dy / max(300, view.bounds.height)))
                } else if isRight {
                    controller.setVolume(volumeBase - Float(dy / max(300, view.bounds.height)))
                }
            }
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let pan = gestureRecognizer as? UIPanGestureRecognizer, let v = pan.view else { return true }
            let loc = pan.location(in: v)
            return loc.x < v.bounds.width * 0.3 || loc.x > v.bounds.width * 0.7
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool {
            return false
        }
    }
}
