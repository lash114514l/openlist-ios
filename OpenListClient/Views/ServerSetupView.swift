import SwiftUI

struct ServerSetupView: View {
    @EnvironmentObject private var appState: AppState
    @Environment(\.dismiss) private var dismiss

    let editingServer: ServerConfig?
    let isInitialSetup: Bool

    @State private var name: String = ""
    @State private var baseURLString: String = ""
    @State private var authMode: AuthMode = .password
    @State private var username: String = "admin"
    @State private var password: String = ""
    @State private var otpCode: String = ""
    @State private var token: String = ""
    @State private var rootPath: String = "/"

    @State private var needsTwoFactor: Bool = false
    @State private var isTesting: Bool = false
    @State private var errorMessage: String?
    @State private var statusMessage: String?
    @State private var hasPopulated: Bool = false
    @State private var saveTask: Task<Void, Never>?
    @State private var pendingCleartextURL: URL?

    var body: some View {
        ZStack {
            AmbientGlassBackground()

            Form {
                if isInitialSetup {
                    Section {
                        HStack(spacing: 16) {
                            Image("BrandIcon")
                                .resizable()
                                .aspectRatio(contentMode: .fill)
                                .frame(width: 62, height: 62)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .strokeBorder(
                                            LinearGradient(
                                                colors: [.white.opacity(0.35), .white.opacity(0.08)],
                                                startPoint: .topLeading,
                                                endPoint: .bottomTrailing
                                            ),
                                            lineWidth: 0.75
                                        )
                                )
                                .shadow(color: Color.cyan.opacity(0.28), radius: 12, x: 0, y: 6)

                            VStack(alignment: .leading, spacing: 5) {
                                Text("连接 OpenList")
                                    .font(.title3.bold())
                                Text("液态玻璃界面 · 视频封面预览 · 图片画廊")
                                    .font(.footnote)
                                    .foregroundColor(.secondary)
                            }
                        }
                        .padding(.vertical, 8)
                    }
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: 8, leading: 6, bottom: 4, trailing: 6))
                }

            Section {
                TextField("例如 https://pan.example.com 或 192.168.1.10:5244", text: $baseURLString)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                TextField("显示名称（可选，自动获取站点标题）", text: $name)
                TextField("起始目录（默认 /）", text: $rootPath)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            } header: {
                Text("服务器")
            } footer: {
                Text("公网主机默认使用 HTTPS（含自定义端口），局域网或本机地址支持 HTTP；支持反向代理子路径（如 https://example.com/openlist）。")
            }

            Section {
                Picker("认证方式", selection: $authMode) {
                    ForEach(AuthMode.allCases) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }
                .pickerStyle(.segmented)
                .onChange(of: authMode) { _, _ in
                    errorMessage = nil
                    needsTwoFactor = false
                }

                switch authMode {
                case .guest:
                    Text("不携带 Authorization 头，仅当服务端未禁用访客账号时可用。")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                case .password:
                    TextField("用户名", text: $username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    SecureField("密码", text: $password)
                        .textInputAutocapitalization(.never)
                    if needsTwoFactor {
                        TextField("二步验证码 (6 位 OTP)", text: $otpCode)
                            .keyboardType(.numberPad)
                            .textContentType(.oneTimeCode)
                    }
                case .token:
                    SecureField("OpenList Token（无需 Bearer 前缀）", text: $token)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Text("可在 OpenList 后台「设置 → 其他 → 令牌」获取，或使用任意有效 JWT。")
                        .font(.footnote)
                        .foregroundColor(.secondary)
                }
            } header: {
                Text("认证")
            }

            if let errorMessage {
                Section {
                    Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                        .font(.footnote)
                        .foregroundColor(.red)
                }
            }

            if let statusMessage {
                Section {
                    Label(statusMessage, systemImage: "checkmark.circle.fill")
                        .font(.footnote)
                        .foregroundColor(.green)
                }
            }

            Section {
                Button(action: testAndSave) {
                    HStack {
                        Spacer()
                        if isTesting {
                            ProgressView()
                                .tint(.white)
                                .padding(.trailing, 8)
                            Text("正在连接...")
                        } else {
                            Label(editingServer == nil ? "测试连接并保存" : "验证并更新", systemImage: "checkmark.shield.fill")
                                .fontWeight(.semibold)
                        }
                        Spacer()
                    }
                    .padding(.vertical, 6)
                }
                .adaptiveGlassButton(prominent: true)
                .disabled(isTesting || baseURLString.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
        }
        .scrollContentBackground(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .adaptiveSoftScrollEdge()
        }
        .navigationTitle(editingServer == nil ? "添加服务器" : "编辑服务器")
        .navigationBarTitleDisplayMode(isInitialSetup ? .inline : .inline)
        .toolbar {
            if !isInitialSetup {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") {
                        saveTask?.cancel()
                        saveTask = nil
                        dismiss()
                    }
                }
            }
        }
        .onAppear(perform: populateIfEditing)
        .onDisappear {
            saveTask?.cancel()
            saveTask = nil
            pendingCleartextURL = nil
        }
        .alert(
            "不安全的明文 HTTP 连接",
            isPresented: Binding(
                get: { pendingCleartextURL != nil },
                set: { if !$0 { pendingCleartextURL = nil } }
            )
        ) {
            Button("取消", role: .cancel) {
                pendingCleartextURL = nil
            }
            if let httpsURL = pendingCleartextURL.flatMap(Self.upgradedHTTPSURL(from:)) {
                Button("改用 HTTPS 连接") {
                    pendingCleartextURL = nil
                    baseURLString = httpsURL.absoluteString
                    executeTestAndSave(baseURL: httpsURL)
                }
            }
            Button("仍使用 HTTP 继续", role: .destructive) {
                guard let targetURL = pendingCleartextURL else { return }
                pendingCleartextURL = nil
                executeTestAndSave(baseURL: targetURL)
            }
        } message: {
            let host = pendingCleartextURL?.host ?? baseURLString
            Text("您正在通过未加密的 HTTP 连接公网主机「\(host)」。继续操作将导致密码、Token 及请求数据以明文传输并面临窃听风险；同时 iOS App Transport Security (ATS) 会对公网域名强制要求 TLS（HTTPS），明文连接可能被系统拦截。确定仍要继续吗？")
        }
    }

    private func populateIfEditing() {
        guard !hasPopulated else { return }
        hasPopulated = true
        guard let editingServer else { return }
        name = editingServer.name
        baseURLString = editingServer.baseURLString
        authMode = editingServer.authMode
        username = editingServer.username
        rootPath = editingServer.rootPath
        if let savedToken = KeychainStore.get(KeychainStore.tokenKey(serverID: editingServer.id)) {
            token = savedToken
        }
        if let savedPwd = KeychainStore.get(KeychainStore.passwordKey(serverID: editingServer.id)) {
            password = savedPwd
        }
    }

    private static func upgradedHTTPSURL(from url: URL) -> URL? {
        guard var comps = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            return nil
        }
        comps.scheme = "https"
        return comps.url
    }

    private func testAndSave() {
        errorMessage = nil
        statusMessage = nil

        guard let baseURL = PathUtils.normalizeServerBaseURL(baseURLString) else {
            errorMessage = "服务器地址格式无效。"
            return
        }

        if authMode == .password {
            if username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || password.isEmpty {
                errorMessage = "请填写用户名和密码。"
                return
            }
        } else if authMode == .token {
            if token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                errorMessage = "请填写 Token。"
                return
            }
        }

        if PathUtils.isCleartextPublicURL(baseURL) {
            pendingCleartextURL = baseURL
            return
        }

        executeTestAndSave(baseURL: baseURL)
    }

    private func executeTestAndSave(baseURL: URL) {
        errorMessage = nil
        statusMessage = nil

        let normalizedRoot = PathUtils.normalizePath(rootPath)
        isTesting = true
        saveTask?.cancel()

        saveTask = Task {
            defer {
                isTesting = false
                saveTask = nil
            }
            do {
                let probeAPI = OpenListAPI(baseURL: baseURL, token: nil)
                let settings = (try? await probeAPI.fetchPublicSettings()) ?? [:]
                guard !Task.isCancelled else { return }
                let siteTitle = settings["site_title"]
                let version = settings["version"]
                let mediaEnabled = settings["media_enabled"] == "true"

                var resolvedToken: String? = nil
                var resolvedPassword: String? = nil

                switch authMode {
                case .guest:
                    let guestAPI = OpenListAPI(baseURL: baseURL, token: nil)
                    do {
                        _ = try await guestAPI.listDirectory(path: normalizedRoot)
                    } catch OpenListAPIError.passwordRequired {
                        // Folder is password-protected; guest access to server succeeded.
                    }
                case .password:
                    let cleanUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
                    let obtainedToken = try await probeAPI.loginHash(
                        username: cleanUser,
                        password: password,
                        otpCode: otpCode.trimmingCharacters(in: .whitespacesAndNewlines)
                    )
                    guard !Task.isCancelled else { return }
                    resolvedToken = obtainedToken
                    resolvedPassword = password
                    let authedAPI = OpenListAPI(baseURL: baseURL, token: obtainedToken)
                    do {
                        _ = try await authedAPI.listDirectory(path: normalizedRoot)
                    } catch OpenListAPIError.passwordRequired {
                        // Folder is password-protected; login still succeeded.
                    }
                case .token:
                    let cleanToken = token.trimmingCharacters(in: .whitespacesAndNewlines)
                    let authedAPI = OpenListAPI(baseURL: baseURL, token: cleanToken)
                    _ = try await authedAPI.currentUser()
                    guard !Task.isCancelled else { return }
                    do {
                        _ = try await authedAPI.listDirectory(path: normalizedRoot)
                    } catch OpenListAPIError.passwordRequired {
                        // Folder is password-protected; token is still valid.
                    }
                    resolvedToken = cleanToken
                }

                guard !Task.isCancelled else { return }
                let cleanedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
                let config = ServerConfig(
                    id: editingServer?.id ?? UUID(),
                    name: cleanedName.isEmpty ? (siteTitle ?? "") : cleanedName,
                    baseURLString: baseURL.absoluteString,
                    authMode: authMode,
                    username: authMode == .password ? username.trimmingCharacters(in: .whitespacesAndNewlines) : "",
                    rootPath: normalizedRoot,
                    siteTitle: siteTitle,
                    serverVersion: version,
                    allowMediaLibrary: mediaEnabled
                )

                appState.saveServer(config, token: resolvedToken, password: resolvedPassword)
                statusMessage = version.map { "连接成功（OpenList \($0)）" } ?? "连接成功"
                if !isInitialSetup {
                    dismiss()
                }
            } catch is CancellationError {
                return
            } catch OpenListAPIError.twoFactorRequired(let msg) {
                guard !Task.isCancelled else { return }
                needsTwoFactor = true
                errorMessage = "请输入 2FA 验证码（\(msg)）"
            } catch {
                guard !Task.isCancelled else { return }
                errorMessage = error.localizedDescription
            }
        }
    }
}
