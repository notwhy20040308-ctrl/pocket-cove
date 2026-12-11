import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

private enum MarkdownViewMode: String, CaseIterable, Identifiable {
    case rendered = "渲染"
    case raw = "源码"

    var id: String { rawValue }
}

struct MarkdownReviewSheet: View {
    @Environment(\.dismiss) private var dismiss
    let request: DocumentSheetRequest
    @ObservedObject var appState: AgentPocketAppState
    let onSubmitFeedback: (String) async -> Bool

    @State private var document: PocketMarkdownDocument?
    @State private var isLoading = true
    @State private var loadError: String?
    @State private var viewMode: MarkdownViewMode = .rendered
    @State private var copiedNotice = false
    @State private var showCommentComposer = false
    @State private var commentText = ""
    @State private var isSubmittingFeedback = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("查看模式", selection: $viewMode) {
                    ForEach(MarkdownViewMode.allCases) { mode in
                        Text(mode.rawValue).tag(mode)
                    }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)

                Divider()

                contentArea

                Divider()

                reviewActionBar
            }
            .navigationTitle(document?.title ?? request.ref.displayFileName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("关闭") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        copyContent()
                    } label: {
                        Label(copiedNotice ? "已复制" : "复制", systemImage: copiedNotice ? "checkmark" : "doc.on.doc")
                    }
                    .disabled(document == nil)
                }
            }
            .task(id: request.id) {
                await loadDocument()
            }
        }
    }

    @ViewBuilder
    private var contentArea: some View {
        if isLoading {
            ProgressView("正在加载 Markdown 文档…")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if let loadError {
            ContentUnavailableView {
                Label("无法加载文档", systemImage: "doc.questionmark")
            } description: {
                Text(loadError)
            } actions: {
                Button("重试") {
                    Task { await loadDocument() }
                }
                .buttonStyle(.borderedProminent)
            }
        } else if let document {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    if !document.displayPath.isEmpty {
                        Text(document.displayPath)
                            .font(.caption.monospaced())
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                    }

                    if document.truncated {
                        Label("文档超过单次预览上限，当前展示已截断。", systemImage: "scissors")
                            .font(.caption)
                            .foregroundStyle(.orange)
                    }

                    switch viewMode {
                    case .rendered:
                        MarkdownBlocksView(markdown: document.content)
                    case .raw:
                        Text(document.content)
                            .font(.system(.footnote, design: .monospaced))
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .padding(16)
            }
        }
    }

    private var reviewActionBar: some View {
        VStack(spacing: 10) {
            if showCommentComposer {
                HStack(alignment: .bottom, spacing: 8) {
                    TextField("输入针对此文档的审阅意见…", text: $commentText, axis: .vertical)
                        .lineLimit(1...4)
                        .textFieldStyle(.roundedBorder)
                        .disabled(isSubmittingFeedback)

                    Button("发送意见") {
                        let note = commentText.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !note.isEmpty else { return }
                        let target = document?.displayPath.isEmpty == false ? document!.displayPath : request.ref.displayFileName
                        let payload = "审阅意见（`\(target)`）：\n\(note)"
                        Task { await submitAndDismiss(payload) }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(isSubmittingFeedback || commentText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }

            HStack(spacing: 12) {
                Button {
                    let target = document?.displayPath.isEmpty == false ? document!.displayPath : request.ref.displayFileName
                    let approval = "已审阅 `\(target)`：通过此方案，请继续执行。"
                    Task { await submitAndDismiss(approval) }
                } label: {
                    Label("通过此方案", systemImage: "checkmark.seal.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(.green)
                .disabled(isSubmittingFeedback || document == nil)

                Button {
                    withAnimation(.easeInOut(duration: 0.2)) {
                        showCommentComposer.toggle()
                    }
                } label: {
                    Label(showCommentComposer ? "收起意见" : "写审阅意见", systemImage: "square.and.pencil")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .disabled(isSubmittingFeedback || document == nil)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    private func loadDocument() async {
        isLoading = true
        loadError = nil
        defer { isLoading = false }
        do {
            let api = try appState.client()
            document = try await api.fetchMarkdownDocument(
                sessionId: request.sessionId,
                messageId: request.messageId,
                refIndex: request.ref.refIndex,
                rev: request.ref.rev
            )
        } catch {
            loadError = error.localizedDescription
        }
    }

    private func submitAndDismiss(_ text: String) async {
        isSubmittingFeedback = true
        defer { isSubmittingFeedback = false }
        let ok = await onSubmitFeedback(text)
        if ok {
            dismiss()
        }
    }

    private func copyContent() {
        guard let content = document?.content else { return }
        #if canImport(UIKit)
        UIPasteboard.general.string = content
        #endif
        copiedNotice = true
        Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            copiedNotice = false
        }
    }
}

/// Lightweight block-aware native SwiftUI Markdown renderer combining fenced code blocks,
/// headings, and `AttributedString(markdown:)` inline typography.
private struct MarkdownBlocksView: View {
    let markdown: String

    private enum Block: Identifiable {
        case heading(id: Int, level: Int, text: String)
        case code(id: Int, language: String, content: String)
        case paragraph(id: Int, text: String)

        var id: Int {
            switch self {
            case .heading(let id, _, _), .code(let id, _, _), .paragraph(let id, _):
                return id
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(parseBlocks(markdown)) { block in
                switch block {
                case .heading(_, let level, let text):
                    Text(inlineMarkdown(text))
                        .font(headingFont(for: level))
                        .padding(.top, level <= 2 ? 6 : 2)
                        .textSelection(.enabled)
                case .code(_, let language, let content):
                    VStack(alignment: .leading, spacing: 4) {
                        if !language.isEmpty {
                            Text(language)
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)
                        }
                        ScrollView(.horizontal, showsIndicators: false) {
                            Text(content)
                                .font(.system(.footnote, design: .monospaced))
                                .textSelection(.enabled)
                        }
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(.secondary.opacity(0.10), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                case .paragraph(_, let text):
                    Text(inlineMarkdown(text))
                        .font(.body)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    private func headingFont(for level: Int) -> Font {
        switch level {
        case 1: return .title2.bold()
        case 2: return .title3.bold()
        default: return .headline
        }
    }

    private func inlineMarkdown(_ text: String) -> AttributedString {
        let options = AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        if let parsed = try? AttributedString(markdown: text, options: options) {
            return parsed
        }
        return AttributedString(text)
    }

    private func parseBlocks(_ raw: String) -> [Block] {
        let normalized = raw.replacingOccurrences(of: "\r\n", with: "\n")
        let lines = normalized.components(separatedBy: "\n")
        var blocks: [Block] = []
        var paragraphBuffer: [String] = []
        var inFence = false
        var fenceLang = ""
        var fenceLines: [String] = []
        var nextId = 0

        func flushParagraph() {
            guard !paragraphBuffer.isEmpty else { return }
            let joined = paragraphBuffer.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if !joined.isEmpty {
                blocks.append(.paragraph(id: nextId, text: joined))
                nextId += 1
            }
            paragraphBuffer.removeAll()
        }

        for line in lines {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("```") {
                if inFence {
                    blocks.append(.code(id: nextId, language: fenceLang, content: fenceLines.joined(separator: "\n")))
                    nextId += 1
                    inFence = false
                    fenceLang = ""
                    fenceLines.removeAll()
                } else {
                    flushParagraph()
                    inFence = true
                    fenceLang = String(trimmed.dropFirst(3)).trimmingCharacters(in: .whitespaces)
                }
                continue
            }

            if inFence {
                fenceLines.append(line)
                continue
            }

            if trimmed.isEmpty {
                flushParagraph()
                continue
            }

            if trimmed.hasPrefix("#") {
                let hashes = trimmed.prefix { $0 == "#" }.count
                if hashes >= 1 && hashes <= 6 && trimmed.dropFirst(hashes).first == " " {
                    flushParagraph()
                    let title = String(trimmed.dropFirst(hashes + 1)).trimmingCharacters(in: .whitespaces)
                    blocks.append(.heading(id: nextId, level: hashes, text: title))
                    nextId += 1
                    continue
                }
            }

            paragraphBuffer.append(line)
        }

        if inFence {
            blocks.append(.code(id: nextId, language: fenceLang, content: fenceLines.joined(separator: "\n")))
        } else {
            flushParagraph()
        }

        return blocks
    }
}

#Preview {
    let previewState = AgentPocketAppState(
        config: GatewayConnectionConfig(gatewayOrigin: "http://10.0.0.8:8899", appKey: "preview-key"),
        clientFactory: { _ in PreviewMockGatewayClient() }
    )
    let sampleRequest = DocumentSheetRequest(
        sessionId: "codex:ios-mvp",
        messageId: "m-2",
        ref: PocketDocumentRef(
            refIndex: 0,
            label: "docs/adr/0002-ios-swiftui-monorepo-kmp-protocol.md",
            ext: ".md",
            rev: "preview-rev-1"
        )
    )
    MarkdownReviewSheet(
        request: sampleRequest,
        appState: previewState,
        onSubmitFeedback: { _ in true }
    )
}
