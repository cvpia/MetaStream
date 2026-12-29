import SwiftUI

struct SearchView: View {
    @ObservedObject var state: AppState
    @Environment(\.dismiss) private var dismiss

    @State private var q = ""
    @State private var searching = false
    @State private var resp: SearchResponse?
    @State private var debounceTask: Task<Void, Never>?
    @FocusState private var focused: Bool

    private var theme: ThemeColors { state.theme }

    var body: some View {
        ZStack {
            AppBackground(theme: theme)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 18) {
                    HStack(spacing: 10) {
                        HStack(spacing: 8) {
                            Image(systemName: "magnifyingglass").foregroundColor(theme.muted)
                            TextField("搜索 TMDB / 豆瓣电影、剧集…", text: $q)
                                .focused($focused)
                                .submitLabel(.search)
                                .onSubmit { runSearch() }
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .foregroundColor(theme.text)
                            if !q.isEmpty {
                                Button { q = "" } label: { Image(systemName: "xmark.circle.fill").foregroundColor(theme.muted) }
                            }
                        }
                        .padding(11)
                        .background(theme.panel2)
                        .clipShape(RoundedRectangle(cornerRadius: 11))
                        .overlay(RoundedRectangle(cornerRadius: 11).stroke(theme.border, lineWidth: 1))
                    }
                    .padding(.horizontal, 14)
                    .padding(.top, 10)

                    if searching {
                        HStack { Spacer(); ProgressView("正在搜索…").tint(theme.accent); Spacer() }.padding(.top, 30)
                    } else if q.trimmingCharacters(in: .whitespaces).isEmpty {
                        EmptyStateView(theme: theme, icon: "magnifyingglass", title: "输入片名开始搜索", message: "同时检索 TMDB 与豆瓣资源")
                    } else if let resp {
                        if let err = resp.tmdb.error, !err.isEmpty {
                            sectionHeader("TMDB", count: 0)
                            Text(err).font(.caption).foregroundColor(theme.warn).padding(.horizontal, 14)
                        }
                        if !resp.tmdb.items.isEmpty {
                            sectionHeader("TMDB", count: resp.tmdb.total)
                            gridSection(resp.tmdb.items)
                        }
                        if let err = resp.douban.error, !err.isEmpty {
                            sectionHeader("豆瓣", count: 0)
                            Text(err).font(.caption).foregroundColor(theme.warn).padding(.horizontal, 14)
                        }
                        if !resp.douban.items.isEmpty {
                            sectionHeader("豆瓣", count: resp.douban.total)
                            gridSection(resp.douban.items)
                        }
                        if resp.tmdb.items.isEmpty && resp.douban.items.isEmpty {
                            EmptyStateView(theme: theme, icon: "film", title: "未找到相关影片", message: "换个关键词试试")
                        }
                    }
                }
                .padding(.bottom, 24)
            }
        }
        .navigationTitle("搜索")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: q) { _ in
            debounceTask?.cancel()
            debounceTask = Task {
                try? await Task.sleep(nanoseconds: 450_000_000)
                if !Task.isCancelled { runSearch() }
            }
        }
        .onAppear {
            Task {
                try? await state.ensureLibStatus()
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { focused = true }
        }
    }

    private func sectionHeader(_ title: String, count: Int) -> some View {
        HStack(spacing: 8) {
            Text(title).font(.system(size: 16, weight: .bold)).foregroundColor(theme.text)
            Text("\(count) 部").font(.caption).foregroundColor(theme.muted)
            Spacer()
        }
        .padding(.horizontal, 14)
        .padding(.top, 4)
    }

    private func gridSection(_ rawItems: [UnifiedItem]) -> some View {
        let items = marked(rawItems)
        return LazyVGrid(columns: [GridItem(.adaptive(minimum: 112, maximum: 165), spacing: 12)], spacing: 12) {
                ForEach(items) { item in
                    Button {
                        pushDetail(item)
                    } label: {
                        PosterCard(item: item, theme: theme)
                    }
                    .buttonStyle(.plain)
                }
        }
        .padding(.horizontal, 14)
    }

    private func marked(_ raw: [UnifiedItem]) -> [UnifiedItem] {
        var arr = raw
        state.markInLibrary(&arr)
        return arr
    }

    private func pushDetail(_ item: UnifiedItem) {
        // Push onto whichever stack is currently active (Search lives inside one of the three stacks).
        if state.selectedTab == 0 { state.discoverPath.append(AppRoute.detail(source: item.source, type: item.mediaType, id: String(item.id))) }
        else if state.selectedTab == 1 { state.libraryPath.append(AppRoute.detail(source: item.source, type: item.mediaType, id: String(item.id))) }
        else { state.settingsPath.append(AppRoute.detail(source: item.source, type: item.mediaType, id: String(item.id))) }
    }

    private func runSearch() {
        let query = q.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { resp = nil; searching = false; return }
        searching = true
        Task {
            do {
                let r = try await state.meta.search(query)
                if query == self.q.trimmingCharacters(in: .whitespacesAndNewlines) {
                    self.resp = r
                }
            } catch let e as ApiError {
                state.showToast(e.message)
            } catch { }
            searching = false
        }
    }
}
