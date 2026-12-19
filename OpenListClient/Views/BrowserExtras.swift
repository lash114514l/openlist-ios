import SwiftUI

struct DirectoryMarkdownCard: View {
    let title: String
    let icon: String
    let markdown: String
    @State private var isExpanded: Bool

    init(title: String, icon: String, markdown: String, defaultExpanded: Bool = false) {
        self.title = title
        self.icon = icon
        self.markdown = markdown
        _isExpanded = State(initialValue: defaultExpanded)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                withAnimation(.easeInOut(duration: 0.2)) {
                    isExpanded.toggle()
                }
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: icon)
                        .font(.caption.bold())
                        .foregroundColor(.accentColor)
                    Text(title)
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.primary)
                    Spacer()
                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                        .font(.caption2.bold())
                        .foregroundColor(.secondary)
                }
            }
            .buttonStyle(.plain)

            if isExpanded {
                if let attributed = try? AttributedString(
                    markdown: markdown,
                    options: AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
                ) {
                    Text(attributed)
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                } else {
                    Text(markdown)
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .specularCard(cornerRadius: 16)
        .padding(.horizontal, 14)
    }
}

struct BatchSelectionBar: View {
    let selectedCount: Int
    let imageCount: Int
    let canWrite: Bool
    let isBusy: Bool
    let onFavorite: () -> Void
    let onCopyLinks: () -> Void
    let onSaveImages: () -> Void
    var onMove: (() -> Void)? = nil
    var onDelete: (() -> Void)? = nil

    var body: some View {
        AdaptiveGlassContainer(spacing: 8) {
            HStack(spacing: 10) {
                Text("已选 \(selectedCount)")
                    .font(.caption.bold().monospacedDigit())
                    .foregroundColor(.primary)
                    .padding(.leading, 4)

                Spacer(minLength: 4)

                if isBusy {
                    ProgressView()
                        .padding(.horizontal, 8)
                } else {
                    Button(action: onFavorite) {
                        Image(systemName: "star.fill")
                            .font(.subheadline)
                            .foregroundColor(.yellow)
                            .frame(width: 34, height: 34)
                    }
                    .disabled(selectedCount == 0)

                    Button(action: onCopyLinks) {
                        Image(systemName: "doc.on.doc")
                            .font(.subheadline)
                            .foregroundColor(.primary)
                            .frame(width: 34, height: 34)
                    }
                    .disabled(selectedCount == 0)

                    if imageCount > 0 {
                        Button(action: onSaveImages) {
                            Image(systemName: "square.and.arrow.down")
                                .font(.subheadline)
                                .foregroundColor(.cyan)
                                .frame(width: 34, height: 34)
                        }
                    }

                    if canWrite, let onMove {
                        Button(action: onMove) {
                            Image(systemName: "folder")
                                .font(.subheadline)
                                .foregroundColor(.primary)
                                .frame(width: 34, height: 34)
                        }
                        .disabled(selectedCount == 0)
                    }

                    if canWrite, let onDelete {
                        Button(action: onDelete) {
                            Image(systemName: "trash")
                                .font(.subheadline)
                                .foregroundColor(.red)
                                .frame(width: 34, height: 34)
                        }
                        .disabled(selectedCount == 0)
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .adaptiveGlassCapsule(interactive: true)
            .padding(.horizontal, 16)
            .padding(.bottom, 10)
        }
    }
}
