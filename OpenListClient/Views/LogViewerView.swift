import SwiftUI
import UIKit
import Combine

struct LogViewerView: View {
    @State private var entries: [AppLogEntry] = []
    @State private var cachedCategories: [String] = ["全部"]
    @State private var cachedFilteredEntries: [AppLogEntry] = []
    @State private var selectedLevel: AppLogLevel? = nil
    @State private var selectedCategory: String = "全部"
    @State private var searchText: String = ""
    @State private var shareItem: ShareSheetItem?
    @State private var toastMessage: String?

    private let logUpdatePublisher = NotificationCenter.default
        .publisher(for: AppLogger.didUpdateNotification)
        .throttle(for: .milliseconds(250), scheduler: RunLoop.main, latest: true)

    private func recomputeCaches() {
        let unique = Set(entries.map(\.category)).sorted()
        cachedCategories = ["全部"] + unique
        if selectedCategory != "全部" && !unique.contains(selectedCategory) {
            selectedCategory = "全部"
        }
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        cachedFilteredEntries = entries.reversed().filter { entry in
            if let selectedLevel, entry.level != selectedLevel { return false }
            if selectedCategory != "全部", entry.category != selectedCategory { return false }
            if !q.isEmpty {
                return entry.message.lowercased().contains(q)
                    || entry.category.lowercased().contains(q)
                    || entry.level.rawValue.lowercased().contains(q)
            }
            return true
        }
    }

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            VStack(spacing: 0) {
                filterBar

                if cachedFilteredEntries.isEmpty {
                    EmptyStateView(
                        systemImage: "doc.text.magnifyingglass",
                        title: "暂无日志",
                        description: "复现操作（如打开「最近」、加载封面、播放视频）后即可在此查看详细诊断信息。"
                    )
                } else {
                    List {
                        ForEach(cachedFilteredEntries) { entry in
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 6) {
                                    Text(entry.level.rawValue)
                                        .font(.caption2.bold().monospaced())
                                        .foregroundColor(color(for: entry.level))
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 1)
                                        .background(color(for: entry.level).opacity(0.16))
                                        .clipShape(Capsule())

                                    Text(entry.category)
                                        .font(.caption2.weight(.semibold))
                                        .foregroundColor(.accentColor)

                                    Spacer()

                                    Text(AppLogger.formatTimestamp(entry.timestamp))
                                        .font(.caption2.monospacedDigit())
                                        .foregroundColor(.secondary)
                                }

                                Text(entry.message)
                                    .font(.caption.monospaced())
                                    .foregroundColor(.primary)
                                    .textSelection(.enabled)
                            }
                            .padding(.vertical, 2)
                        }
                    }
                    .listStyle(.insetGrouped)
                    .scrollContentBackground(.hidden)
                }
            }

            if let toastMessage {
                VStack {
                    Spacer()
                    Text(toastMessage)
                        .font(.caption.weight(.medium))
                        .foregroundColor(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .background(Color.black.opacity(0.82), in: Capsule())
                        .shadow(color: .black.opacity(0.22), radius: 8, x: 0, y: 4)
                        .padding(.bottom, 22)
                }
            }
        }
        .navigationTitle("运行日志（\(cachedFilteredEntries.count)）")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $searchText, prompt: "搜索日志内容")
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                Button {
                    let text = cachedFilteredEntries.reversed().map(\.formattedLine).joined(separator: "\n")
                    UIPasteboard.general.string = text
                    showToast("已复制 \(cachedFilteredEntries.count) 条日志")
                } label: {
                    Image(systemName: "doc.on.doc")
                }
                .disabled(cachedFilteredEntries.isEmpty)

                Menu {
                    Button {
                        if let url = AppLogger.shared.fileURLForShare() {
                            shareItem = ShareSheetItem(items: [url])
                        } else {
                            showToast("暂无可导出的日志文件")
                        }
                    } label: {
                        Label("导出日志文件", systemImage: "square.and.arrow.up")
                    }

                    Button {
                        entries = AppLogger.shared.snapshot()
                        recomputeCaches()
                    } label: {
                        Label("刷新", systemImage: "arrow.clockwise")
                    }

                    Divider()

                    Button(role: .destructive) {
                        AppLogger.shared.clear()
                        entries = []
                        recomputeCaches()
                        showToast("已清空日志")
                    } label: {
                        Label("清空日志", systemImage: "trash")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
            }
        }
        .sheet(item: $shareItem) { item in
            ActivityShareSheet(items: item.items)
        }
        .onAppear {
            entries = AppLogger.shared.snapshot()
            recomputeCaches()
        }
        .onReceive(logUpdatePublisher) { _ in
            entries = AppLogger.shared.snapshot()
            recomputeCaches()
        }
        .onChange(of: selectedLevel) { _, _ in recomputeCaches() }
        .onChange(of: selectedCategory) { _, _ in recomputeCaches() }
        .onChange(of: searchText) { _, _ in recomputeCaches() }
    }

    private var filterBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                levelChip(nil, title: "全部级别")
                ForEach(AppLogLevel.allCases) { lvl in
                    levelChip(lvl, title: lvl.rawValue)
                }

                Divider().frame(height: 16)

                ForEach(cachedCategories, id: \.self) { cat in
                    Button {
                        selectedCategory = cat
                    } label: {
                        Text(cat)
                            .font(.caption2.weight(selectedCategory == cat ? .semibold : .medium))
                            .foregroundColor(selectedCategory == cat ? .white : .primary)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .adaptiveGlassCapsule(tint: selectedCategory == cat ? .accentColor : nil, interactive: true)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
        }
    }

    private func levelChip(_ level: AppLogLevel?, title: String) -> some View {
        let selected = selectedLevel == level
        return Button {
            selectedLevel = level
        } label: {
            Text(title)
                .font(.caption2.weight(selected ? .semibold : .medium))
                .foregroundColor(selected ? .white : .primary)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .adaptiveGlassCapsule(
                    tint: selected ? (level.map(color(for:)) ?? .accentColor) : nil,
                    interactive: true
                )
        }
        .buttonStyle(.plain)
    }

    private func color(for level: AppLogLevel) -> Color {
        switch level {
        case .debug: return .secondary
        case .info: return .cyan
        case .warn: return .orange
        case .error: return .red
        }
    }

    private func showToast(_ text: String) {
        withAnimation { toastMessage = text }
        Task {
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            await MainActor.run {
                if toastMessage == text {
                    withAnimation { toastMessage = nil }
                }
            }
        }
    }
}
