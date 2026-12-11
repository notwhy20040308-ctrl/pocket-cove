import SwiftUI

struct DocumentSheetRequest: Identifiable, Hashable {
    let sessionId: String
    let messageId: String
    let ref: PocketDocumentRef

    var id: String { "\(sessionId)|\(messageId)|\(ref.refIndex)|\(ref.rev)" }
}

struct ChatDetailView: View {
    let session: PocketSession
    @ObservedObject var appState: AgentPocketAppState

    @State private var messages: [PocketMessage] = []
    @State private var isLoading = false
    @State private var isSending = false
    @State private var draftText = ""
    @State private var errorBanner: String?
    @State private var sendNotice: String?
    @State private var activeDocumentRequest: DocumentSheetRequest?

    var body: some View {
        VStack(spacing: 0) {
            if let errorBanner {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.orange)
                    Text(errorBanner)
                        .font(.caption)
                        .foregroundStyle(.primary)
                        .lineLimit(2)
                    Spacer()
                    Button("关闭") { self.errorBanner = nil }
                        .font(.caption.weight(.semibold))
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.orange.opacity(0.14))
            }

            if let sendNotice {
                HStack(spacing: 8) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                    Text(sendNotice)
                        .font(.caption)
                    Spacer()
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .background(.green.opacity(0.12))
            }

            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        if isLoading && messages.isEmpty {
                            ProgressView("正在加载消息记录…")
                                .frame(maxWidth: .infinity)
                                .padding(.top, 48)
                        } else if messages.isEmpty {
                            ContentUnavailableView(
                                "暂无消息",
                                systemImage: "bubble.left",
                                description: Text("该会话还没有可展示的消息。")
                            )
                            .padding(.top, 36)
                        } else {
                            ForEach(messages) { message in
                                MessageBubbleRow(
                                    message: message,
                                    onTapDocument: { ref in
                                        activeDocumentRequest = DocumentSheetRequest(
                                            sessionId: session.id,
                                            messageId: message.id,
                                            ref: ref
                                        )
                                    }
                                )
                                .id(message.id)
                            }
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
                }
                .refreshable {
                    await loadMessages()
                }
                .onChange(of: messages.last?.id) { _, lastId in
                    if let lastId {
                        withAnimation(.easeOut(duration: 0.2)) {
                            proxy.scrollTo(lastId, anchor: .bottom)
                        }
                    }
                }
            }

            composerBar
        }
        .navigationTitle(session.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    Task { await loadMessages() }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .disabled(isLoading)
            }
        }
        .task(id: session.id) {
            await loadMessages()
        }
        .sheet(item: $activeDocumentRequest) { request in
            MarkdownReviewSheet(
                request: request,
                appState: appState,
                onSubmitFeedback: { feedbackText in
                    await submitMessageText(feedbackText)
                }
            )
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
        }
    }

    private var composerBar: some View {
        HStack(alignment: .bottom, spacing: 10) {
            TextField(
                session.writable ? "输入消息或指令…" : "当前会话只读",
                text: $draftText,
                axis: .vertical
            )
            .lineLimit(1...5)
            .textFieldStyle(.plain)
            .padding(.horizontal, 12)
            .padding(.vertical, 9)
            .disabled(!session.writable || isSending)
            .adaptiveMaterialChrome(cornerRadius: 20)

            Button {
                let text = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !text.isEmpty else { return }
                Task {
                    let ok = await submitMessageText(text)
                    if ok {
                        draftText = ""
                    }
                }
            } label: {
                Group {
                    if isSending {
                        ProgressView()
                            .tint(.white)
                    } else {
                        Image(systemName: "arrow.up")
                            .font(.body.weight(.semibold))
                    }
                }
                .frame(width: 36, height: 36)
                .foregroundStyle(.white)
                .background(
                    canSend ? Color.accentColor : Color.secondary.opacity(0.35),
                    in: Circle()
                )
            }
            .disabled(!canSend)
            .accessibilityLabel("发送消息")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(.bar)
    }

    private var canSend: Bool {
        session.writable
            && !isSending
            && !draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func loadMessages() async {
        isLoading = true
        errorBanner = nil
        defer { isLoading = false }
        do {
            let api = try appState.client()
            messages = try await api.fetchMessages(sessionId: session.id, limit: 50)
        } catch {
            errorBanner = error.localizedDescription
        }
    }

    @discardableResult
    private func submitMessageText(_ text: String) async -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        isSending = true
        errorBanner = nil
        sendNotice = nil
        defer { isSending = false }
        do {
            let api = try appState.client()
            let receipt = try await api.sendMessage(sessionId: session.id, text: trimmed)
            sendNotice = receipt.queued ? "已加入排队发送 (\(receipt.state))" : "已提交到网关 (\(receipt.state))"
            await loadMessages()
            return true
        } catch {
            errorBanner = error.localizedDescription
            return false
        }
    }
}

private struct MessageBubbleRow: View {
    let message: PocketMessage
    let onTapDocument: (PocketDocumentRef) -> Void

    var body: some View {
        HStack {
            if message.isUser {
                Spacer(minLength: 40)
            }

            VStack(alignment: message.isUser ? .trailing : .leading, spacing: 8) {
                HStack(spacing: 6) {
                    Text(roleLabel)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                    if message.status != "final" && !message.status.isEmpty {
                        Text(message.status)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                }

                if !message.text.isEmpty {
                    Text(renderedInlineText)
                        .font(.body)
                        .foregroundStyle(message.isUser ? .white : .primary)
                        .textSelection(.enabled)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                        .background(bubbleBackground)
                }

                if !message.documentRefs.isEmpty {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(message.documentRefs) { ref in
                            Button {
                                onTapDocument(ref)
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: "doc.richtext")
                                        .foregroundStyle(.tint)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(ref.displayFileName)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(.primary)
                                            .lineLimit(1)
                                        if ref.label != ref.displayFileName && !ref.label.isEmpty {
                                            Text(ref.label)
                                                .font(.caption2)
                                                .foregroundStyle(.secondary)
                                                .lineLimit(1)
                                        }
                                    }
                                    Spacer(minLength: 4)
                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(.tertiary)
                                }
                                .padding(.horizontal, 12)
                                .padding(.vertical, 9)
                                .adaptiveMaterialChrome(cornerRadius: 12)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .frame(maxWidth: 640, alignment: message.isUser ? .trailing : .leading)

            if !message.isUser {
                Spacer(minLength: 24)
            }
        }
    }

    private var roleLabel: String {
        if message.isUser { return "你" }
        if message.isSystem { return "系统" }
        return "Agent"
    }

    private var renderedInlineText: AttributedString {
        let options = AttributedString.MarkdownParsingOptions(interpretedSyntax: .inlineOnlyPreservingWhitespace)
        if let parsed = try? AttributedString(markdown: message.text, options: options) {
            return parsed
        }
        return AttributedString(message.text)
    }

    @ViewBuilder
    private var bubbleBackground: some View {
        if message.isUser {
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(Color.accentColor)
        } else {
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(.secondary.opacity(0.12))
        }
    }
}

#Preview {
    let previewState = AgentPocketAppState(
        config: GatewayConnectionConfig(gatewayOrigin: "http://10.0.0.8:8899", appKey: "preview-key"),
        clientFactory: { _ in PreviewMockGatewayClient() }
    )
    let sampleSession = PocketSession(
        id: "codex:ios-mvp",
        agent: "codex",
        title: "iOS SwiftUI MVP & KMP Protocol",
        preview: "",
        status: "running",
        writable: true,
        updatedAt: "",
        timestampMs: 0,
        turnCount: 6,
        projectName: "AgentPocket",
        runHeadline: nil
    )
    NavigationStack {
        ChatDetailView(session: sampleSession, appState: previewState)
    }
}
