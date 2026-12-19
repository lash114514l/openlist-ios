import SwiftUI

struct PasswordPromptSheet: View {
    let path: String
    let onSubmit: (String) -> Void
    let onCancel: () -> Void

    @State private var password: String = ""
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
                            .focused($isFocused)
                            .submitLabel(.done)
                            .onSubmit(submit)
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
                    Button("进入", action: submit)
                        .disabled(password.isEmpty)
                }
            }
            .onAppear {
                isFocused = true
            }
        }
    }

    private func submit() {
        guard !password.isEmpty else { return }
        onSubmit(password)
    }
}
