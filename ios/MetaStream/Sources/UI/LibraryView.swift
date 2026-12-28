import SwiftUI

private let LIB_CATS: [(String, String)] = [
    ("", "全部"), ("hot", "热门"), ("new", "最新"), ("top", "高分"), ("niche", "冷门佳片"),
    ("chinese", "华语"), ("western", "欧美"), ("korean", "韩国"), ("japanese", "日本"), ("anime", "动画"),
    ("comedy", "喜剧"), ("action", "动作"), ("romance", "爱情"), ("scifi", "科幻"), ("mystery", "悬疑"),
    ("crime", "犯罪"), ("horror", "恐怖"), ("drama", "剧情"), ("documentary", "纪录片"), ("short", "短片")
]

private let LIB_GENRES: [(String, String)] = [
    ("", "全部类型"), ("action", "动作"), ("adventure", "冒险"), ("animation", "动画"), ("comedy", "喜剧"),
    ("crime", "犯罪"), ("documentary", "纪录片"), ("drama", "剧情"), ("family", "家庭"), ("fantasy", "奇幻"),
    ("history", "历史"), ("horror", "恐怖"), ("music", "音乐"), ("mystery", "悬疑"), ("romance", "爱情"),
    ("scifi", "科幻"), ("thriller", "惊悚"), ("war", "战争"), ("western", "西部"), ("short", "短片")
]
private let LIB_REGIONS: [(String, String)] = [("", "全部地区"), ("chinese", "华语"), ("western", "欧美"), ("korean", "韩国"), ("japanese", "日本"), ("other", "其他")]
private let LIB_RATINGS: [(String, String)] = [("", "不限评分"), ("9", "9 分以上"), ("8", "8 分以上"), ("7", "7 分以上"), ("6", "6 分以上")]
private let LIB_SORTS: [(String, String)] = [("added", "最近添加"), ("added_asc", "最早添加"), ("popularity", "热度排序"), ("rating", "评分排序"), ("year", "最新上映"), ("title", "按片名"), ("size", "按大小"), ("played", "最近观看")]

struct LibraryView: View {
    @ObservedObject var state: AppState

    @State private var type = "all"
    @State private var cat = ""
    @State private var q = ""
    @State private var sort = "added"
    @State private var year = ""
    @State private var genre = ""
    @State private var region = ""
    @State private var rating = ""
    @State private var page = 1
    private let pageSize = 24

    @State private var items: [LibCard] = []
    @State private var total = 0
    @State private var totalPages = 1
    @State private var counts: [String: Int] = [:]
    @State private var loading = false
    @State private var errorMsg = ""
    @State private var reqId = 0
    @State private var hasLoadedOnce = false

    @State private var selectMode = false
    @State private var selected: Set<String> = []
    @State private var showFilter = false
    @State private var showLibSearch = false
    @State private var opsItem: LibCard?
    @State private var showDeleteConfirm = false
    @State private var deleteTargetIDs: [String] = []
    @State private var deleteTargetTitle = ""
    @State private var deletePan = false
    @State private var detailLibItem: LibCard?

    private var theme: ThemeColors { state.theme }

    private var filterCount: Int { [year, genre, region, rating].filter { !$0.isEmpty }.count }

    var body: some View {
        ZStack {
            AppBackground(theme: theme)
            VStack(spacing: 0) {
                headerControls
                if selectMode { selectionBar }
                ScrollView {
                    LazyVStack(spacing: 10) {
                        if loading && items.isEmpty {
                            ProgressView("正在加载影视库…").tint(theme.accent).padding(.top, 40)
                        } else if !errorMsg.isEmpty && items.isEmpty {
                            EmptyStateView(theme: theme, icon: "exclamationmark.triangle", title: "加载失败", message: errorMsg, actionTitle: "重试") { resetAndLoad() }
                        } else if items.isEmpty {
                            EmptyStateView(theme: theme, icon: "square.stack.3d.up", title: "暂无符合条件的影片", message: filterCount > 0 || !q.isEmpty ? "可尝试清除筛选条件" : "从发现页转存影片后会显示在这里")
                        } else {
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 115, maximum: 165), spacing: 12)], spacing: 12) {
                                    ForEach(items) { it in
                                        LibCardCell(
                                            item: it,
                                            theme: theme,
                                            selectMode: selectMode && state.isAdmin,
                                            isSelected: selected.contains(it.id),
                                            onTap: { handleTap(it) },
                                            onMore: { opsItem = it }
                                        )
                                    }
                            }
                            .padding(.horizontal, 12)

                            pagerBar
                        }
                    }
                    .padding(.bottom, 24)
                }
            }
        }
        .navigationTitle("影视库")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                TopBarTrailing(state: state, stack: "library")
            }
        }
        .sheet(isPresented: $showFilter) {
            LibraryFilterSheet(state: state, year: year, genre: genre, region: region, rating: rating, sort: sort) { y, g, r, rt, s in
                year = y; genre = g; region = r; rating = rt; sort = s
                resetAndLoad()
            }
        }
        .confirmationDialog(opsItem.map { $0.title.isEmpty ? $0.fileName : $0.title } ?? "操作", isPresented: Binding(get: { opsItem != nil }, set: { if !$0 { opsItem = nil } }), titleVisibility: .visible) {
            if let it = opsItem { opsButtons(it) }
        } message: {
            if let it = opsItem {
                Text("\(it.mediaType == "tv" ? "电视剧" : "电影")\(it.year > 0 ? " · \(it.year)" : "") · \(Fmt.fmtSize(it.size))")
            }
        }
        .confirmationDialog("从影视库移除", isPresented: $showDeleteConfirm, titleVisibility: .visible) {
            Toggle("联动删除 115 网盘中的视频文件", isOn: $deletePan)
                .padding(.horizontal, 8)
            Button("确定移除 \(deleteTargetIDs.count) 项", role: .destructive) {
                performDelete()
            }
            Button("取消", role: .cancel) {}
        } message: {
            Text("确定从影视库移除「\(deleteTargetTitle)」？")
        }
        .sheet(item: $detailLibItem) { it in
            LibEpisodesVersionsSheet(state: state, card: it, theme: theme)
                .presentationDetents([.medium, .large])
        }
        .task {
            if !hasLoadedOnce {
                hasLoadedOnce = true
                try? await state.ensureLibStatus(force: false)
                resetAndLoad()
            }
        }
        .onAppear {
            if hasLoadedOnce && !loading { load(reset: false, refreshSamePage: true) }
        }
    }

    private var headerControls: some View {
        VStack(spacing: 8) {
            // Type row + admin menu
            HStack(spacing: 8) {
                ForEach([("all", "全部"), ("movie", "电影"), ("tv", "电视剧")], id: \.0) { t in
                    let cnt = counts[t.0]
                    ChipView(label: cnt.map { "\(t.1) \($0)" } ?? t.1, selected: type == t.0, theme: theme) {
                        type = t.0
                        resetAndLoad()
                    }
                }
                Spacer()
                if showLibSearch || !q.isEmpty {
                    TextField("库内搜索", text: $q)
                        .font(.caption)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .frame(width: 120)
                        .background(theme.panel2)
                        .clipShape(RoundedRectangle(cornerRadius: 7))
                        .onChange(of: q) { _ in scheduleSearch() }
                } else {
                    Button { showLibSearch = true } label: {
                        Image(systemName: "line.3.horizontal.decrease.circle")
                            .foregroundColor(theme.muted)
                            .padding(5)
                    }
                }
                if state.isAdmin {
                    Menu {
                        if !selectMode {
                            Button("批量选择") { selectMode = true }
                        } else {
                            Button("退出多选") { selectMode = false; selected.removeAll() }
                        }
                        Button("合并多版本影片") { mergeVersions() }
                        Button("整理 STRM 目录") { organizeStrm() }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                            .foregroundColor(theme.accent)
                            .padding(4)
                    }
                }
            }
            .padding(.horizontal, 12)

            if showLibSearch || !q.isEmpty {
                HStack {
                    TextField("输入片名关键词，回车搜索", text: $q)
                        .padding(8)
                        .background(theme.panel2)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                        .submitLabel(.search)
                        .onSubmit { resetAndLoad() }
                    if !q.isEmpty {
                        Button("清除") { q = ""; resetAndLoad() }.font(.caption).foregroundColor(theme.accent)
                    }
                }
                .padding(.horizontal, 12)
            }

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 7) {
                    ForEach(LIB_CATS, id: \.0) { c in
                        ChipView(label: c.1, selected: cat == c.0, theme: theme) {
                            cat = c.0
                            resetAndLoad()
                        }
                    }
                }
                .padding(.horizontal, 12)
            }

            HStack(spacing: 8) {
                Button { showFilter = true } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "slider.horizontal.3")
                        Text(filterCount > 0 ? "筛选 (\(filterCount))" : "筛选与排序")
                            .font(.system(size: 12.5))
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 6)
                    .background(filterCount > 0 ? theme.accent.opacity(0.2) : theme.panel2)
                    .foregroundColor(filterCount > 0 ? theme.accent : theme.text)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(filterCount > 0 ? theme.accent : theme.border, lineWidth: 1))
                }
                .buttonStyle(.plain)

                Menu {
                    ForEach(LIB_SORTS, id: \.0) { s in
                        Button(s.1 + (s.0 == sort ? " ✓" : "")) { sort = s.0; resetAndLoad() }
                    }
                } label: {
                    Text("排序：\(LIB_SORTS.first { $0.0 == sort }?.1 ?? "最近添加")")
                        .font(.system(size: 12))
                        .foregroundColor(theme.muted)
                }

                Spacer()
                Text("共 \(total) 部")
                    .font(.caption)
                    .foregroundColor(theme.muted)
            }
            .padding(.horizontal, 12)
            .padding(.bottom, 4)
        }
        .background(theme.glass ? Color.clear : theme.panel.opacity(0.6))
    }

    private var selectionBar: some View {
        HStack(spacing: 12) {
            Text("已选 \(selected.count) 项").font(.subheadline.bold()).foregroundColor(theme.text)
            Button("全选本页") {
                selected.formUnion(items.map { $0.id })
            }.font(.caption).foregroundColor(theme.accent)
            Button("全不选") { selected.removeAll() }.font(.caption).foregroundColor(theme.muted)
            Spacer()
            if !selected.isEmpty {
                Button {
                    let arr = Array(selected)
                    let firstTitle = items.first { selected.contains($0.id) }?.title ?? ""
                    confirmDelete(ids: arr, title: arr.count > 1 ? "\(arr.count) 个选中项（参考：\(firstTitle)）" : firstTitle)
                } label: {
                    Text("删除")
                        .font(.caption.bold())
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(theme.danger.opacity(0.18))
                        .foregroundColor(theme.danger)
                        .clipShape(Capsule())
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(theme.panel2)
    }

    private var pagerBar: some View {
        HStack(spacing: 16) {
            Button("上一页") { goPage(page - 1) }
                .disabled(page <= 1)
                .foregroundColor(page <= 1 ? theme.muted : theme.accent)
            Text("第 \(page) / \(max(1, totalPages)) 页")
                .font(.caption)
                .foregroundColor(theme.muted)
            Button("下一页") { goPage(page + 1) }
                .disabled(page >= totalPages)
                .foregroundColor(page >= totalPages ? theme.muted : theme.accent)
        }
        .padding(.top, 6)
    }

    @ViewBuilder
    private func opsButtons(_ it: LibCard) -> some View {
        if state.canPlay {
            Button("立即播放") { state.play(itemId: it.id) }
        }
        if it.episodeCount > 1 || (it.versionCount > 1) || !(it.versions ?? []).isEmpty {
            Button("剧集 / 多版本选择") { detailLibItem = it }
        }
        if state.canPlay {
            Button("复制 302 播放链接") {
                UIPasteboard.general.string = state.meta.directUrl(id: it.id, fresh: false)
                state.showToast("播放地址已复制")
            }
        }
        if state.isAdmin {
            Button("生成 / 更新 STRM") { makeStrm(it) }
            if let sp = it.strmPath, !sp.isEmpty {
                Button("复制 STRM 路径") {
                    UIPasteboard.general.string = sp
                    state.showToast("STRM 路径已复制")
                }
            }
            Button(selected.contains(it.id) ? "取消选择" : "选择此项") {
                if selected.contains(it.id) { selected.remove(it.id) } else { selected.insert(it.id) }
                selectMode = true
            }
            Button("从影视库移除", role: .destructive) {
                let label = it.mediaType == "tv" && it.episodeCount > 0 ? "\(it.title)（该剧集全部 \(it.episodeCount) 集）" : (it.title.isEmpty ? it.fileName : it.title)
                confirmDelete(ids: [it.id], title: label)
            }
        }
        Button("取消", role: .cancel) {}
    }

    private func handleTap(_ it: LibCard) {
        if selectMode && state.isAdmin {
            if selected.contains(it.id) { selected.remove(it.id) } else { selected.insert(it.id) }
        } else if state.canPlay {
            state.play(itemId: it.id)
        } else {
            opsItem = it
        }
    }

    private func goPage(_ p: Int) {
        guard p >= 1, p <= max(1, totalPages) else { return }
        page = p
        load(reset: false)
    }

    private func resetAndLoad() {
        page = 1
        load(reset: true)
    }

    private func scheduleSearch() {
        Task {
            try? await Task.sleep(nanoseconds: 400_000_000)
            resetAndLoad()
        }
    }

    private func load(reset: Bool, refreshSamePage: Bool = false) {
        if loading && !reset { return }
        loading = true
        errorMsg = ""
        reqId += 1
        let rid = reqId
        let reqPage = reset ? 1 : page

        var qm: [String: String] = ["type": type, "sort": sort, "q": q, "page": String(reqPage), "pageSize": String(pageSize)]
        if !cat.isEmpty { qm["cat"] = cat }
        if !year.isEmpty { qm["year"] = year }
        if !genre.isEmpty { qm["genre"] = genre }
        if !region.isEmpty { qm["region"] = region }
        if !rating.isEmpty { qm["rating"] = rating }

        Task {
            do {
                let resp = try await state.meta.library(qm)
                if rid != reqId { return }
                items = resp.items
                total = resp.total
                totalPages = max(1, resp.totalPages)
                page = resp.page
                counts = resp.counts ?? [:]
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

    private func confirmDelete(ids: [String], title: String) {
        deleteTargetIDs = ids
        deleteTargetTitle = title
        deletePan = false
        showDeleteConfirm = true
    }

    private func performDelete() {
        let ids = deleteTargetIDs
        let dp = deletePan
        Task {
            do {
                try await state.meta.deleteLibraryBatch(ids: ids, deletePan: dp)
                state.showToast("已移除 \(ids.count) 项")
                selected.subtract(ids)
                try? await state.ensureLibStatus(force: true)
                load(reset: false)
            } catch let e as ApiError {
                state.showToast("移除失败：" + e.message)
            } catch {
                state.showToast("移除失败")
            }
        }
    }

    private func makeStrm(_ it: LibCard) {
        Task {
            do {
                _ = try await state.meta.makeStrm(id: it.id)
                state.showToast("STRM 已生成 / 更新")
                load(reset: false)
            } catch let e as ApiError {
                state.showToast("STRM 生成失败：" + e.message)
            } catch { state.showToast("STRM 生成失败") }
        }
    }

    private func mergeVersions() {
        Task {
            do {
                try await state.meta.mergeVersions()
                state.showToast("多版本合并完成")
                load(reset: false)
            } catch let e as ApiError { state.showToast("合并失败：" + e.message) } catch {}
        }
    }

    private func organizeStrm() {
        Task {
            do {
                let r = try await state.meta.organizeStrm()
                state.showToast("STRM 整理完成，更新 \(r.updated) 条")
            } catch let e as ApiError { state.showToast("整理失败：" + e.message) } catch {}
        }
    }
}

struct LibCardCell: View {
    let item: LibCard
    let theme: ThemeColors
    let selectMode: Bool
    let isSelected: Bool
    let onTap: () -> Void
    let onMore: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            GeometryReader { geo in
                ZStack(alignment: .topLeading) {
                    CachedImageView(path: item.poster, contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height)
                        .clipped()
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            BadgeView(text: item.mediaType == "tv" ? "剧集" : "电影", fg: .white, bg: Color.black.opacity(0.62))
                            if item.vote > 0 {
                                BadgeView(text: String(format: "%.1f", item.vote), fg: .black, bg: Color(red: 0.96, green: 0.72, blue: 0.25))
                            }
                            Spacer(minLength: 0)
                            if selectMode {
                                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                    .foregroundColor(isSelected ? theme.accent : .white)
                                    .background(Circle().fill(Color.black.opacity(0.4)))
                            } else if item.versionCount > 1 {
                                BadgeView(text: "多版本 \(item.versionCount)", fg: theme.accent, bg: Color.black.opacity(0.7))
                            }
                        }
                        Spacer(minLength: 0)
                        HStack {
                            if item.mediaType == "tv" && item.episodeCount > 1 {
                                BadgeView(text: "共 \(item.episodeCount) 集", fg: .white, bg: Color.black.opacity(0.7))
                            }
                            if let sp = item.strmPath, !sp.isEmpty {
                                BadgeView(text: "STRM", fg: Color(hex: "#7DD3FC"), bg: Color.black.opacity(0.7))
                            }
                            Spacer(minLength: 0)
                            if !selectMode {
                                Button(action: onMore) {
                                    Image(systemName: "ellipsis")
                                        .font(.system(size: 13, weight: .bold))
                                        .foregroundColor(.white)
                                        .padding(6)
                                        .background(Circle().fill(Color.black.opacity(0.62)))
                                }
                            }
                        }
                    }
                    .padding(5)
                }
                // Progress bar at bottom of poster
                VStack {
                    Spacer()
                    if let prog = progressFraction, prog > 0.01 {
                        GeometryReader { barGeo in
                            ZStack(alignment: .leading) {
                                Rectangle().fill(Color.black.opacity(0.6)).frame(height: 3)
                                Rectangle().fill(theme.accent).frame(width: barGeo.size.width * prog, height: 3)
                            }
                        }
                        .frame(height: 3)
                    }
                }
            }
            .aspectRatio(2/3, contentMode: .fit)
            .background(Color.gray.opacity(0.2))
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(isSelected ? theme.accent : theme.border, lineWidth: isSelected ? 2 : 0.8))

            Text(item.title.isEmpty ? item.fileName : item.title)
                .font(.system(size: 12.5, weight: .medium))
                .lineLimit(1)
                .foregroundColor(theme.text)

            Text(subLine)
                .font(.system(size: 10.5))
                .lineLimit(1)
                .foregroundColor(theme.muted)
        }
        .contentShape(Rectangle())
        .onTapGesture { onTap() }
    }

    private var progressFraction: Double? {
        if item.seriesPct > 0 { return Double(item.seriesPct) / 100.0 }
        if item.duration > 0 && item.playPos > 0 { return min(1, max(0, item.playPos / item.duration)) }
        return nil
    }

    private var subLine: String {
        var parts: [String] = []
        if item.year > 0 { parts.append(String(item.year)) }
        if item.duration > 0 && item.playPos > 30 {
            parts.append("看到 \(Fmt.fmtTime(item.playPos))")
        } else if item.size > 0 {
            parts.append(Fmt.fmtSize(item.size))
        }
        return parts.joined(separator: " · ")
    }
}

struct LibEpisodesVersionsSheet: View {
    let state: AppState
    let card: LibCard
    let theme: ThemeColors

    @Environment(\.dismiss) private var dismiss
    @State private var versions: [LibVersion] = []

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackground(theme: theme)
                List {
                    if !versList.isEmpty {
                        Section(header: Text("多版本（\(versList.count)）")) {
                            ForEach(versList, id: \.id) { v in
                                Button {
                                    dismiss()
                                    state.play(itemId: v.id)
                                } label: {
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(v.fileName).font(.subheadline).foregroundColor(theme.text).lineLimit(2)
                                        HStack(spacing: 8) {
                                            if let r = v.resolution, !r.isEmpty { Text(r) }
                                            if let a = v.audio, !a.isEmpty { Text(a) }
                                            Text(Fmt.fmtSize(v.size))
                                            if v.playPos > 20 { Text("续播 \(Fmt.fmtTime(v.playPos))") }
                                        }
                                        .font(.caption2)
                                        .foregroundColor(theme.muted)
                                    }
                                }
                            }
                        }
                    }
                    if let epIds = card.episodeIds, !epIds.isEmpty {
                        Section(header: Text("剧集（\(epIds.count)）")) {
                            ForEach(Array(epIds.enumerated()), id: \.element) { idx, eid in
                                Button {
                                    dismiss()
                                    state.play(itemId: eid)
                                } label: {
                                    HStack {
                                        Text("第 \(idx + 1) 集")
                                            .foregroundColor(theme.text)
                                        Spacer()
                                        if card.watchedCount > idx {
                                            Image(systemName: "checkmark.circle.fill").foregroundColor(theme.accent)
                                        } else {
                                            Image(systemName: "play.circle").foregroundColor(theme.muted)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if versList.isEmpty && (card.episodeIds ?? []).isEmpty {
                        Text("未找到其它版本或剧集信息")
                            .font(.caption)
                            .foregroundColor(theme.muted)
                    }
                }
                .scrollContentBackground(.hidden)
            }
            .navigationTitle(card.title.isEmpty ? card.fileName : card.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .navigationBarTrailing) { Button("完成") { dismiss() } } }
            .task {
                if let v = card.versions, !v.isEmpty { versions = v }
                else { versions = (try? await state.meta.versions(id: card.id)) ?? [] }
            }
        }
    }

    private var versList: [LibVersion] { versions }
}

struct LibraryFilterSheet: View {
    let state: AppState
    let onApply: (String, String, String, String, String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var year: String
    @State private var genre: String
    @State private var region: String
    @State private var rating: String
    @State private var sort: String

    init(state: AppState, year: String, genre: String, region: String, rating: String, sort: String, onApply: @escaping (String, String, String, String, String) -> Void) {
        self.state = state; self.onApply = onApply
        _year = State(initialValue: year); _genre = State(initialValue: genre)
        _region = State(initialValue: region); _rating = State(initialValue: rating); _sort = State(initialValue: sort)
    }

    private var theme: ThemeColors { state.theme }

    private var years: [(String, String)] {
        let cur = Calendar.current.component(.year, from: Date())
        var list: [(String, String)] = [("", "全部年度")]
        for y in stride(from: cur, through: cur - 10, by: -1) { list.append((String(y), "\(y) 年")) }
        list.append(("older", "\(cur - 11) 年以前"))
        return list
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AppBackground(theme: theme)
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        group("年度", years, $year)
                        group("类型", LIB_GENRES, $genre)
                        group("地区", LIB_REGIONS, $region)
                        group("评分", LIB_RATINGS, $rating)
                        group("排序", LIB_SORTS, $sort)
                    }
                    .padding(16)
                }
            }
            .navigationTitle("影视库筛选")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    Button("重置") { year = ""; genre = ""; region = ""; rating = ""; sort = "added" }
                        .foregroundColor(theme.accent)
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("确定") { onApply(year, genre, region, rating, sort.isEmpty ? "added" : sort); dismiss() }
                        .foregroundColor(theme.accent).bold()
                }
            }
        }
        .presentationDetents([.large])
    }

    private func group(_ title: String, _ opts: [(String, String)], _ sel: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.subheadline.bold()).foregroundColor(theme.text)
            FlowChipsView(options: opts, selected: sel, theme: theme)
        }
    }
}
