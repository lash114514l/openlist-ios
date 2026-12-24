import SwiftUI
import UIKit

struct TextPreviewView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let filePath: String
    let object: OpenListObject
    let directURLOverride: URL?
    let localFileURL: URL?

    @State private var rawContent: String = ""
    @State private var displayContent: String = ""
    @State private var cachedLines: [String] = []
    @State private var matchingLineIndices: Set<Int> = []
    @State private var encodingName: String = "UTF-8"
    @State private var isTruncated: Bool = false
    @State private var isLoading: Bool = true
    @State private var errorMessage: String?
    @State private var showLineNumbers: Bool = true
    @State private var wrapLines: Bool = true
    @State private var prettyJSON: Bool = true
    @State private var renderMarkdown: Bool = false
    @State private var fontSize: CGFloat = 13
    @State private var searchQuery: String = ""
    @State private var resolvedShareURL: URL?
    @State private var shareURLHadArchivePassword: Bool = false
    @State private var showShare: Bool = false
    @State private var toastMessage: String?
    @State private var activeLoadTask: Task<Void, Never>?
    @State private var searchTask: Task<Void, Never>?

    private let directLimitBytes: Int64 = 2 * 1024 * 1024
    private let previewChunkBytes: Int = 512 * 1024

    init(
        server: ServerConfig,
        filePath: String,
        object: OpenListObject,
        directURLOverride: URL? = nil,
        localFileURL: URL? = nil
    ) {
        self.server = server
        self.filePath = filePath
        self.object = object
        self.directURLOverride = directURLOverride
        self.localFileURL = localFileURL
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                if isLoading {
                    VStack(spacing: 12) {
                        ProgressView()
                        Text("正在读取文本...")
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                    }
                    .padding(.horizontal, 26)
                    .padding(.vertical, 22)
                    .adaptiveGlassRect(cornerRadius: 20)
                } else if let errorMessage {
                    EmptyStateView(
                        systemImage: "exclamationmark.triangle",
                        title: "无法预览",
                        description: errorMessage,
                        actionTitle: "重试",
                        action: { startLoad(allowFullLargeFile: false) }
                    )
                } else {
                    VStack(spacing: 0) {
                        metaStatusBar

                        if renderMarkdown && object.isMarkdown {
                            markdownRenderedView
                        } else {
                            codeOrTextBody
                        }
                    }
                }

                if let toastMessage {
                    VStack {
                        Spacer()
                        Text(toastMessage)
                            .font(.subheadline.weight(.medium))
                            .foregroundColor(.white)
                            .padding(.horizontal, 18)
                            .padding(.vertical, 10)
                            .adaptiveGlassCapsule(tint: .black.opacity(0.45), clear: true)
                            .padding(.bottom, 26)
                    }
                    .transition(.opacity)
                }
            }
            .navigationTitle(object.name)
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $searchQuery, prompt: "文内搜索")
            .onChange(of: searchQuery) { _, _ in
                scheduleSearchUpdate()
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") {
                        activeLoadTask?.cancel()
                        searchTask?.cancel()
                        dismiss()
                    }
                }
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    if object.isMarkdown {
                        Button {
                            withAnimation(.easeInOut(duration: 0.18)) {
                                renderMarkdown.toggle()
                            }
                        } label: {
                            Image(systemName: renderMarkdown ? "chevron.left.forwardslash.chevron.right" : "doc.richtext")
                        }
                    }

                    Menu {
                        if object.isJSON && !isTruncated {
                            Button {
                                prettyJSON.toggle()
                                Task { await refreshDisplayContent() }
                            } label: {
                                Label(prettyJSON ? "显示原始 JSON" : "格式化美化 JSON", systemImage: "curlybraces")
                            }
                        }
                        if object.isMarkdown {
                            Button {
                                renderMarkdown.toggle()
                            } label: {
                                Label(renderMarkdown ? "切换为源码视图" : "切换为排版预览", systemImage: "doc.richtext")
                            }
                        }
                        Divider()
                        Button {
                            showLineNumbers.toggle()
                        } label: {
                            Label(showLineNumbers ? "隐藏行号" : "显示行号", systemImage: "list.number")
                        }
                        Button {
                            wrapLines.toggle()
                        } label: {
                            Label(wrapLines ? "取消自动换行" : "开启自动换行", systemImage: "text.word.spacing")
                        }
                        ControlGroup("字号") {
                            Button { fontSize = max(10, fontSize - 1.5) } label: { Label("缩小", systemImage: "textformat.size.smaller") }
                            Button { fontSize = min(26, fontSize + 1.5) } label: { Label("放大", systemImage: "textformat.size.larger") }
                        }
                        Divider()
                        Button {
                            UIPasteboard.general.string = displayContent
                            showToast(isTruncated ? "已复制当前预览内容" : "已复制全部文本")
                        } label: {
                            Label(isTruncated ? "复制当前预览内容" : "复制全文", systemImage: "doc.on.doc")
                        }
                        if resolvedShareURL != nil {
                            Button {
                                if shareURLHadArchivePassword {
                                    showToast("分享链接已自动移除压缩包密码参数")
                                }
                                showShare = true
                            } label: {
                                Label("分享文件", systemImage: "square.and.arrow.up")
                            }
                        }
                        if isTruncated {
                            Button {
                                startLoad(allowFullLargeFile: true)
                            } label: {
                                Label("强行加载完整文件", systemImage: "arrow.down.doc")
                            }
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                }
            }
            .sheet(isPresented: $showShare) {
                if let url = resolvedShareURL {
                    ActivityShareSheet(items: [PathUtils.sanitizedShareURL(url)])
                }
            }
            .onAppear {
                fontSize = CGFloat(appState.textPreviewFontSize)
                wrapLines = appState.textPreviewWrapLines
                renderMarkdown = object.isMarkdown
                startLoad(allowFullLargeFile: false)
            }
            .onDisappear {
                activeLoadTask?.cancel()
                activeLoadTask = nil
                searchTask?.cancel()
                searchTask = nil
            }
        }
    }

    private var metaStatusBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                badgePill(encodingName, icon: "character.book.closed")
                badgePill("\(cachedLines.count) 行", icon: "list.bullet")
                if object.size > 0 {
                    badgePill(Formatters.byteCount(object.size), icon: "internaldrive")
                }
                if !searchQuery.trimmingCharacters(in: .whitespaces).isEmpty {
                    badgePill("匹配 \(matchingLineIndices.count) 行", icon: "magnifyingglass", tint: .cyan)
                }
                if isTruncated {
                    Button {
                        startLoad(allowFullLargeFile: true)
                    } label: {
                        badgePill("已截断前 512 KB · 点此加载全部", icon: "exclamationmark.circle.fill", tint: .orange)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
        }
    }

    private func badgePill(_ text: String, icon: String, tint: Color? = nil) -> some View {
        Label(text, systemImage: icon)
            .font(.caption2.weight(.medium).monospacedDigit())
            .foregroundColor(tint ?? .secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .adaptiveGlassCapsule(tint: tint?.opacity(0.18))
    }

    private var markdownRenderedView: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                MarkdownDocumentView(markdown: rawContent, baseFontSize: fontSize + 2)
            }
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .specularCard(cornerRadius: 20)
            .padding(.horizontal, 14)
            .padding(.bottom, 24)
        }
        .adaptiveSoftScrollEdge()
    }

    private var codeOrTextBody: some View {
        let isMono = object.isCode || object.isJSON || object.isPlist

        return ScrollView([.vertical, wrapLines ? [] : .horizontal]) {
            LazyVStack(alignment: .leading, spacing: 2) {
                ForEach(cachedLines.indices, id: \.self) { idx in
                    let line = cachedLines[idx]
                    let isMatch = matchingLineIndices.contains(idx)
                    HStack(alignment: .top, spacing: 10) {
                        if showLineNumbers {
                            Text("\(idx + 1)")
                                .font(.system(size: max(9, fontSize - 2), design: .monospaced))
                                .foregroundColor(.secondary.opacity(0.6))
                                .frame(minWidth: 34, alignment: .trailing)
                                .fixedSize(horizontal: true, vertical: false)
                        }

                        Text(line.isEmpty ? " " : line)
                            .font(.system(size: fontSize, design: isMono ? .monospaced : .default))
                            .foregroundColor(.primary)
                            .textSelection(.enabled)
                            .fixedSize(horizontal: !wrapLines, vertical: true)
                    }
                    .padding(.vertical, 1)
                    .padding(.horizontal, 6)
                    .frame(maxWidth: wrapLines ? .infinity : nil, alignment: .leading)
                    .background(isMatch ? Color.yellow.opacity(0.24) : Color.clear)
                }
            }
            .padding(.vertical, 10)
            .padding(.horizontal, 8)
            .specularCard(cornerRadius: 16)
            .padding(.horizontal, 12)
            .padding(.bottom, 24)
        }
        .adaptiveSoftScrollEdge()
    }

    private func startLoad(allowFullLargeFile: Bool) {
        activeLoadTask?.cancel()
        activeLoadTask = Task {
            await loadContent(allowFullLargeFile: allowFullLargeFile)
        }
    }

    private func loadContent(allowFullLargeFile: Bool) async {
        isLoading = true
        errorMessage = nil
        isTruncated = false
        defer {
            if !Task.isCancelled {
                isLoading = false
            }
        }

        // 1. Local file (offline or cached) — chunk large files unless user opted in
        if let localURL = localFileURL ?? OfflineManager.shared.localURL(serverID: server.id, path: filePath) {
            shareURLHadArchivePassword = false
            resolvedShareURL = localURL
            let limit = allowFullLargeFile ? nil : (directLimitBytes > 0 ? previewChunkBytes : nil)
            let directLimit = directLimitBytes
            let loadResult = await Task.detached(priority: .userInitiated) { () -> Result<(Data, Bool), Error> in
                do {
                    let attrs = try FileManager.default.attributesOfItem(atPath: localURL.path)
                    let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
                    if let limit, size > directLimit {
                        let handle = try FileHandle(forReadingFrom: localURL)
                        defer { try? handle.close() }
                        let chunk = try handle.read(upToCount: limit) ?? Data()
                        return .success((chunk, size > Int64(chunk.count)))
                    }
                    let data = try Data(contentsOf: localURL)
                    return .success((data, false))
                } catch {
                    return .failure(error)
                }
            }.value
            guard !Task.isCancelled else { return }
            switch loadResult {
            case .success(let (data, truncated)):
                await applyLoadedData(data, truncated: truncated)
            case .failure(let error):
                errorMessage = "读取本地文件失败：\(error.localizedDescription)"
            }
            return
        }

        // 2. Direct rclone Crypt decryption when inside a Crypt drive.
        if directURLOverride == nil, let ctx = appState.cryptContext(for: server, path: filePath) {
            shareURLHadArchivePassword = false
            resolvedShareURL = nil
            let useRange = !allowFullLargeFile && (object.size <= 0 || object.size > directLimitBytes)
            let maxBytes = useRange ? previewChunkBytes : 20 * 1024 * 1024
            do {
                let data = try await CryptLocalProxyServer.shared.fetchDecryptedData(
                    server: ctx.server,
                    adminToken: ctx.adminToken,
                    virtualPath: filePath,
                    filename: object.name,
                    profile: ctx.profile,
                    password: ctx.password,
                    salt: ctx.salt,
                    maxBytes: maxBytes
                )
                guard !Task.isCancelled else { return }
                let truncated: Bool
                if object.size > 0 {
                    truncated = object.size > Int64(data.count)
                } else {
                    truncated = data.count >= maxBytes
                }
                await applyLoadedData(data, truncated: truncated)
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                errorMessage = "解密加载失败：\(error.localizedDescription)"
            }
            return
        }

        // 3. Remote fetch
        guard let baseURL = server.baseURL, let api = appState.api(for: server) else {
            errorMessage = "服务器地址无效。"
            return
        }

        var targetURL = directURLOverride
        if targetURL == nil {
            let folderPwd = appState.folderPassword(serverID: server.id, path: PathUtils.parentDirectory(of: filePath))
            if let info = try? await api.getFile(path: filePath, password: folderPwd), !info.rawURL.isEmpty {
                targetURL = PathUtils.resolveMediaURL(info.rawURL, serverBase: baseURL)
            }
            guard !Task.isCancelled else { return }
        }
        if targetURL == nil {
            targetURL = PathUtils.directDownloadURL(base: baseURL, path: filePath, sign: object.sign.isEmpty ? nil : object.sign)
        }
        guard !Task.isCancelled else { return }
        guard let url = targetURL else {
            errorMessage = "无法解析文件地址。"
            return
        }
        shareURLHadArchivePassword = PathUtils.containsArchivePassword(url)
        resolvedShareURL = PathUtils.sanitizedShareURL(url)

        do {
            // Also use ranged fetch when object.size is unknown (<= 0) to protect against huge files.
            let useRange = !allowFullLargeFile && (object.size <= 0 || object.size > directLimitBytes)
            if useRange {
                let result = try await api.fetchRangeBytes(from: url, maxBytes: previewChunkBytes)
                guard !Task.isCancelled else { return }
                await applyLoadedData(result.data, truncated: result.isTruncated)
            } else {
                let data = try await api.downloadData(from: url)
                guard !Task.isCancelled else { return }
                await applyLoadedData(data, truncated: false)
            }
        } catch is CancellationError {
            return
        } catch {
            guard !Task.isCancelled else { return }
            errorMessage = "加载失败：\(error.localizedDescription)"
        }
    }

    private func applyLoadedData(_ data: Data, truncated: Bool) async {
        isTruncated = truncated
        if object.isPlist,
           let obj = try? PropertyListSerialization.propertyList(from: data, options: [], format: nil),
           let xmlData = try? PropertyListSerialization.data(fromPropertyList: obj, format: .xml, options: 0),
           let xml = String(data: xmlData, encoding: .utf8) {
            rawContent = xml
            encodingName = "PLIST XML"
            await refreshDisplayContent()
            return
        }

        let decoded = await Task.detached(priority: .userInitiated) {
            TextEncodingDetector.decode(data, isTruncated: truncated)
        }.value
        guard !Task.isCancelled else { return }
        guard let decoded else {
            errorMessage = "未能识别该文件的文本编码（可能是二进制文件）。"
            return
        }
        rawContent = decoded.text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        encodingName = decoded.encodingName
        await refreshDisplayContent()
    }

    private func refreshDisplayContent() async {
        let shouldPretty = object.isJSON && prettyJSON && !isTruncated
        let source = rawContent
        let (formatted, splitLines) = await Task.detached(priority: .userInitiated) { () -> (String, [String]) in
            var output = source
            if shouldPretty,
               let data = source.data(using: .utf8),
               let json = try? JSONSerialization.jsonObject(with: data),
               let pretty = try? JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys]),
               let str = String(data: pretty, encoding: .utf8) {
                output = str
            }
            return (output, output.components(separatedBy: "\n"))
        }.value
        guard !Task.isCancelled else { return }
        displayContent = formatted
        cachedLines = splitLines
        scheduleSearchUpdate()
    }

    private func scheduleSearchUpdate() {
        searchTask?.cancel()
        let q = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else {
            matchingLineIndices = []
            return
        }
        let lines = cachedLines
        searchTask = Task {
            let matches = await Task.detached(priority: .userInitiated) { () -> Set<Int> in
                var result = Set<Int>()
                for idx in lines.indices {
                    if Task.isCancelled { return [] }
                    if lines[idx].localizedCaseInsensitiveContains(q) {
                        result.insert(idx)
                    }
                }
                return result
            }.value
            guard !Task.isCancelled else { return }
            matchingLineIndices = matches
        }
    }

    private func showToast(_ text: String) {
        withAnimation { toastMessage = text }
        Task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            withAnimation {
                if toastMessage == text { toastMessage = nil }
            }
        }
    }
}

/// Lightweight structured Markdown renderer using pure SwiftUI (headings, code blocks, quotes, lists, inline styling).
private struct MarkdownDocumentView: View {
    let markdown: String
    let baseFontSize: CGFloat

    @State private var blocks: [Block] = []

    private enum Block: Identifiable, Sendable {
        case heading(id: Int, level: Int, text: String)
        case code(id: Int, language: String, body: String)
        case quote(id: Int, text: String)
        case bullet(id: Int, text: String)
        case divider(id: Int)
        case paragraph(id: Int, text: String)

        var id: Int {
            switch self {
            case .heading(let id, _, _),
                 .code(let id, _, _),
                 .quote(let id, _),
                 .bullet(let id, _),
                 .divider(let id),
                 .paragraph(let id, _):
                return id
            }
        }
    }

    nonisolated private static func parseBlocks(_ markdown: String) -> [Block] {
        var result: [Block] = []
        let lines = markdown.components(separatedBy: "\n")
        var i = 0
        var nextID = 0
        var paragraphBuffer: [String] = []

        func flushParagraph() {
            guard !paragraphBuffer.isEmpty else { return }
            result.append(.paragraph(id: nextID, text: paragraphBuffer.joined(separator: "\n")))
            nextID += 1
            paragraphBuffer.removeAll()
        }

        while i < lines.count {
            let line = lines[i]
            let trimmed = line.trimmingCharacters(in: .whitespaces)

            if trimmed.hasPrefix("```") {
                flushParagraph()
                let lang = String(trimmed.dropFirst(3)).trimmingCharacters(in: .whitespaces)
                var codeLines: [String] = []
                i += 1
                while i < lines.count && !lines[i].trimmingCharacters(in: .whitespaces).hasPrefix("```") {
                    codeLines.append(lines[i])
                    i += 1
                }
                result.append(.code(id: nextID, language: lang, body: codeLines.joined(separator: "\n")))
                nextID += 1
                i += 1
                continue
            }

            if trimmed.isEmpty {
                flushParagraph()
                i += 1
                continue
            }

            if trimmed == "---" || trimmed == "***" || trimmed == "___" {
                flushParagraph()
                result.append(.divider(id: nextID))
                nextID += 1
                i += 1
                continue
            }

            if trimmed.hasPrefix("#") {
                let hashes = trimmed.prefix(while: { $0 == "#" }).count
                if hashes >= 1 && hashes <= 6 && trimmed.dropFirst(hashes).first == " " {
                    flushParagraph()
                    let text = String(trimmed.dropFirst(hashes)).trimmingCharacters(in: .whitespaces)
                    result.append(.heading(id: nextID, level: hashes, text: text))
                    nextID += 1
                    i += 1
                    continue
                }
            }

            if trimmed.hasPrefix("> ") || trimmed == ">" {
                flushParagraph()
                let text = String(trimmed.dropFirst(1)).trimmingCharacters(in: .whitespaces)
                result.append(.quote(id: nextID, text: text))
                nextID += 1
                i += 1
                continue
            }

            if trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") || trimmed.hasPrefix("+ ") {
                flushParagraph()
                result.append(.bullet(id: nextID, text: String(trimmed.dropFirst(2))))
                nextID += 1
                i += 1
                continue
            }

            paragraphBuffer.append(line)
            i += 1
        }
        flushParagraph()
        return result
    }

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 10) {
            ForEach(blocks) { block in
                blockView(block)
            }
        }
        .task(id: markdown) {
            let source = markdown
            let parsed = await Task.detached(priority: .userInitiated) {
                Self.parseBlocks(source)
            }.value
            guard !Task.isCancelled else { return }
            blocks = parsed
        }
    }

    @ViewBuilder
    private func blockView(_ block: Block) -> some View {
        switch block {
        case .heading(_, let level, let text):
            let size: CGFloat = level == 1 ? baseFontSize + 9 : (level == 2 ? baseFontSize + 5 : baseFontSize + 2)
            Text(inlineMarkdown(text))
                .font(.system(size: size, weight: .bold))
                .padding(.top, level == 1 ? 6 : 3)
                .textSelection(.enabled)
        case .code(_, let language, let bodyText):
            VStack(alignment: .leading, spacing: 4) {
                if !language.isEmpty {
                    Text(language.uppercased())
                        .font(.caption2.bold())
                        .foregroundColor(.secondary)
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    Text(bodyText)
                        .font(.system(size: max(11, baseFontSize - 2), design: .monospaced))
                        .textSelection(.enabled)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.primary.opacity(0.06))
            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
        case .quote(_, let text):
            HStack(alignment: .top, spacing: 10) {
                RoundedRectangle(cornerRadius: 2)
                    .fill(Color.accentColor.opacity(0.65))
                    .frame(width: 3)
                Text(inlineMarkdown(text))
                    .font(.system(size: baseFontSize - 1))
                    .foregroundColor(.secondary)
                    .textSelection(.enabled)
            }
            .padding(.vertical, 2)
        case .bullet(_, let text):
            HStack(alignment: .top, spacing: 8) {
                Text("•")
                    .font(.system(size: baseFontSize, weight: .bold))
                    .foregroundColor(.accentColor)
                Text(inlineMarkdown(text))
                    .font(.system(size: baseFontSize))
                    .textSelection(.enabled)
            }
        case .divider:
            Divider().padding(.vertical, 4)
        case .paragraph(_, let text):
            Text(inlineMarkdown(text))
                .font(.system(size: baseFontSize))
                .textSelection(.enabled)
        }
    }

    private func inlineMarkdown(_ text: String) -> AttributedString {
        if let attr = try? AttributedString(
            markdown: text,
            options: AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        ) {
            return attr
        }
        return AttributedString(text)
    }
}
