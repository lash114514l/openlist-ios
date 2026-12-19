import SwiftUI

struct GlobalSearchView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let startParent: String

    @State private var keyword: String = ""
    @State private var scopeFilter: BrowserFilter = .all
    @State private var searchCurrentSubtreeOnly: Bool = false
    @State private var results: [SearchResultNode] = []
    @State private var totalCount: Int64 = 0
    @State private var currentPage: Int = 1
    @State private var isSearching: Bool = false
    @State private var hasSearched: Bool = false
    @State private var errorMessage: String?

    @State private var galleryPresentation: GalleryPresentation?
    @State private var videoPresentation: VideoPresentation?

    private let pageSize: Int = 60

    private var filteredResults: [SearchResultNode] {
        results.filter { node in
            let obj = node.toObject()
            switch scopeFilter {
            case .all: return true
            case .video: return obj.isVideo
            case .image: return obj.isImage
            case .folder: return obj.isFolder
            }
        }
    }

    private var canLoadMore: Bool {
        Int64(results.count) < totalCount
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                VStack(spacing: 0) {
                    searchControls

                    if isSearching && results.isEmpty {
                        Spacer()
                        VStack(spacing: 12) {
                            ProgressView()
                            Text("正在搜索...")
                                .font(.subheadline)
                                .foregroundColor(.secondary)
                        }
                        .padding(.horizontal, 26)
                        .padding(.vertical, 22)
                        .adaptiveGlassRect(cornerRadius: 20)
                        Spacer()
                    } else if let errorMessage, results.isEmpty {
                        EmptyStateView(
                            systemImage: "magnifyingglass",
                            title: "搜索不可用",
                            description: errorMessage,
                            actionTitle: "重试",
                            action: { Task { await runSearch(reset: true) } }
                        )
                    } else if hasSearched && filteredResults.isEmpty {
                        EmptyStateView(
                            systemImage: "doc.text.magnifyingglass",
                            title: "未找到匹配结果",
                            description: "请换个关键词，或在 OpenList 后台确认已构建搜索索引。"
                        )
                    } else if !hasSearched {
                        EmptyStateView(
                            systemImage: "sparkle.magnifyingglass",
                            title: "全站文件搜索",
                            description: "调用 OpenList /api/fs/search 接口，支持跨目录查找视频、图片与文件夹。"
                        )
                    } else {
                        List {
                            Section {
                                ForEach(filteredResults) { node in
                                    resultRow(for: node)
                                }
                            } header: {
                                Text("找到 \(totalCount) 项，当前展示 \(filteredResults.count) 项")
                            }

                            if canLoadMore {
                                Section {
                                    Button {
                                        Task { await runSearch(reset: false) }
                                    } label: {
                                        HStack {
                                            Spacer()
                                            if isSearching {
                                                ProgressView()
                                            } else {
                                                Text("加载更多")
                                                    .fontWeight(.medium)
                                            }
                                            Spacer()
                                        }
                                    }
                                    .disabled(isSearching)
                                }
                            }
                        }
                        .listStyle(.insetGrouped)
                        .scrollContentBackground(.hidden)
                        .adaptiveSoftScrollEdge()
                    }
                }
            }
            .navigationTitle("全站搜索")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .searchable(text: $keyword, placement: .navigationBarDrawer(displayMode: .always), prompt: "输入文件名关键词")
            .onSubmit(of: .search) {
                Task { await runSearch(reset: true) }
            }
            .fullScreenCover(item: $galleryPresentation) { pres in
                ImageGalleryView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    images: pres.items,
                    startIndex: pres.startIndex
                )
            }
            .fullScreenCover(item: $videoPresentation) { pres in
                VideoPlayerView(
                    server: server,
                    directoryPath: pres.directoryPath,
                    playlist: pres.playlist,
                    startIndex: pres.startIndex
                )
            }
        }
    }

    private var searchControls: some View {
        VStack(spacing: 10) {
            AdaptiveGlassContainer(spacing: 8) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(BrowserFilter.allCases) { f in
                            let selected = scopeFilter == f
                            Button {
                                scopeFilter = f
                            } label: {
                                Text(f.label)
                                    .font(.caption.weight(selected ? .semibold : .medium))
                                    .foregroundColor(selected ? .white : .primary)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 6)
                                    .adaptiveGlassCapsule(tint: selected ? .accentColor : nil, interactive: true)
                            }
                            .buttonStyle(.plain)
                        }

                        Divider().frame(height: 18)

                        Button {
                            searchCurrentSubtreeOnly.toggle()
                        } label: {
                            Label(
                                searchCurrentSubtreeOnly ? "仅当前目录树" : "整个站点",
                                systemImage: searchCurrentSubtreeOnly ? "folder.fill" : "globe"
                            )
                            .font(.caption.weight(.medium))
                            .foregroundColor(.primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .adaptiveGlassCapsule(interactive: true)
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6)
                }
            }
        }
    }

    @ViewBuilder
    private func resultRow(for node: SearchResultNode) -> some View {
        let obj = node.toObject()
        let fullPath = node.fullPath
        if obj.isFolder {
            NavigationLink {
                BrowserView(server: server, path: fullPath)
            } label: {
                rowContent(node: node, object: obj)
            }
        } else {
            Button {
                if obj.isVideo {
                    videoPresentation = VideoPresentation(playlist: [obj], startIndex: 0, directoryPath: node.parent)
                } else if obj.isImage {
                    galleryPresentation = GalleryPresentation(items: [obj], startIndex: 0, directoryPath: node.parent)
                }
            } label: {
                rowContent(node: node, object: obj)
            }
            .buttonStyle(.plain)
        }
    }

    private func rowContent(node: SearchResultNode, object: OpenListObject) -> some View {
        HStack(spacing: 12) {
            FileThumbnailView(
                server: server,
                path: node.fullPath,
                object: object,
                cornerRadius: 8,
                contentMode: .fill,
                showBadges: false
            )
            .frame(width: 48, height: 48)

            VStack(alignment: .leading, spacing: 3) {
                Text(node.name)
                    .font(.subheadline.weight(.medium))
                    .foregroundColor(.primary)
                    .lineLimit(1)
                Text(node.parent)
                    .font(.caption2.monospaced())
                    .foregroundColor(.secondary)
                    .lineLimit(1)
                if !object.isFolder {
                    Text(Formatters.byteCount(node.size))
                        .font(.caption2.monospacedDigit())
                        .foregroundColor(.secondary)
                }
            }
            Spacer()
            if object.isVideo {
                Image(systemName: "play.circle.fill")
                    .foregroundColor(.accentColor)
            } else if object.isImage {
                Image(systemName: "photo")
                    .foregroundColor(.secondary)
            }
        }
        .padding(.vertical, 2)
    }

    private func runSearch(reset: Bool) async {
        let trimmed = keyword.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            return
        }

        if reset {
            currentPage = 1
            results = []
            totalCount = 0
            errorMessage = nil
        } else {
            currentPage += 1
        }

        isSearching = true
        defer {
            isSearching = false
            hasSearched = true
        }

        let parentPath = searchCurrentSubtreeOnly ? startParent : PathUtils.normalizePath(server.rootPath)
        let folderPassword = appState.folderPassword(serverID: server.id, path: parentPath)
        let apiScope: Int = {
            switch scopeFilter {
            case .folder: return 1
            case .video, .image: return 2
            case .all: return 0
            }
        }()

        do {
            let page = try await api.search(
                parent: parentPath,
                keywords: trimmed,
                scope: apiScope,
                page: currentPage,
                perPage: pageSize,
                password: folderPassword
            )
            if reset {
                results = page.content
            } else {
                results.append(contentsOf: page.content)
            }
            totalCount = page.total
        } catch {
            let desc = error.localizedDescription
            if desc.lowercased().contains("index") || desc.contains("500") {
                errorMessage = "\(desc)\n\n提示：请确认 OpenList 后台「设置 → 索引」已启用并完成索引构建。"
            } else {
                errorMessage = desc
            }
        }
    }
}
