import SwiftUI

struct DiscoverView: View {
    @ObservedObject var state: AppState

    @State private var source = "tmdb"
    @State private var type = "movie"
    @State private var category = "all"
    @State private var year = ""
    @State private var genre = ""
    @State private var region = ""
    @State private var rating = ""
    @State private var sort = ""

    @State private var items: [UnifiedItem] = []
    @State private var page = 0
    @State private var totalPages = 1
    @State private var total = 0
    @State private var loading = false
    @State private var errorMsg = ""
    @State private var errorNeedsTmdb = false
    @State private var reqId = 0
    @State private var hasLoadedOnce = false

    @State private var showFilter = false
    @State private var showAddRuleConfirm = false

    @State private var apRunning = false
    @State private var apProgressText = ""
    @State private var apProgressValue: Double = 0
    @State private var apPollTask: Task<Void, Never>?

    private var theme: ThemeColors { state.theme }

    private var cats: [MetaOption] {
        guard let m = state.metaData else { return [] }
        if source == "douban" {
            return (m.douban?[type] ?? []).map { MetaOption(key: $0.key, label: $0.label) }
        }
        return m.tmdb?[type] ?? []
    }

    private var catLabel: String { cats.first { $0.key == category }?.label ?? "全部" }

    private var filterCount: Int {
        [year, genre, region, rating, sort].filter { !$0.isEmpty }.count
    }

    private var tmdbConfigured: Bool {
        guard let t = state.boot?.tmdb else { return false }
        return !t.apiKey.isEmpty || !t.accessToken.isEmpty
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 10, pinnedViews: []) {
                // Source / Type segmented row
                HStack(spacing: 10) {
                    Picker("来源", selection: Binding(get: { source }, set: { setSource($0) })) {
                        Text("TMDB").tag("tmdb")
                        Text("豆瓣").tag("douban")
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 160)

                    Picker("类型", selection: Binding(get: { type }, set: { setType($0) })) {
                        Text("电影").tag("movie")
                        Text("电视剧").tag("tv")
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 150)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 12)
                .padding(.top, 6)

                // Category chips
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(cats, id: \.key) { c in
                            ChipView(label: c.label, selected: c.key == category, theme: theme) {
                                category = c.key
                                resetAndLoad()
                            }
                        }
                    }
                    .padding(.horizontal, 12)
                }

                // Tools row
                HStack(spacing: 8) {
                    Button { showFilter = true } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "slider.horizontal.3")
                            Text(filterCount > 0 ? "筛选 (\(filterCount))" : "筛选")
                                .font(.system(size: 12.5, weight: .medium))
                        }
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6)
                        .background(filterCount > 0 ? theme.accent.opacity(0.2) : theme.panel2)
                        .foregroundColor(filterCount > 0 ? theme.accent : theme.text)
                        .clipShape(Capsule())
                        .overlay(Capsule().stroke(filterCount > 0 ? theme.accent : theme.border, lineWidth: 1))
                    }
                    .buttonStyle(.plain)

                    Text("共 \(total) 部")
                        .font(.caption)
                        .foregroundColor(theme.muted)
                    Spacer()

                    if state.isAdmin {
                        Button { showAddRuleConfirm = true } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "plus.circle")
                                Text("加入自动转存").font(.system(size: 12))
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(theme.accent.opacity(0.12))
                            .foregroundColor(theme.accent)
                            .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 12)

                if apRunning {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            ProgressView().scaleEffect(0.8).tint(theme.accent)
                            Text(apProgressText)
                                .font(.caption)
                                .foregroundColor(theme.text)
                                .lineLimit(1)
                            Spacer()
                        }
                        ProgressView(value: apProgressValue)
                            .tint(theme.accent)
                    }
                    .glassCard(theme, radius: 10, pad: 10)
                    .padding(.horizontal, 12)
                }

                if source == "tmdb" && !tmdbConfigured && state.boot != nil {
                    EmptyStateView(theme: theme, icon: "key", title: "尚未配置 TMDB",
                                   message: "TMDB 需要先配置 API Key（访问令牌），配置完成后即可使用 TMDB 发现页；豆瓣来源可直接使用。",
                                   actionTitle: state.isAdmin ? "去配置 TMDB" : "切换到豆瓣", action: {
                        if state.isAdmin { state.openSettings(tab: "tmdb") } else { setSource("douban") }
                    })
                    .glassCard(theme, radius: 14, pad: 16)
                    .padding(.horizontal, 12)
                } else if !errorMsg.isEmpty && items.isEmpty && !loading {
                    EmptyStateView(theme: theme, icon: "exclamationmark.triangle", title: "加载失败", message: errorMsg, actionTitle: "重试") {
                        resetAndLoad()
                    }
                    .padding(.horizontal, 12)
                } else if items.isEmpty && loading {
                    HStack { Spacer(); ProgressView("正在加载…").tint(theme.accent); Spacer() }
                        .padding(.top, 40)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 108, maximum: 168), spacing: 12)], spacing: 12) {
                            ForEach(items) { item in
                                Button {
                                    state.discoverPath.append(AppRoute.detail(source: item.source, type: item.mediaType, id: String(item.id)))
                                } label: {
                                    PosterCard(item: item, theme: theme)
                                }
                                .buttonStyle(.plain)
                            }
                    }
                    .padding(.horizontal, 12)

                    HStack {
                        Spacer()
                        if loading {
                            ProgressView().tint(theme.accent)
                        } else if page < totalPages && !items.isEmpty {
                            Button("加载更多") { load(reset: false) }
                                .font(.subheadline)
                                .foregroundColor(theme.accent)
                        } else if !items.isEmpty {
                            Text("已加载全部 \(total) 部")
                                .font(.caption)
                                .foregroundColor(theme.muted)
                        }
                        Spacer()
                    }
                    .padding(.vertical, 14)

                    Color.clear.frame(height: 12)
                        .onAppear {
                            if !loading && page < totalPages && !errorNeedsTmdb && !items.isEmpty { load(reset: false) }
                        }
                }
            }
        }
        .background(Color.clear)
        .navigationTitle("MetaStream")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .navigationBarTrailing) { TopBarTrailing(state: state, stack: "discover") } }
        .sheet(isPresented: $showFilter) {
            DiscoverFilterSheet(state: state, source: source, type: type, year: year, genre: genre, region: region, rating: rating, sort: sort) { y, g, r, rt, s in
                year = y; genre = g; region = r; rating = rt; sort = s
                resetAndLoad()
            }
        }
        .confirmationDialog("加入当前筛选到自动转存计划？", isPresented: $showAddRuleConfirm, titleVisibility: .visible) {
            Button("加入自动转存计划") { addToAutoPlan() }
            Button("取消", role: .cancel) {}
        } message: {
            Text("规则：\(source == "douban" ? "豆瓣" : "TMDB") / \(type == "tv" ? "剧集" : "电影") / \(catLabel)")
        }
        .task {
            if !hasLoadedOnce {
                hasLoadedOnce = true
                await loadInitialMeta()
                resetAndLoad()
            }
            startApPoll()
        }
        .onDisappear { apPollTask?.cancel() }
    }

    private func minPosterWidth(_ width: CGFloat) -> CGFloat {
        if width < 520 { return 112 } // phone portrait -> 3 columns
        return 138
    }

    private func loadInitialMeta() async {
        do {
            let m = try await state.ensureMeta()
            _ = m
            try? await state.ensureLibStatus(force: false)
            try? await state.refreshBoot()
            if source == "douban" && category == "all" { category = "hot" }
        } catch { }
    }

    private func setSource(_ s: String) {
        if s == source { return }
        source = s
        category = s == "douban" ? "hot" : "all"
        year = ""; sort = ""; genre = ""; region = ""; rating = ""
        resetAndLoad()
    }

    private func setType(_ t: String) {
        if t == type { return }
        type = t
        category = "all"
        year = ""; genre = ""; region = ""; rating = ""
        resetAndLoad()
    }

    private func resetAndLoad() {
        page = 0
        items = []
        total = 0
        totalPages = 1
        errorMsg = ""
        load(reset: true)
    }

    private func load(reset: Bool) {
        if loading && !reset { return }
        if source == "tmdb" && state.boot != nil && !tmdbConfigured {
            errorNeedsTmdb = true
            return
        }
        errorNeedsTmdb = false
        loading = true
        errorMsg = ""
        reqId += 1
        let rid = reqId
        let reqPage = reset ? 1 : page + 1

        var q: [String: String] = ["source": source, "type": type, "category": category, "page": String(reqPage)]
        if !year.isEmpty { q["year"] = year }
        if !sort.isEmpty { q["sort"] = sort }
        if !genre.isEmpty { q["genre"] = genre }
        if !region.isEmpty { q["region"] = region }
        if !rating.isEmpty { q["rating"] = rating }

        Task {
            do {
                var resp = try await state.meta.discover(q)
                if Task.isCancelled || rid != reqId { return }
                state.markInLibrary(&resp.items)
                if reset { items = resp.items } else { items.append(contentsOf: resp.items) }
                page = resp.page
                totalPages = max(resp.totalPages, 1)
                total = resp.total
                loading = false
            } catch let e as ApiError {
                if rid != reqId { return }
                loading = false
                errorMsg = e.message
            } catch {
                if rid != reqId { return }
                loading = false
                errorMsg = error.localizedDescription
            }
        }
    }

    private func addToAutoPlan() {
        var rule = AutoPlanRule()
        rule.source = source
        rule.mediaType = type
        rule.category = category
        rule.year = year
        rule.genre = genre
        rule.region = region
        rule.rating = rating
        rule.sort = !sort.isEmpty ? sort : (source == "douban" ? "" : "popularity.desc")
        rule.maxItems = 0
        rule.enabled = true
        var name = "\(source == "douban" ? "豆瓣" : "TMDB") / \(type == "tv" ? "剧集" : "电影") / \(catLabel)"
        if !year.isEmpty { name += " / \(year)" }
        if !rating.isEmpty { name += " / \(rating)分以上" }
        rule.name = name

        Task {
            do {
                try await state.meta.addAutoPlanRule(rule)
                state.showToast("已加入自动转存计划：\(rule.name)")
                try? await state.refreshBoot()
                startApPoll()
            } catch let e as ApiError {
                state.showToast("加入失败：" + e.message)
            } catch {
                state.showToast("加入失败")
            }
        }
    }

    private func startApPoll() {
        apPollTask?.cancel()
        apPollTask = Task {
            while !Task.isCancelled {
                do {
                    let st = try await state.meta.autoPlanProgress()
                    if Task.isCancelled { return }
                    apRunning = st.running
                    if st.running {
                        let stage = Fmt.nonEmpty(st.stage, "扫描中")
                        let cur = Fmt.nonEmpty(st.current, "")
                        apProgressText = "\(stage)\(cur.isEmpty ? "" : " · " + cur) · 已处理 \(st.processed)"
                        apProgressValue = st.total > 0 ? Double(st.processed) / Double(st.total) : (st.scanRuleTotal > 0 ? Double(st.scanRules) / Double(st.scanRuleTotal) : 0.05)
                    } else {
                        apProgressText = ""
                    }
                } catch {}
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }
}

struct DiscoverFilterSheet: View {
    let state: AppState
    let source: String
    let type: String
    let initYear: String
    let initGenre: String
    let initRegion: String
    let initRating: String
    let initSort: String
    let onApply: (String, String, String, String, String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var year: String = ""
    @State private var genre: String = ""
    @State private var region: String = ""
    @State private var rating: String = ""
    @State private var sort: String = ""

    init(state: AppState, source: String, type: String, year: String, genre: String, region: String, rating: String, sort: String, onApply: @escaping (String, String, String, String, String) -> Void) {
        self.state = state; self.source = source; self.type = type
        self.initYear = year; self.initGenre = genre; self.initRegion = region; self.initRating = rating; self.initSort = sort
        self.onApply = onApply
        _year = State(initialValue: year); _genre = State(initialValue: genre)
        _region = State(initialValue: region); _rating = State(initialValue: rating); _sort = State(initialValue: sort)
    }

    private var theme: ThemeColors { state.theme }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackground(theme: theme)
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        optionGroup("年度", options: yearOptions, selection: $year)
                        optionGroup("类型", options: genreOptions, selection: $genre)
                        optionGroup("地区", options: regionOptions, selection: $region)
                        optionGroup("评分", options: ratingOptions, selection: $rating)
                        optionGroup("排序", options: sortOptions, selection: $sort)
                    }
                    .padding(16)
                }
            }
            .navigationTitle("筛选条件")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("重置") {
                        year = ""; genre = ""; region = ""; rating = ""; sort = ""
                    }.foregroundColor(theme.accent)
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("确定") {
                        onApply(year, genre, region, rating, sort)
                        dismiss()
                    }.foregroundColor(theme.accent).bold()
                }
            }
        }
        .presentationDetents([.large, .medium])
    }

    private var yearOptions: [(String, String)] {
        var list = [("", "全部年度")]
        if let ys = state.metaData?.years, !ys.isEmpty {
            for y in ys { list.append((y.key, y.label)) }
        } else {
            let cur = Calendar.current.component(.year, from: Date())
            for y in stride(from: cur, through: cur - 15, by: -1) { list.append((String(y), "\(y) 年")) }
        }
        return list
    }

    private var genreOptions: [(String, String)] {
        var list = [("", "全部类型")]
        if let gs = state.metaData?.genres?[type] {
            for g in gs { list.append((g.key, g.label)) }
        }
        return list
    }

    private var regionOptions: [(String, String)] {
        if let rs = state.metaData?.regions, !rs.isEmpty {
            return [("", "全部地区")] + rs.map { ($0.key, $0.label) }
        }
        return [("", "全部地区")]
    }

    private var ratingOptions: [(String, String)] {
        if let rs = state.metaData?.ratings, !rs.isEmpty {
            return [("", "不限评分")] + rs.map { ($0.key, $0.label) }
        }
        return [("", "不限评分"), ("8", "8 分以上"), ("7", "7 分以上"), ("6", "6 分以上")]
    }

    private var sortOptions: [(String, String)] {
        if let ss = state.metaData?.sorts?[type], !ss.isEmpty {
            return ss.map { ($0.key, $0.label) }
        }
        return [("popularity.desc", "热度降序")]
    }

    @ViewBuilder
    private func optionGroup(_ title: String, options: [(String, String)], selection: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.subheadline.bold()).foregroundColor(theme.text)
            FlowChipsView(options: options, selected: selection, theme: theme)
        }
    }
}

/// Simple flow layout wrapping chips to next line using adaptive grid columns or wrapping HStacks.
struct FlowChipsView: View {
    let options: [(String, String)]
    @Binding var selected: String
    let theme: ThemeColors

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 92, maximum: 150), alignment: .leading)], alignment: .leading, spacing: 8) {
            ForEach(options, id: \.0) { opt in
                Button {
                    selected = opt.0
                } label: {
                    Text(opt.1)
                        .font(.system(size: 12.5, weight: opt.0 == selected ? .semibold : .regular))
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 8)
                        .background(opt.0 == selected ? theme.accent.opacity(0.2) : theme.panel2)
                        .foregroundColor(opt.0 == selected ? theme.accent : theme.text)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                        .overlay(RoundedRectangle(cornerRadius: 8).stroke(opt.0 == selected ? theme.accent.opacity(0.6) : theme.border, lineWidth: 1))
                }
                .buttonStyle(.plain)
            }
        }
    }
}
