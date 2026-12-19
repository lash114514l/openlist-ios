import SwiftUI

struct DirectoryPickerSheet: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let initialPath: String
    let title: String
    let onSelect: (String) -> Void

    @State private var currentPath: String
    @State private var subdirs: [String] = []
    @State private var isLoading: Bool = false
    @State private var loadGeneration: Int = 0
    @State private var errorMessage: String?

    init(server: ServerConfig, initialPath: String, title: String = "选择目标目录", onSelect: @escaping (String) -> Void) {
        self.server = server
        self.initialPath = PathUtils.normalizePath(initialPath)
        self.title = title
        self.onSelect = onSelect
        _currentPath = State(initialValue: PathUtils.normalizePath(initialPath))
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
                                Button {
                                    currentPath = PathUtils.join(directory: currentPath, name: name)
                                    Task { await loadDirs() }
                                } label: {
                                    Label(name, systemImage: "folder.fill")
                                }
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
