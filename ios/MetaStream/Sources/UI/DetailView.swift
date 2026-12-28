import SwiftUI
import UIKit

private struct DetailAlert: Identifiable {
    let id = UUID()
    let title: String
    let message: String
    let confirmTitle: String?
    let isDestructive: Bool
    let onConfirm: (() -> Void)?

    init(title: String, message: String, confirmTitle: String? = nil, isDestructive: Bool = false, onConfirm: (() -> Void)? = nil) {
        self.title = title; self.message = message; self.confirmTitle = confirmTitle
        self.isDestructive = isDestructive; self.onConfirm = onConfirm
    }
}

private struct TransferResultBox: Identifiable {
    let id = UUID()
    let result: TransferResponse
    let isOffline: Bool
}

struct DetailView: View {
    @ObservedObject var state: AppState
    let source: String
    let mediaType: String
    let itemId: String

    @State private var detail: Detail?
    @State private var loading = true
    @State private var errorMsg = ""
    @State private var inLibraryOverride: Bool?

    @State private var showResourceSheet = false
    @State private var findResult: FindResult?
    @State private var findLoading = false
    @State private var findError = ""
    @State private var filterKind = "all"
    @State private var resolvedLinks: [Int: String] = [:]
    @State private var resolvedCodes: [Int: String] = [:]
    @State private var busyIds: Set<Int> = []
    @State private var linkLoadingIds: Set<Int> = []

    @State private var alertBox: DetailAlert?
    @State private var resultBox: TransferResultBox?

    private var theme: ThemeColors { state.theme }
    private var canAddRes: Bool { state.canAdd || state.isAdmin }

    var body: some View {
        ZStack {
            AppBackground(theme: theme)
            if loading && detail == nil {
                ProgressView("正在加载详情…").tint(theme.accent)
            } else if !errorMsg.isEmpty && detail == nil {
                EmptyStateView(theme: theme, icon: "exclamationmark.triangle", title: "加载失败", message: errorMsg, actionTitle: "重试") {
                    Task { await loadDetail() }
                }
            } else if let d = detail {
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        heroCard(d)
                        overviewCard(d)
                        if let seasons = d.seasons, !seasons.isEmpty { seasonsSection(seasons) }
                        if let cast = d.cast, !cast.isEmpty { castSection(cast) }
                        if let sim = d.similar, !sim.isEmpty { similarSection(sim) }
                    }
                    .padding(14)
                    .frame(maxWidth: 1080, alignment: .leading)
                    .frame(maxWidth: .infinity)
                    .padding(.bottom, 30)
                }
            }
        }
        .navigationTitle(detail?.title ?? "详情")
        .navigationBarTitleDisplayMode(.inline)
        .task { await loadDetail() }
        .sheet(isPresented: $showResourceSheet) {
            resourceSheet
        }
        .alert(item: $alertBox) { box in
            if let c = box.confirmTitle, let action = box.onConfirm {
                return Alert(title: Text(box.title), message: Text(box.message),
                             primaryButton: box.isDestructive ? .destructive(Text(c), action: action) : .default(Text(c), action: action),
                             secondaryButton: .cancel())
            }
            return Alert(title: Text(box.title), message: Text(box.message), dismissButton: .default(Text("知道了")))
        }
        .sheet(item: $resultBox) { box in
            resultSheet(box.result, isOffline: box.isOffline)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
    }

    // MARK: - Hero & sections

    @ViewBuilder
    private func heroCard(_ d: Detail) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            GeometryReader { geo in
                ZStack(alignment: .bottomLeading) {
                    CachedImageView(path: d.backdrop ?? d.poster, contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                    LinearGradient(colors: [Color.black.opacity(0.05), Color.black.opacity(0.78)], startPoint: .top, endPoint: .bottom)
                }
            }
            .frame(height: 190)
            .clipped()

            HStack(alignment: .top, spacing: 14) {
                CachedImageView(path: d.poster, contentMode: .fill)
                    .frame(width: 104, height: 156)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(theme.border, lineWidth: 1))
                    .offset(y: -58)
                    .padding(.bottom, -58)

                VStack(alignment: .leading, spacing: 6) {
                    Text(d.title)
                        .font(.system(size: 20, weight: .bold))
                        .foregroundColor(.white)
                        .shadow(color: .black.opacity(0.5), radius: 6)
                        .padding(.top, -42)
                    if let orig = d.originalTitle, !orig.isEmpty, orig != d.title {
                        Text(orig).font(.caption).foregroundColor(theme.muted).lineLimit(2)
                    }
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 5) {
                            ForEach(heroBadges(d), id: \.self) { b in
                                BadgeView(text: b, fg: theme.accent, bg: theme.accent.opacity(0.16))
                            }
                        }
                    }
                    HStack(spacing: 8) {
                        if inLib(d) {
                            Button {
                                inLibraryOverride = false
                            } label: {
                                Label("已在影视库", systemImage: "checkmark.circle.fill")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(theme.ok)
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.bottom, 14)
            .background(theme.panel)

            actionBar(d)
                .padding(12)
                .background(theme.panel)
        }
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(theme.border, lineWidth: 1))
    }

    private func heroBadges(_ d: Detail) -> [String] {
        var b: [String] = []
        if d.vote > 0 { b.append(String(format: "★ %.1f", d.vote)) }
        if let y = d.year, !y.isEmpty { b.append(y) } else if let dt = d.date, dt.count >= 4 { b.append(String(dt.prefix(4))) }
        b.append(d.mediaType == "tv" ? "电视剧" : "电影")
        if d.runtime > 0 { b.append("\(d.runtime) 分钟") }
        if d.episodes > 0 { b.append("共 \(d.episodes) 集") }
        if let g = d.genres, !g.isEmpty { b.append(contentsOf: Array(g.prefix(3))) }
        if let c = d.countries, !c.isEmpty { b.append(contentsOf: Array(c.prefix(2))) }
        if let st = d.status, !st.isEmpty { b.append(st) }
        b.append(source == "douban" ? "豆瓣" : "TMDB")
        return b
    }

    @ViewBuilder
    private func actionBar(_ d: Detail) -> some View {
        VStack(spacing: 10) {
            HStack(spacing: 10) {
                Button {
                    showResourceSheet = true
                    filterKind = "all"
                    if findResult == nil && !findLoading { runFind() }
                } label: {
                    Label("查找 115 资源", systemImage: "link.circle.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundColor(.black)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 11)
                        .background(canAddRes ? theme.accent : theme.muted.opacity(0.5))
                        .clipShape(RoundedRectangle(cornerRadius: 11))
                }
                .buttonStyle(.plain)
                .disabled(!canAddRes)

                Button {
                    ShareHelper.openURL("https://www.jying.top/")
                } label: {
                    Text("聚影站点")
                        .font(.system(size: 13.5, weight: .medium))
                        .foregroundColor(theme.text)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 11)
                        .background(theme.panel2)
                        .clipShape(RoundedRectangle(cornerRadius: 11))
                        .overlay(RoundedRectangle(cornerRadius: 11).stroke(theme.border, lineWidth: 1))
                }
                .buttonStyle(.plain)
            }
            if !canAddRes {
                Text("当前账号为\(Fmt.roleLabel(state.user?.role ?? "guest"))，未开通「添加资源」权限，仅可浏览")
                    .font(.caption).foregroundColor(theme.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    @ViewBuilder
    private func overviewCard(_ d: Detail) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("简介").font(.headline).foregroundColor(theme.text)
            if let tag = d.tagline, !tag.isEmpty {
                Text("“\(tag)”").font(.subheadline.italic()).foregroundColor(theme.accent)
            }
            Text(d.overview.isEmpty ? "暂无简介" : d.overview)
                .font(.system(size: 14)).lineSpacing(4).foregroundColor(theme.text)
            if let dirs = d.directors, !dirs.isEmpty {
                Text("导演：\(dirs.joined(separator: " / "))").font(.caption).foregroundColor(theme.muted)
            }
            if let st = d.status, !st.isEmpty {
                Text("状态：\(st)").font(.caption).foregroundColor(theme.muted)
            }
            if let imdb = d.imdbId, !imdb.isEmpty {
                Text("IMDb：\(imdb)").font(.caption).foregroundColor(theme.muted)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard(theme)
    }

    @ViewBuilder
    private func seasonsSection(_ seasons: [SeasonInfo]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("季集信息").font(.headline).foregroundColor(theme.text)
            ForEach(Array(seasons.enumerated()), id: \.offset) { _, s in
                HStack(alignment: .top, spacing: 12) {
                    CachedImageView(path: s.poster, contentMode: .fill)
                        .frame(width: 52, height: 76)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                    VStack(alignment: .leading, spacing: 4) {
                        Text("第 \(s.number) 季\(s.name.isEmpty ? "" : " · \(s.name)")")
                            .font(.system(size: 14, weight: .semibold)).foregroundColor(theme.text)
                        HStack(spacing: 8) {
                            if s.episodes > 0 { Text("\(s.episodes) 集") }
                            if let ad = s.airDate, !ad.isEmpty { Text(Fmt.fmtDate(ad)) }
                        }
                        .font(.caption).foregroundColor(theme.muted)
                        if let ov = s.overview, !ov.isEmpty {
                            Text(ov).font(.caption).foregroundColor(theme.muted).lineLimit(3)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .padding(10)
                .background(theme.panel2.opacity(0.7))
                .clipShape(RoundedRectangle(cornerRadius: 10))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard(theme)
    }

    @ViewBuilder
    private func castSection(_ cast: [CastMember]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("演员阵容").font(.headline).foregroundColor(theme.text)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(Array(cast.enumerated()), id: \.offset) { _, m in
                        VStack(spacing: 6) {
                            CachedImageView(path: m.profile, contentMode: .fill)
                                .frame(width: 76, height: 104)
                                .clipShape(RoundedRectangle(cornerRadius: 10))
                            Text(m.name).font(.system(size: 12, weight: .medium)).foregroundColor(theme.text).lineLimit(1)
                            Text(m.character).font(.system(size: 10.5)).foregroundColor(theme.muted).lineLimit(1)
                        }
                        .frame(width: 84)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard(theme)
    }

    @ViewBuilder
    private func similarSection(_ sim: [UnifiedItem]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("相似推荐").font(.headline).foregroundColor(theme.text)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 112, maximum: 165), spacing: 12)], spacing: 12) {
                ForEach(sim) { item in
                    Button {
                        pushSimilar(item)
                    } label: {
                        PosterCard(item: item, theme: theme)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .glassCard(theme)
    }

    // MARK: - Resource Sheet

    private var resourceSheet: some View {
        NavigationStack {
            ZStack {
                AppBackground(theme: theme)
                VStack(spacing: 0) {
                    if let d = detail {
                        Text("\(d.title)\(d.year.map { $0.isEmpty ? "" : " (\($0))" } ?? "")")
                            .font(.subheadline).foregroundColor(theme.muted)
                            .padding(.top, 10)
                    }
                    if !canAddRes {
                        Spacer()
                        EmptyStateView(theme: theme, icon: "lock", title: "未开通添加资源权限", message: "请联系管理员开通「添加资源」权限")
                        Spacer()
                    } else if findLoading {
                        Spacer()
                        VStack(spacing: 14) {
                            ProgressView().tint(theme.accent)
                            Text("正在聚影检索 115 与磁力资源…").font(.headline).foregroundColor(theme.text)
                            Text("只读取资源列表，不在查找阶段预取真实链接").font(.caption).foregroundColor(theme.muted)
                        }
                        Spacer()
                    } else if !findError.isEmpty {
                        Spacer()
                        EmptyStateView(theme: theme, icon: "wifi.exclamationmark", title: "资源查找失败", message: findError, actionTitle: "重试") { runFind() }
                        Button("打开聚影") { ShareHelper.openURL("https://www.jying.top/") }
                            .foregroundColor(theme.accent).padding(.bottom, 12)
                        Spacer()
                    } else if let res = findResult {
                        findResultContent(res)
                    } else {
                        Spacer()
                        Button("开始查找") { runFind() }.foregroundColor(theme.accent)
                        Spacer()
                    }
                }
            }
            .navigationTitle("查找资源")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("关闭") { showResourceSheet = false }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    if canAddRes {
                        Button { runFind() } label: { Image(systemName: "arrow.clockwise") }
                            .disabled(findLoading)
                    }
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    @ViewBuilder
    private func findResultContent(_ res: FindResult) -> some View {
        let cands = res.candidates
        if cands.isEmpty {
            ScrollView {
                VStack(spacing: 12) {
                    Spacer(minLength: 40)
                    EmptyStateView(theme: theme, icon: "magnifyingglass", title: "聚影暂未收录该片", message: "已按片名与年份在聚影检索，没有找到匹配条目。可以稍后重试，或前往聚影站点反馈求片。")
                    Button("打开聚影") { ShareHelper.openURL("https://www.jying.top/") }
                        .foregroundColor(theme.accent)
                    Text(quotaText(res)).font(.caption2).foregroundColor(theme.muted).multilineTextAlignment(.center).padding(.horizontal, 20)
                }
            }
        } else {
            let sum115 = cands.reduce(0) { $0 + $1.total115 }
            let sumMag = cands.reduce(0) { $0 + $1.totalMagnet }
            let sumEd2k = cands.reduce(0) { $0 + $1.totalEd2k }
            VStack(alignment: .leading, spacing: 8) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        BadgeView(text: "命中 \(cands.count) 个条目", fg: theme.accent, bg: theme.accent.opacity(0.16))
                        BadgeView(text: "115 分享 \(sum115)", fg: sum115 > 0 ? theme.ok : theme.muted, bg: theme.panel2)
                        BadgeView(text: "磁力 \(sumMag)", fg: sumMag > 0 ? theme.warn : theme.muted, bg: theme.panel2)
                        BadgeView(text: "电驴 \(sumEd2k)", fg: sumEd2k > 0 ? theme.warn : theme.muted, bg: theme.panel2)
                    }
                    .padding(.horizontal, 14)
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ChipView(label: "全部 (\(sum115 + sumMag + sumEd2k))", selected: filterKind == "all", theme: theme) { filterKind = "all" }
                        ChipView(label: "仅 115 (\(sum115))", selected: filterKind == "115", theme: theme) { filterKind = "115" }
                        ChipView(label: "仅磁力 (\(sumMag))", selected: filterKind == "magnet", theme: theme) { filterKind = "magnet" }
                        ChipView(label: "仅电驴 (\(sumEd2k))", selected: filterKind == "ed2k", theme: theme) { filterKind = "ed2k" }
                        ChipView(label: "云下载 (\(sumMag + sumEd2k))", selected: filterKind == "cloud", theme: theme) { filterKind = "cloud" }
                    }
                    .padding(.horizontal, 14)
                }
                Text(quotaText(res)).font(.system(size: 10.5)).foregroundColor(theme.muted).padding(.horizontal, 14)
            }
            .padding(.vertical, 8)

            List {
                ForEach(Array(cands.enumerated()), id: \.offset) { _, c in
                    let filtered = filterResources(c.resources)
                    Section {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(c.movie.title.isEmpty ? (c.movie.description.isEmpty ? "聚影条目" : String(c.movie.description.prefix(24))) : c.movie.title)
                                    .font(.system(size: 14, weight: .semibold))
                                Spacer()
                                Text("115:\(c.total115) 磁:\(c.totalMagnet) 驴:\(c.totalEd2k)")
                                    .font(.system(size: 10.5)).foregroundColor(theme.muted)
                            }
                            if !c.movie.tmdbId.isEmpty {
                                Text("TMDB #\(c.movie.tmdbId)\(c.score > 0 ? " · 匹配度 \(Int(c.score * (c.score <= 1 ? 100 : 1)))%" : "")")
                                    .font(.system(size: 11)).foregroundColor(theme.muted)
                            }
                        }
                        .listRowBackground(theme.panel)

                        ForEach(filtered) { r in
                            ResourceRowView(
                                r: r,
                                theme: theme,
                                canAdd: canAddRes,
                                busy: busyIds.contains(r.id),
                                linkLoading: linkLoadingIds.contains(r.id),
                                resolvedLink: resolvedLinks[r.id],
                                onCopy: { onCopy(r) },
                                onTransfer: { confirmAction(for: r, offline: false) },
                                onOffline: { confirmAction(for: r, offline: true) }
                            )
                            .listRowBackground(theme.panel)
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
        }
    }

    private func filterResources(_ list: [ResourceItem]) -> [ResourceItem] {
        switch filterKind {
        case "115": return list.filter { $0.kind == "115" }
        case "magnet": return list.filter { $0.isMagnet }
        case "ed2k": return list.filter { $0.isEd2k }
        case "cloud": return list.filter { $0.isMagnet || $0.isEd2k }
        default: return list
        }
    }

    private func quotaText(_ res: FindResult) -> String {
        if res.cached { return "缓存命中 · 本次访问聚影 0 次（结果 5 分钟内复用）" }
        let rq = res.requests
        var s = "本次访问聚影 \(rq.total) 次：搜索 \(rq.search) · 资源列表 \(rq.resources) · 取链接 \(rq.access)"
        if rq.login > 0 { s += " · 登录 \(rq.login)" }
        return s
    }

    // MARK: - Actions

    private func loadDetail() async {
        loading = true; errorMsg = ""
        do {
            let d = try await state.meta.detail(source: source, type: mediaType, id: itemId)
            detail = d
            loading = false
            try? await state.ensureLibStatus(force: true)
            if let d = detail {
                let u = UnifiedItem(id: Int(d.id) ?? 0, source: d.source, mediaType: d.mediaType, title: d.title, poster: d.poster, year: d.year)
                inLibraryOverride = state.isInLibrary(u)
            }
        } catch let e as ApiError {
            errorMsg = e.message; loading = false
        } catch {
            errorMsg = error.localizedDescription; loading = false
        }
    }

    private func inLib(_ d: Detail) -> Bool {
        if let v = inLibraryOverride { return v }
        return false
    }

    private func pushSimilar(_ item: UnifiedItem) {
        let route = AppRoute.detail(source: item.source, type: item.mediaType, id: String(item.id))
        if state.selectedTab == 0 { state.discoverPath.append(route) }
        else { state.libraryPath.append(route) }
    }

    private func runFind() {
        guard let d = detail else { return }
        findLoading = true; findError = ""
        let yr = Int(d.year ?? "") ?? (d.date.map { Int($0.prefix(4)) ?? 0 } ?? 0)
        let tid = d.source == "tmdb" ? (Int(d.id) ?? 0) : 0
        Task {
            do {
                let r = try await state.meta.findResources(title: d.title, originalTitle: d.originalTitle ?? "", year: yr, tmdbId: tid, mediaType: d.mediaType)
                findResult = r
                findLoading = false
            } catch let e as ApiError {
                findError = e.message; findLoading = false
            } catch {
                findError = error.localizedDescription; findLoading = false
            }
        }
    }

    private func ensureLink(_ r: ResourceItem) async -> String? {
        if r.isMagnet || r.isEd2k {
            let lk = (resolvedLinks[r.id] ?? r.shareLink).trimmingCharacters(in: .whitespaces)
            if lk.lowercased().hasPrefix("magnet:") || lk.lowercased().hasPrefix("ed2k://") { return lk }
        }
        if let cached = resolvedLinks[r.id], !cached.trimmingCharacters(in: .whitespaces).isEmpty { return cached }
        if linkLoadingIds.contains(r.id) { return nil }
        linkLoadingIds.insert(r.id)
        defer { linkLoadingIds.remove(r.id) }
        do {
            let lr = try await state.meta.resourceLink(resourceId: r.id)
            if !lr.link.trimmingCharacters(in: .whitespaces).isEmpty {
                resolvedLinks[r.id] = lr.link
                resolvedCodes[r.id] = lr.extractionCode
                return lr.link
            }
            state.showToast("聚影未返回有效链接")
            return nil
        } catch let e as ApiError {
            state.showToast("获取链接失败：" + e.message)
            return nil
        } catch {
            state.showToast("获取链接失败")
            return nil
        }
    }

    private func onCopy(_ r: ResourceItem) {
        let cloud = r.kind != "115"
        Task {
            guard let lk = await ensureLink(r), !lk.isEmpty else { return }
            UIPasteboard.general.string = lk
            state.showToast(cloud ? "云下载链接已复制" : "分享链接已复制")
        }
    }

    private func confirmAction(for r: ResourceItem, offline: Bool) {
        if r.inLibrary {
            let note = r.inLibraryNote?.isEmpty == false ? r.inLibraryNote! : "该影片已在影视库中"
            alertBox = DetailAlert(
                title: offline ? "避免重复推送云下载" : "避免重复转存",
                message: offline ? "\(note)。确定仍要继续推送云下载吗？" : "\(note)。重复转存会占用网盘空间，确定仍要继续吗？",
                confirmTitle: offline ? "继续推送" : "仍要转存"
            ) {
                performAction(r, offline: offline)
            }
        } else {
            performAction(r, offline: offline)
        }
    }

    private func performAction(_ r: ResourceItem, offline: Bool) {
        guard !busyIds.contains(r.id), let d = detail else { return }
        busyIds.insert(r.id)
        Task {
            var link = r.shareLink.trimmingCharacters(in: .whitespaces)
            if !r.isMagnet && !r.isEd2k {
                if link.isEmpty || link.contains("jying") {
                    if let lk = await ensureLink(r) { link = lk }
                } else {
                    link = r.shareLink
                }
                if link.isEmpty, let lk = await ensureLink(r) { link = lk }
            } else {
                if link.isEmpty || (!link.lowercased().hasPrefix("magnet:") && !link.lowercased().hasPrefix("ed2k://")) {
                    if let lk = await ensureLink(r) { link = lk }
                }
            }
            var body = transferPayload(r, d: d, link: link, code: resolvedCodes[r.id] ?? r.extractionCode)
            if offline {
                let low = link.lowercased()
                body["magnet"] = low.hasPrefix("magnet:") ? link : ""
                body["link"] = low.hasPrefix("ed2k://") ? link : ""
            }
            do {
                let res = offline ? try await state.meta.offlinePush(body) : try await state.meta.transfer(body)
                busyIds.remove(r.id)
                if offline && !res.completed {
                    alertBox = DetailAlert(title: "已推送到 115 云下载", message: offlineMessage(res))
                } else {
                    showResourceSheet = false
                    try? await Task.sleep(nanoseconds: 350_000_000)
                    resultBox = TransferResultBox(result: res, isOffline: false)
                }
                try? await state.ensureLibStatus(force: true)
            } catch let e as ApiError {
                busyIds.remove(r.id)
                state.showToast((offline ? "云下载推送失败：" : "转存失败：") + e.message)
            } catch {
                busyIds.remove(r.id)
                state.showToast("操作失败")
            }
        }
    }

    private func offlineMessage(_ res: TransferResponse) -> String {
        let mount = state.boot?.mount.isEmpty == false ? state.boot!.mount : "MetaStream"
        let dir = !res.panPath.isEmpty ? res.panPath : "/\(mount)/\(res.folder)"
        return "\(res.message?.isEmpty == false ? res.message! : "磁力已提交离线下载。")\n\n目标目录：\(dir)\n\n后台会持续自动跟踪（重启不丢失、不受 20 分钟限制），115 云下载完成后自动入库并生成 STRM。"
    }

    private func transferPayload(_ r: ResourceItem, d: Detail, link: String, code: String) -> [String: Any] {
        return [
            "shareLink": link,
            "receiveCode": code,
            "title": d.title,
            "poster": d.poster ?? "",
            "backdrop": d.backdrop ?? "",
            "mediaType": d.mediaType.isEmpty ? "movie" : d.mediaType,
            "tmdbId": d.source == "tmdb" ? (Int(d.id) ?? 0) : 0,
            "season": d.mediaType == "tv" ? 1 : 0,
            "episode": 0,
            "resourceId": r.id,
            "resourceDesc": r.description,
            "originalTitle": d.originalTitle ?? "",
            "overview": d.overview,
            "year": Int(d.year ?? "") ?? (d.date.map { Int($0.prefix(4)) ?? 0 } ?? 0),
            "releaseDate": d.date ?? "",
            "runtime": d.runtime,
            "genres": d.genres ?? [],
            "countries": d.countries ?? [],
            "genreIds": d.genreIds ?? [],
            "originCountry": d.originCountry ?? [],
            "originalLanguage": d.originalLanguage ?? "",
            "vote": d.vote,
            "voteCount": d.voteCount,
            "popularity": d.popularity
        ]
    }

    // MARK: - Result sheet

    @ViewBuilder
    private func resultSheet(_ res: TransferResponse, isOffline: Bool) -> some View {
        NavigationStack {
            ZStack {
                AppBackground(theme: theme)
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        HStack(spacing: 12) {
                            Image(systemName: "checkmark.circle.fill").font(.system(size: 34)).foregroundColor(theme.ok)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(isOffline ? "已完成并入库" : "转存成功 · 已生成 STRM").font(.headline).foregroundColor(theme.text)
                                Text("网盘目录：\(res.panPath.isEmpty ? "/" + (state.boot?.mount ?? "MetaStream") + "/" + res.folder : res.panPath)")
                                    .font(.caption).foregroundColor(theme.muted)
                            }
                        }
                        if let msg = res.message, !msg.isEmpty { Text(msg).font(.caption).foregroundColor(theme.muted) }
                        if !res.items.isEmpty {
                            ForEach(res.items, id: \.id) { it in
                                VStack(alignment: .leading, spacing: 6) {
                                    HStack {
                                        Text(it.season > 0 ? "S\(String(format: "%02d", it.season))E\(String(format: "%02d", it.episode)) · \(it.fileName)" : it.fileName)
                                            .font(.system(size: 13, weight: .medium)).foregroundColor(theme.text).lineLimit(2)
                                        Spacer(minLength: 6)
                                        Button {
                                            playFromResult(it.id)
                                        } label: {
                                            Text("播放").font(.system(size: 13, weight: .semibold)).foregroundColor(.black)
                                                .padding(.horizontal, 14).padding(.vertical, 6)
                                                .background(theme.accent).clipShape(Capsule())
                                        }
                                    }
                                    Text("大小：\(Fmt.fmtSize(it.size))").font(.caption).foregroundColor(theme.muted)
                                    if let sp = it.strmPath, !sp.isEmpty {
                                        Text("STRM：\(sp)").font(.caption2).foregroundColor(theme.muted).lineLimit(2)
                                    }
                                }
                                .padding(12).background(theme.panel2).clipShape(RoundedRectangle(cornerRadius: 10))
                            }
                        } else {
                            Text("服务端已完成转存（共 \(res.count) 项），稍后可在影视库中查看。")
                                .font(.subheadline).foregroundColor(theme.muted)
                        }
                        Button {
                            if let first = res.items.first?.id, !first.isEmpty { playFromResult(first) }
                            else { resultBox = nil }
                        } label: {
                            Text(res.items.isEmpty ? "完成" : "立即播放")
                                .font(.system(size: 15, weight: .semibold)).foregroundColor(.black)
                                .frame(maxWidth: .infinity).padding(.vertical, 12)
                                .background(theme.accent).clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                    }
                    .padding(16)
                }
            }
            .navigationTitle("转存结果")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .navigationBarTrailing) { Button("关闭") { resultBox = nil } } }
        }
    }

    private func playFromResult(_ itemId: String) {
        resultBox = nil
        showResourceSheet = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
            state.play(itemId: itemId)
        }
    }
}

private struct ResourceRowView: View {
    let r: ResourceItem
    let theme: ThemeColors
    let canAdd: Bool
    let busy: Bool
    let linkLoading: Bool
    let resolvedLink: String?
    let onCopy: () -> Void
    let onTransfer: () -> Void
    let onOffline: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                BadgeView(text: kindLabel, fg: kindColor, bg: kindColor.opacity(0.15))
                if !r.resolution.isEmpty { BadgeView(text: r.resolution, fg: theme.accent, bg: theme.accent.opacity(0.14)) }
                if let tags = r.priority?.tags, !tags.isEmpty {
                    Text(tags.prefix(3).joined(separator: " ")).font(.system(size: 10.5)).foregroundColor(theme.muted)
                }
                Spacer()
                if r.inLibrary {
                    BadgeView(text: "已入库", fg: theme.ok, bg: theme.ok.opacity(0.15))
                }
            }
            Text(r.description.isEmpty ? (r.fileSize.isEmpty ? r.shareLink : r.fileSize) : r.description)
                .font(.system(size: 13, weight: .medium)).foregroundColor(theme.text)
                .lineLimit(4)
            HStack(spacing: 8) {
                if !r.fileSize.isEmpty { Text("大小 \(r.fileSize)") }
                if !r.extractionCode.isEmpty { Text("提取码 \(r.extractionCode)") }
                if r.priority != nil && (r.priority?.score ?? 0) > 0 { Text("优先分 \(r.priority!.score)") }
            }
            .font(.system(size: 11)).foregroundColor(theme.muted)
            if let note = r.inLibraryNote, !note.isEmpty {
                Text(note).font(.system(size: 11)).foregroundColor(theme.warn)
            }

            if canAdd {
                HStack(spacing: 8) {
                    Button(action: onCopy) {
                        Text(linkLoading ? "获取中…" : "复制链接").font(.system(size: 12, weight: .medium))
                            .padding(.horizontal, 11).padding(.vertical, 6)
                            .background(theme.panel2).clipShape(Capsule())
                    }
                    .disabled(busy || linkLoading)

                    if r.kind == "115" {
                        Button(action: onTransfer) {
                            Text(busy ? "处理中…" : "转存并播放").font(.system(size: 12, weight: .semibold))
                                .foregroundColor(.black)
                                .padding(.horizontal, 12).padding(.vertical, 6)
                                .background(theme.accent).clipShape(Capsule())
                        }
                        .disabled(busy || linkLoading)
                    } else {
                        Button(action: onOffline) {
                            Text(busy ? "推送中…" : "115 云下载").font(.system(size: 12, weight: .semibold))
                                .foregroundColor(.black)
                                .padding(.horizontal, 12).padding(.vertical, 6)
                                .background(theme.accent).clipShape(Capsule())
                        }
                        .disabled(busy || linkLoading)
                    }
                    Spacer(minLength: 0)
                }
                .foregroundColor(theme.text)
                .buttonStyle(.plain)
            }
        }
        .padding(.vertical, 4)
    }

    private var kindLabel: String {
        if r.kind == "magnet" { return "磁力" }
        if r.kind == "ed2k" { return "电驴" }
        return r.resourceTypeDisplay.isEmpty ? "115 分享" : r.resourceTypeDisplay
    }

    private var kindColor: Color {
        if r.kind == "magnet" { return theme.warn }
        if r.kind == "ed2k" { return .purple }
        return theme.ok
    }
}
