import SwiftUI

private struct CryptEditorTarget: Identifiable {
    let id = UUID()
    let server: ServerConfig
    let editing: CryptProfile?
}

struct CryptSettingsView: View {
    @EnvironmentObject private var appState: AppState
    @AppStorage(AppStorageKeys.enableEncryptedVaultIndex) private var enableEncryptedVaultIndex: Bool = true
    @AppStorage(AppStorageKeys.ciphertextCacheCapMB) private var ciphertextCacheCapMB: Int = 512

    @State private var editorTarget: CryptEditorTarget?
    @State private var isImporting: Bool = false
    @State private var testingProfileID: UUID?
    @State private var alertMessage: String?
    @State private var ephemeralCacheBytes: Int64 = 0
    @State private var pinnedCacheBytes: Int64 = 0
    @State private var indexEntryCount: Int = 0
    @State private var indexDiskBytes: Int64 = 0

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            Form {
                Section {
                    Text("开启后，播放视频、看图、抽帧与离线下载将通过管理员 /api/fs/link 获取底层网盘直链（如 Google Drive），在手机本地用 rclone Crypt（XSalsa20-Poly1305 / AES-256-EME）解密，几乎不消耗云服务器与 Cloudflare 流量。")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                    Text("• 密钥仅保存在本机 iOS Keychain，绝不修改服务端任何加密盘参数。\n• 手机需能直连底层网盘（如 www.googleapis.com）；失败时自动回退服务端解密。")
                        .font(.caption2)
                        .foregroundColor(.secondary)
                } header: {
                    Text("工作原理")
                }

                Section {
                    Button {
                        Task { await importFromActiveServer() }
                    } label: {
                        HStack {
                            Label("从当前服务器只读导入加密盘配置", systemImage: "square.and.arrow.down.on.square")
                            Spacer()
                            if isImporting {
                                ProgressView()
                            }
                        }
                    }
                    .disabled(isImporting || appState.activeServer == nil)

                    Button {
                        if let server = appState.activeServer {
                            editorTarget = CryptEditorTarget(server: server, editing: nil)
                        }
                    } label: {
                        Label("手动添加加密直连配置", systemImage: "plus.circle")
                    }
                    .disabled(appState.activeServer == nil)

                    Button {
                        Task {
                            await DirectLinkCache.shared.clearAll()
                            UINotificationFeedbackGenerator().notificationOccurred(.success)
                            alertMessage = "已清空直连链接缓存，下次打开文件将重新获取 Google Drive 直链。"
                        }
                    } label: {
                        Label("清空直连链接缓存", systemImage: "arrow.triangle.2.circlepath")
                    }
                } header: {
                    Text("配置管理")
                }

                Section {
                    Toggle("启用本机加密文件名索引（支持离线毫秒搜索）", isOn: $enableEncryptedVaultIndex)

                    Picker("密文块缓存上限", selection: $ciphertextCacheCapMB) {
                        Text("256 MB").tag(256)
                        Text("512 MB").tag(512)
                        Text("1 GB").tag(1024)
                    }
                    .onChange(of: ciphertextCacheCapMB) { _, _ in
                        Task {
                            await CiphertextBlockStore.shared.pruneIfNeeded()
                            await refreshDataPlaneStats()
                        }
                    }

                    HStack {
                        Text("密文块临时缓存")
                        Spacer()
                        Text(Formatters.byteCount(ephemeralCacheBytes))
                            .foregroundColor(.secondary)
                    }

                    HStack {
                        Text("已固定离线密文块")
                        Spacer()
                        Text(Formatters.byteCount(pinnedCacheBytes))
                            .foregroundColor(.secondary)
                    }

                    HStack {
                        Text("已索引加密条目")
                        Spacer()
                        Text("\(indexEntryCount) 项（\(Formatters.byteCount(indexDiskBytes))）")
                            .foregroundColor(.secondary)
                    }

                    Button("清除密文块临时缓存", role: .destructive) {
                        Task {
                            await CiphertextBlockStore.shared.clearEphemeralCache()
                            await refreshDataPlaneStats()
                            UINotificationFeedbackGenerator().notificationOccurred(.success)
                            alertMessage = "已清除密文块临时缓存。"
                        }
                    }
                    .disabled(ephemeralCacheBytes == 0)

                    Button("清空本地加密索引", role: .destructive) {
                        Task {
                            await EncryptedVaultIndex.shared.clearAll()
                            await refreshDataPlaneStats()
                            UINotificationFeedbackGenerator().notificationOccurred(.success)
                            alertMessage = "已清空本机加密文件名索引。"
                        }
                    }
                    .disabled(indexEntryCount == 0 && indexDiskBytes == 0)
                } header: {
                    Text("统一密文数据面")
                } footer: {
                    Text("浏览和播放加密盘时，已校验的 64 KiB 密文块会持久化在本地（防 iCloud 备份）；若再点击离线下载将直接复用已缓存块。文件名索引经本机 AES-GCM 加密落盘，不会向服务端泄露明文。")
                }

                Section {
                    if appState.cryptProfiles.isEmpty {
                        Text("尚未配置任何本地解密挂载点。")
                            .font(.footnote)
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(appState.cryptProfiles) { profile in
                            let serverName = appState.servers.first(where: { $0.id == profile.serverID })?.displayName ?? "未知服务器"
                            VStack(alignment: .leading, spacing: 8) {
                                HStack {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(profile.normalizedMountPath)
                                            .font(.subheadline.weight(.semibold).monospaced())
                                        Text("\(serverName) → \(profile.normalizedRemotePath)")
                                            .font(.caption2.monospaced())
                                            .foregroundColor(.secondary)
                                            .lineLimit(1)
                                        Text("\(profile.filenameEncryption) · \(profile.filenameEncoding) · 目录加密:\(profile.directoryNameEncryption ? "开" : "关")")
                                            .font(.caption2)
                                            .foregroundColor(.secondary)
                                    }
                                    Spacer()
                                    Toggle("", isOn: Binding(
                                        get: { profile.isEnabled },
                                        set: { enabled in
                                            var updated = profile
                                            updated.isEnabled = enabled
                                            appState.saveCryptProfile(updated, password: nil, salt: nil)
                                        }
                                    ))
                                    .labelsHidden()
                                }

                                HStack(spacing: 12) {
                                    Button {
                                        Task { await testProfile(profile) }
                                    } label: {
                                        HStack(spacing: 4) {
                                            if testingProfileID == profile.id {
                                                ProgressView().scaleEffect(0.75)
                                            } else {
                                                Image(systemName: "bolt.shield")
                                            }
                                            Text("测试直连解密")
                                        }
                                        .font(.caption.weight(.medium))
                                    }
                                    .buttonStyle(.borderless)
                                    .disabled(testingProfileID != nil)

                                    Button("编辑") {
                                        if let server = appState.servers.first(where: { $0.id == profile.serverID }) ?? appState.activeServer {
                                            editorTarget = CryptEditorTarget(server: server, editing: profile)
                                        }
                                    }
                                    .font(.caption.weight(.medium))
                                    .buttonStyle(.borderless)
                                }
                            }
                            .padding(.vertical, 4)
                        }
                        .onDelete { offsets in
                            let targets = offsets.map { appState.cryptProfiles[$0] }
                            for p in targets {
                                appState.deleteCryptProfile(p)
                            }
                        }
                    }
                } header: {
                    Text("已配置的解密挂载点（\(appState.cryptProfiles.count)）")
                }
            }
            .scrollContentBackground(.hidden)
            .adaptiveSoftScrollEdge()
        }
        .navigationTitle("加密直连解密")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            await refreshDataPlaneStats()
        }
        .sheet(item: $editorTarget) { target in
            CryptProfileEditorSheet(server: target.server, editing: target.editing)
        }
        .alert("提示", isPresented: Binding(
            get: { alertMessage != nil },
            set: { if !$0 { alertMessage = nil } }
        )) {
            Button("确定", role: .cancel) { alertMessage = nil }
        } message: {
            Text(alertMessage ?? "")
        }
    }

    @MainActor
    private func refreshDataPlaneStats() async {
        ephemeralCacheBytes = await CiphertextBlockStore.shared.ephemeralDiskUsageBytes()
        pinnedCacheBytes = await CiphertextBlockStore.shared.pinnedDiskUsageBytes()
        let stats = await EncryptedVaultIndex.shared.stats()
        indexEntryCount = stats.entryCount
        indexDiskBytes = stats.diskBytes
    }

    private func isRedactedSecret(_ value: String) -> Bool {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let maskChars = CharacterSet(charactersIn: "*•")
        return trimmed.unicodeScalars.allSatisfy { maskChars.contains($0) }
    }

    private func importFromActiveServer() async {
        guard let server = appState.activeServer, let api = appState.api(for: server) else {
            alertMessage = "请先连接一个管理员账号的 OpenList 服务器。"
            return
        }
        isImporting = true
        defer { isImporting = false }
        do {
            let storages = try await api.fetchAdminStorages()
            let crypts = storages.filter { $0.driver == "Crypt" && !$0.disabled }
            guard !crypts.isEmpty else {
                alertMessage = "未在当前服务器发现已启用的 Crypt 加密存储。"
                return
            }
            var imported = 0
            var warnings: [String] = []
            for st in crypts {
                guard let data = st.addition.data(using: .utf8),
                      let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                    continue
                }
                let remotePath = (json["remote_path"] as? String) ?? ""
                guard !remotePath.isEmpty else { continue }
                let fnEnc = ((json["filename_encryption"] as? String) ?? "standard").lowercased()
                let dirEncRaw = json["directory_name_encryption"]
                let dirEnc: Bool = {
                    if let b = dirEncRaw as? Bool { return b }
                    if let s = dirEncRaw as? String { return s.lowercased() != "false" }
                    return true
                }()
                let fnEncoding = ((json["filename_encoding"] as? String) ?? "base32").lowercased()
                let suffix = (json["encrypted_suffix"] as? String) ?? ".bin"
                let rawPW = (json["password"] as? String) ?? ""
                let rawSalt = (json["salt"] as? String) ?? ""

                if fnEnc != "standard" && fnEnc != "off" {
                    warnings.append("\(st.mountPath)：暂不支持 filename_encryption=\(fnEnc)（仅支持 standard / off）")
                }
                if fnEncoding != "base32" && fnEncoding != "base64" {
                    warnings.append("\(st.mountPath)：暂不支持 filename_encoding=\(fnEncoding)（仅支持 base32 / base64）")
                }

                let existing = appState.cryptProfiles.first {
                    $0.serverID == server.id && $0.normalizedMountPath == PathUtils.normalizePath(st.mountPath)
                }
                let existingPW = existing.map { appState.cryptPassword(for: $0.id) } ?? ""
                let existingSalt = existing.map { appState.cryptSalt(for: $0.id) } ?? ""

                let pwMissingOrRedacted = rawPW.isEmpty || isRedactedSecret(rawPW)
                let saltMissingOrRedacted = rawSalt.isEmpty || isRedactedSecret(rawSalt)

                let passwordToSave: String?
                if pwMissingOrRedacted {
                    if !existingPW.isEmpty {
                        passwordToSave = nil // Preserve existing Keychain password
                    } else {
                        passwordToSave = ""
                        warnings.append("\(st.mountPath)：服务端未返回明文密码，请点击「编辑」手动填写")
                    }
                } else {
                    passwordToSave = rawPW
                }

                let saltToSave: String?
                if saltMissingOrRedacted {
                    saltToSave = existingSalt.isEmpty ? "" : nil
                } else {
                    saltToSave = rawSalt
                }

                let profile = CryptProfile(
                    id: existing?.id ?? UUID(),
                    serverID: server.id,
                    mountPath: st.mountPath,
                    remotePath: remotePath,
                    filenameEncryption: fnEnc,
                    directoryNameEncryption: dirEnc,
                    filenameEncoding: fnEncoding,
                    encryptedSuffix: suffix,
                    isEnabled: existing?.isEnabled ?? true
                )
                appState.saveCryptProfile(profile, password: passwordToSave, salt: saltToSave)
                imported += 1
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            AppLogger.shared.info("Crypt", "Imported \(imported) Crypt profile(s) from \(server.displayName) into local Keychain")
            if warnings.isEmpty {
                alertMessage = "已只读导入 \(imported) 个加密盘配置到本机 Keychain（未修改服务端任何参数）。"
            } else {
                alertMessage = "已只读导入 \(imported) 个加密盘配置。\n\n注意：\n" + warnings.joined(separator: "\n")
            }
        } catch {
            AppLogger.shared.error("Crypt", "Import failed: \(error.localizedDescription)")
            alertMessage = "导入失败（需管理员账号）：\(error.localizedDescription)"
        }
    }

    private func testProfile(_ profile: CryptProfile) async {
        guard let server = appState.servers.first(where: { $0.id == profile.serverID }),
              let api = appState.api(for: server) else {
            alertMessage = "找不到关联的服务器。"
            return
        }
        testingProfileID = profile.id
        defer { testingProfileID = nil }
        let start = Date()
        do {
            // Find any sample file within up to 5 directory levels to test real direct decryption.
            guard let samplePath = try await findSampleFile(api: api, serverID: server.id, dir: profile.normalizedMountPath, depth: 0) else {
                alertMessage = "在前 5 层目录中未找到可供测试的文件。"
                return
            }
            let pw = appState.cryptPassword(for: profile.id)
            let salt = appState.cryptSalt(for: profile.id)
            let (localURL, sid) = try await CryptLocalProxyServer.shared.preparePlaybackURL(
                server: server,
                adminToken: appState.token(for: server),
                virtualPath: samplePath,
                filename: (samplePath as NSString).lastPathComponent,
                profile: profile,
                password: pw,
                salt: salt
            )
            defer { CryptLocalProxyServer.shared.releaseSession(id: sid) }
            // Read first 64 bytes via loopback proxy to prove XSalsa20-Poly1305 decryption passes!
            var req = URLRequest(url: localURL)
            req.cachePolicy = .reloadIgnoringLocalCacheData
            req.setValue("bytes=0-63", forHTTPHeaderField: "Range")
            let (bytes, resp) = try await URLSession.shared.data(for: req)
            let status = (resp as? HTTPURLResponse)?.statusCode ?? -1
            let ms = Int(Date().timeIntervalSince(start) * 1000)
            guard (200...299).contains(status), !bytes.isEmpty else {
                throw NSError(domain: "CryptTest", code: status, userInfo: [NSLocalizedDescriptionKey: "回环校验失败 HTTP \(status)"])
            }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            alertMessage = "直连解密验证成功！\n测试文件：\((samplePath as NSString).lastPathComponent)\n首块解密：\(bytes.count) B (HTTP \(status))\n耗时：\(ms) ms"
        } catch {
            UINotificationFeedbackGenerator().notificationOccurred(.error)
            AppLogger.shared.error("Crypt", "Test failed mount=\(profile.mountPath): \(error.localizedDescription)")
            alertMessage = "测试失败：\(error.localizedDescription)"
        }
    }

    private func findSampleFile(api: OpenListAPI, serverID: UUID, dir: String, depth: Int) async throws -> String? {
        guard depth <= 5 else { return nil }
        let folderPassword = appState.folderPassword(serverID: serverID, path: dir)
        let res = try await api.listDirectory(path: dir, password: folderPassword)
        if let file = res.content.first(where: { !$0.isFolder && $0.size > 0 }) {
            return PathUtils.join(directory: dir, name: file.name)
        }
        for folder in res.content.filter(\.isFolder).prefix(3) {
            if let found = try await findSampleFile(
                api: api,
                serverID: serverID,
                dir: PathUtils.join(directory: dir, name: folder.name),
                depth: depth + 1
            ) {
                return found
            }
        }
        return nil
    }
}

private struct CryptProfileEditorSheet: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let server: ServerConfig
    let editing: CryptProfile?

    @State private var mountPath: String = ""
    @State private var remotePath: String = ""
    @State private var password: String = ""
    @State private var salt: String = ""
    @State private var filenameEncryption: String = "standard"
    @State private var directoryNameEncryption: Bool = true
    @State private var filenameEncoding: String = "base32"
    @State private var encryptedSuffix: String = ".bin"
    @State private var isEnabled: Bool = true
    @State private var hasPopulated: Bool = false

    private var trimmedMount: String {
        mountPath.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var trimmedRemote: String {
        remotePath.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var pathsConflict: Bool {
        !trimmedMount.isEmpty && !trimmedRemote.isEmpty
            && PathUtils.normalizePath(trimmedMount) == PathUtils.normalizePath(trimmedRemote)
    }

    private var canSave: Bool {
        !trimmedMount.isEmpty
            && !trimmedRemote.isEmpty
            && !pathsConflict
            && !password.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("路径映射（须与服务端 Crypt 参数一致）") {
                    TextField("加密盘挂载路径，如 /crypt", text: $mountPath)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("底层远端路径，如 /gdrive/encrypted", text: $remotePath)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if pathsConflict {
                        Text("挂载路径与底层远端路径不能相同。")
                            .font(.caption)
                            .foregroundColor(.red)
                    }
                }
                Section("密钥（仅存本机 Keychain）") {
                    SecureField("密码（支持明文或 ___Obfuscated___ 前缀）", text: $password)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField("盐值（留空则使用 rclone 默认盐）", text: $salt)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    if password.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text("请填写加密密码后再保存。")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                }
                Section("编码选项") {
                    Picker("文件名加密", selection: $filenameEncryption) {
                        Text("standard").tag("standard")
                        Text("off").tag("off")
                    }
                    Toggle("目录名加密", isOn: $directoryNameEncryption)
                    Picker("文件名编码", selection: $filenameEncoding) {
                        Text("base32").tag("base32")
                        Text("base64").tag("base64")
                    }
                    TextField("后缀（off 模式使用）", text: $encryptedSuffix)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Toggle("启用直连本地解密", isOn: $isEnabled)
                }
            }
            .navigationTitle(editing == nil ? "添加加密直连" : "编辑加密直连")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        let profile = CryptProfile(
                            id: editing?.id ?? UUID(),
                            serverID: editing?.serverID ?? server.id,
                            mountPath: trimmedMount,
                            remotePath: trimmedRemote,
                            filenameEncryption: filenameEncryption,
                            directoryNameEncryption: directoryNameEncryption,
                            filenameEncoding: filenameEncoding,
                            encryptedSuffix: encryptedSuffix.isEmpty ? ".bin" : encryptedSuffix,
                            isEnabled: isEnabled
                        )
                        appState.saveCryptProfile(profile, password: password, salt: salt)
                        dismiss()
                    }
                    .disabled(!canSave)
                }
            }
            .onAppear {
                guard !hasPopulated else { return }
                hasPopulated = true
                guard let editing else { return }
                mountPath = editing.mountPath
                remotePath = editing.remotePath
                filenameEncryption = editing.filenameEncryption
                directoryNameEncryption = editing.directoryNameEncryption
                filenameEncoding = editing.filenameEncoding
                encryptedSuffix = editing.encryptedSuffix
                isEnabled = editing.isEnabled
                password = appState.cryptPassword(for: editing.id)
                salt = appState.cryptSalt(for: editing.id)
            }
        }
    }
}
