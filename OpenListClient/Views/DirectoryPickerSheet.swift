import SwiftUI

struct DirectoryPickerSheet: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let initialPath: String
    let title: String
    let excludedPaths: Set<String>
    let sourceCryptRemoteID: UUID?
    let onSelect: (String) -> Void

    @State private var currentPath: String
    @State private var subdirs: [String] = []
    @State private var isLoading: Bool = false
    @State private var loadGeneration: Int = 0
    @State private var errorMessage: String?

    init(
        server: ServerConfig,
        initialPath: String,
        title: String = "选择目标目录",
        excludedPaths: Set<String> = [],
        sourceCryptRemoteID: UUID? = nil,
        onSelect: @escaping (String) -> Void
    ) {
        self.server = server
        self.initialPath = PathUtils.normalizePath(initialPath)
        self.title = title
        self.excludedPaths = Set(excludedPaths.map { PathUtils.normalizePath($0) })
        self.sourceCryptRemoteID = sourceCryptRemoteID
        self.onSelect = onSelect
        _currentPath = State(initialValue: PathUtils.normalizePath(initialPath))
    }

    private var currentCryptRemoteID: UUID? {
        appState.matchingCryptRemoteProfile(serverID: server.id, path: currentPath)?.id
    }

    private var crossesCryptBoundary: Bool {
        sourceCryptRemoteID != currentCryptRemoteID
    }

    private var isSameDirectory: Bool {
        currentPath == initialPath
    }

    private func isExcluded(_ candidatePath: String) -> Bool {
        let normalized = PathUtils.normalizePath(candidatePath)
        return excludedPaths.contains { excluded in
            normalized == excluded || (excluded == "/" ? true : normalized.hasPrefix(excluded + "/"))
        }
    }

    private var isExcludedDestination: Bool {
        isExcluded(currentPath)
    }

    private var canMoveHere: Bool {
        !isLoading && errorMessage == nil && !isSameDirectory && !isExcludedDestination && !crossesCryptBoundary
    }

    private var destinationHint: String? {
        if crossesCryptBoundary {
            return "禁止跨越加密远端与明文/其他加密边界移动，请在同一加密远端或通过 Crypt 挂载点操作。"
        }
        if isExcludedDestination {
            return "不能将文件夹移动到自身或其子目录中。"
        }
        if isSameDirectory {
            return "当前已在源目录，请选择其他目标目录。"
        }
        return nil
    }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                List {
                    Section {
                        Text(currentPath)
                            .font(.caption.monospaced())
                            .foregroundColor(.secondary)
                        if currentPath != PathUtils.normalizePath(server.rootPath) && currentPath != "/" {
                            Button {
                                currentPath = PathUtils.parentDirectory(of: currentPath)
                                Task { await loadDirs() }
                            } label: {
                                Label("返回上一级", systemImage: "arrow.up.left")
                            }
                        }
                    } header: {
                        Text("当前路径")
                    } footer: {
                        if let destinationHint {
                            Text(destinationHint)
                                .foregroundColor(crossesCryptBoundary || isExcludedDestination ? .red : .secondary)
                        }
                    }

                    Section("子目录") {
                        if isLoading {
                            HStack {
                                Spacer()
                                ProgressView()
                                Spacer()
                            }
                        } else if let errorMessage {
                            Text(errorMessage)
                                .font(.caption)
                                .foregroundColor(.red)
                        } else if subdirs.isEmpty {
                            Text("此目录下没有子文件夹")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        } else {
                            ForEach(subdirs, id: \.self) { name in
                                let childPath = PathUtils.join(directory: currentPath, name: name)
                                let blocked = isExcluded(childPath)
                                Button {
                                    currentPath = childPath
                                    Task { await loadDirs() }
                                } label: {
                                    HStack {
                                        Label(name, systemImage: "folder.fill")
                                        if blocked {
                                            Spacer()
                                            Text("待移动项")
                                                .font(.caption2)
                                                .foregroundColor(.secondary)
                                        }
                                    }
                                }
                                .disabled(blocked)
                            }
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .scrollContentBackground(.hidden)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("移动到此处") {
                        onSelect(currentPath)
                        dismiss()
                    }
                    .fontWeight(.semibold)
                    .disabled(!canMoveHere)
                }
            }
            .task {
                await loadDirs()
            }
        }
    }

    private func loadDirs() async {
        guard let api = appState.api(for: server) else { return }
        loadGeneration += 1
        let gen = loadGeneration
        let targetPath = currentPath
        isLoading = true
        errorMessage = nil
        defer {
            if gen == loadGeneration {
                isLoading = false
            }
        }
        do {
            let result = try await api.listSubdirectories(
                path: targetPath,
                password: appState.folderPassword(serverID: server.id, path: targetPath)
            )
            guard gen == loadGeneration else { return }
            subdirs = result
        } catch {
            guard gen == loadGeneration else { return }
            errorMessage = error.localizedDescription
            subdirs = []
        }
    }
}
