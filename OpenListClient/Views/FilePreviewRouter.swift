import SwiftUI

struct GenericFilePreviewPresentation: Identifiable {
    let id = UUID()
    let server: ServerConfig
    let filePath: String
    let object: OpenListObject
    let directURLOverride: URL?
    let localFileURL: URL?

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
}

struct GenericFilePreviewDispatcher: View {
    let presentation: GenericFilePreviewPresentation

    var body: some View {
        switch presentation.object.category {
        case .pdf:
            PDFPreviewView(
                server: presentation.server,
                filePath: presentation.filePath,
                object: presentation.object,
                directURLOverride: presentation.directURLOverride,
                localFileURL: presentation.localFileURL
            )
        case .office:
            QuickLookPreviewSheet(
                server: presentation.server,
                filePath: presentation.filePath,
                object: presentation.object,
                directURLOverride: presentation.directURLOverride,
                localFileURL: presentation.localFileURL
            )
        case .text, .code:
            TextPreviewView(
                server: presentation.server,
                filePath: presentation.filePath,
                object: presentation.object,
                directURLOverride: presentation.directURLOverride,
                localFileURL: presentation.localFileURL
            )
        case .web:
            WebPreviewView(
                server: presentation.server,
                filePath: presentation.filePath,
                object: presentation.object,
                directURLOverride: presentation.directURLOverride,
                localFileURL: presentation.localFileURL
            )
        case .archive:
            ArchiveBrowserView(
                server: presentation.server,
                archivePath: presentation.filePath,
                object: presentation.object
            )
        default:
            FileDetailFallbackSheet(
                server: presentation.server,
                filePath: presentation.filePath,
                object: presentation.object,
                directURLOverride: presentation.directURLOverride,
                localFileURL: presentation.localFileURL
            )
        }
    }
}
