import SwiftUI

struct PasswordPromptSheet: View {
    let path: String
    let onSubmit: (String) async throws -> Void
    let onCancel: () -> Void

    @State private var password: String = ""
    @State private var isSubmitting: Bool = false
    @State private var errorMessage: String?
    @FocusState private var isFocused: Bool

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                Form {
                    Section {
                        Text(path)
                            .font(.footnote.monospaced())
                            .foregroundColor(.secondary)
                        SecureField("请输入目录访问密码", text: $password)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .focused($isFocused)
                            .disabled(isSubmitting)
                            .submitLabel(.done)
                            .onSubmit(submit)
                        if let errorMessage {
                            Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                                .font(.footnote)
                                .foregroundColor(.red)
                        }
                    } header: {
                        Text("受保护目录")
                    } footer: {
                        Text("密码仅在当前会话内缓存于内存。")
                    }
                }
                .scrollContentBackground(.hidden)
                .adaptiveSoftScrollEdge()
            }
            .navigationTitle("目录密码")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消", action: onCancel)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isSubmitting {
                        ProgressView()
                    } else {
                        Button("进入", action: submit)
                            .disabled(password.isEmpty)
                    }
                }
            }
            .task {
                try? await Task.sleep(nanoseconds: 250_000_000)
                if !Task.isCancelled {
                    isFocused = true
                }
            }
        }
    }

    private func submit() {
        guard !password.isEmpty, !isSubmitting else { return }
        let entered = password
        errorMessage = nil
        isSubmitting = true
        Task {
            defer { isSubmitting = false }
            do {
                try await onSubmit(entered)
            } catch OpenListAPIError.passwordRequired {
                errorMessage = "密码不正确，请重新输入。"
                password = ""
                isFocused = true
            } catch {
                errorMessage = error.localizedDescription
            }
        }
    }
}
