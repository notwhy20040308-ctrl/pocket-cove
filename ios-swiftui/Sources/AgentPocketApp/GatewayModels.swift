import AgentPocketProtocol
import Foundation

// MARK: - Swift-Ergonomic Domain Models

struct PocketHealthSummary: Equatable {
    let ok: Bool
    let app: String
    let version: String
    let gatewayId: String
    let sessionWritesHeld: Bool
}

struct PocketSession: Identifiable, Hashable {
    let id: String
    let agent: String
    let title: String
    let preview: String
    let status: String
    let writable: Bool
    let updatedAt: String
    let timestampMs: Int64
    let turnCount: Int
    let projectName: String?
    let runHeadline: String?
}

struct PocketDocumentRef: Identifiable, Hashable {
    let refIndex: Int
    let label: String
    let ext: String
    let rev: String

    var id: String { "\(refIndex):\(rev):\(label)" }

    var displayFileName: String {
        let trimmed = label.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return "document-\(refIndex).md"
        }
        return (trimmed as NSString).lastPathComponent
    }
}

struct PocketMessage: Identifiable, Hashable {
    let id: String
    let role: String
    let kind: String
    let text: String
    let createdAt: String
    let timestampMs: Int64
    let status: String
    let truncated: Bool
    let documentRefs: [PocketDocumentRef]

    var isUser: Bool { role.lowercased() == "user" }
    var isSystem: Bool { role.lowercased() == "system" }
}

struct PocketSendReceipt: Equatable {
    let operationId: String
    let state: String
    let queued: Bool
}

struct PocketMarkdownDocument: Equatable {
    let sessionId: String
    let messageId: String
    let refIndex: Int
    let title: String
    let displayPath: String
    let content: String
    let truncated: Bool
    let revision: String
    let byteLength: Int
}

enum PocketGatewayError: LocalizedError, Equatable {
    case invalidConfiguration
    case httpStatus(Int)
    case emptyPayload
    case transport(String)

    var errorDescription: String? {
        switch self {
        case .invalidConfiguration:
            return "请先配置有效的网关地址和 App Key。"
        case .httpStatus(401), .httpStatus(403):
            return "网关鉴权失败，请检查 App Key 是否正确。"
        case .httpStatus(404):
            return "未找到目标会话或文档内容。"
        case .httpStatus(503):
            return "网关当前暂不可写或正在切换，请稍后重试。"
        case .httpStatus(let code):
            return "网关返回错误状态码 HTTP \(code)。"
        case .emptyPayload:
            return "网关未返回有效响应内容。"
        case .transport(let detail):
            return "网络连接失败：\(detail)"
        }
    }
}

// MARK: - Protocol Abstraction (Enables Xcode Previews & XCTests)

protocol GatewayClientProtocol {
    func checkHealth() async throws -> PocketHealthSummary
    func listSessions(limit: Int, query: String?) async throws -> [PocketSession]
    func fetchMessages(sessionId: String, limit: Int) async throws -> [PocketMessage]
    func sendMessage(sessionId: String, text: String) async throws -> PocketSendReceipt
    func fetchMarkdownDocument(
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String
    ) async throws -> PocketMarkdownDocument
}

// MARK: - Live KMP Adapter (AgentPocketProtocol.xcframework + Apple Darwin Engine)

final class KmpGatewayClientAdapter: GatewayClientProtocol {
    private let client: IosGatewayClient

    init(config: GatewayConnectionConfig, timeoutMillis: Int64 = 15_000) {
        self.client = IosGatewayClient(
            gatewayOrigin: config.normalizedOrigin,
            appKey: config.appKey.trimmingCharacters(in: .whitespacesAndNewlines),
            timeoutMillis: timeoutMillis
        )
    }

    deinit {
        client.close()
    }

    func checkHealth() async throws -> PocketHealthSummary {
        do {
            let result = try await client.health(etag: nil)
            guard let payload = result.payload else {
                throw PocketGatewayError.httpStatus(Int(result.statusCode))
            }
            return PocketHealthSummary(
                ok: payload.ok,
                app: payload.app,
                version: payload.version,
                gatewayId: payload.gatewayId,
                sessionWritesHeld: payload.sessionWritesHeld
            )
        } catch let error as PocketGatewayError {
            throw error
        } catch {
            throw PocketGatewayError.transport(error.localizedDescription)
        }
    }

    func listSessions(limit: Int = 60, query: String? = nil) async throws -> [PocketSession] {
        do {
            let result = try await client.listSessions(
                limit: Int32(limit),
                agent: "all",
                query: query?.trimmingCharacters(in: .whitespacesAndNewlines),
                etag: nil
            )
            guard let payload = result.payload else {
                throw PocketGatewayError.httpStatus(Int(result.statusCode))
            }
            return payload.sessions.map { item in
                PocketSession(
                    id: item.id,
                    agent: item.agent,
                    title: item.resolvedTitle,
                    preview: item.preview,
                    status: item.status,
                    writable: item.writable,
                    updatedAt: item.updatedAt,
                    timestampMs: item.timestampMs,
                    turnCount: Int(item.turnCount),
                    projectName: item.resolvedProjectName,
                    runHeadline: item.runHeadline
                )
            }
        } catch let error as PocketGatewayError {
            throw error
        } catch {
            throw PocketGatewayError.transport(error.localizedDescription)
        }
    }

    func fetchMessages(sessionId: String, limit: Int = 50) async throws -> [PocketMessage] {
        do {
            let result = try await client.fetchMessages(
                sessionId: sessionId,
                limit: Int32(limit),
                before: nil,
                etag: nil
            )
            guard let payload = result.payload else {
                throw PocketGatewayError.httpStatus(Int(result.statusCode))
            }
            return payload.messages.enumerated().map { idx, msg in
                let fallbackId = msg.id.isEmpty ? "msg-\(idx)" : msg.id
                let refs = msg.documentRefs.map { ref in
                    PocketDocumentRef(
                        refIndex: Int(ref.refIndex),
                        label: ref.label,
                        ext: ref.ext,
                        rev: ref.rev
                    )
                }
                return PocketMessage(
                    id: fallbackId,
                    role: msg.role,
                    kind: msg.kind,
                    text: msg.text,
                    createdAt: msg.createdAt,
                    timestampMs: msg.timestampMs,
                    status: msg.status,
                    truncated: msg.truncated,
                    documentRefs: refs
                )
            }
        } catch let error as PocketGatewayError {
            throw error
        } catch {
            throw PocketGatewayError.transport(error.localizedDescription)
        }
    }

    func sendMessage(sessionId: String, text: String) async throws -> PocketSendReceipt {
        do {
            let result = try await client.sendMessage(
                sessionId: sessionId,
                text: text,
                operationId: nil
            )
            guard let receipt = result.receipt else {
                throw PocketGatewayError.httpStatus(Int(result.statusCode))
            }
            return PocketSendReceipt(
                operationId: receipt.operationId,
                state: receipt.resolvedState,
                queued: receipt.queued
            )
        } catch let error as PocketGatewayError {
            throw error
        } catch {
            throw PocketGatewayError.transport(error.localizedDescription)
        }
    }

    func fetchMarkdownDocument(
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String
    ) async throws -> PocketMarkdownDocument {
        do {
            let result = try await client.fetchMarkdownDocument(
                sessionId: sessionId,
                messageId: messageId,
                refIndex: Int32(refIndex),
                rev: rev,
                etag: nil
            )
            guard let doc = result.payload else {
                throw PocketGatewayError.httpStatus(Int(result.statusCode))
            }
            return PocketMarkdownDocument(
                sessionId: doc.sessionId,
                messageId: doc.messageId,
                refIndex: Int(doc.refIndex),
                title: doc.resolvedTitle,
                displayPath: doc.displayPath,
                content: doc.content,
                truncated: doc.truncated,
                revision: doc.revision,
                byteLength: Int(doc.byteLength)
            )
        } catch let error as PocketGatewayError {
            throw error
        } catch {
            throw PocketGatewayError.transport(error.localizedDescription)
        }
    }
}

// MARK: - App State Coordinator

@MainActor
final class AgentPocketAppState: ObservableObject {
    @Published var config: GatewayConnectionConfig
    @Published var sessions: [PocketSession] = []
    @Published var selectedSessionId: String?
    @Published var isLoadingSessions = false
    @Published var sessionsError: String?
    @Published var showSettings = false

    private var customClientFactory: ((GatewayConnectionConfig) -> any GatewayClientProtocol)?
    private var cachedClient: (config: GatewayConnectionConfig, client: any GatewayClientProtocol)?

    init(
        config: GatewayConnectionConfig = .load(),
        clientFactory: ((GatewayConnectionConfig) -> any GatewayClientProtocol)? = nil
    ) {
        self.config = config
        self.customClientFactory = clientFactory
    }

    var selectedSession: PocketSession? {
        guard let selectedSessionId else { return nil }
        return sessions.first(where: { $0.id == selectedSessionId })
    }

    func client(for targetConfig: GatewayConnectionConfig? = nil) throws -> any GatewayClientProtocol {
        let effective = targetConfig ?? config
        guard effective.isValid else {
            throw PocketGatewayError.invalidConfiguration
        }
        if let cached = cachedClient, cached.config == effective {
            return cached.client
        }
        let created: any GatewayClientProtocol = customClientFactory?(effective)
            ?? KmpGatewayClientAdapter(config: effective)
        cachedClient = (effective, created)
        return created
    }

    func updateConfig(_ newConfig: GatewayConnectionConfig) {
        config = newConfig
        newConfig.save()
        cachedClient = nil
    }

    func refreshSessions(query: String? = nil) async {
        guard config.isValid else {
            sessionsError = PocketGatewayError.invalidConfiguration.errorDescription
            return
        }
        isLoadingSessions = true
        sessionsError = nil
        defer { isLoadingSessions = false }
        do {
            let api = try client()
            let fetched = try await api.listSessions(limit: 60, query: query)
            sessions = fetched
        } catch {
            sessionsError = error.localizedDescription
        }
    }
}

// MARK: - Preview & Test Mock Client

final class PreviewMockGatewayClient: GatewayClientProtocol {
    private var storedMessages: [String: [PocketMessage]] = [
        "codex:ios-mvp": [
            PocketMessage(
                id: "m-1",
                role: "user",
                kind: "",
                text: "请输出 iOS SwiftUI + KMP 协议层的实施计划文档。",
                createdAt: "2026-12-10T06:00:00Z",
                timestampMs: 1_796_882_400_000,
                status: "final",
                truncated: false,
                documentRefs: []
            ),
            PocketMessage(
                id: "m-2",
                role: "assistant",
                kind: "",
                text: "计划与 ADR 草案已就绪，点击下方文档芯片可以直接审阅全文并一键回传审阅意见。",
                createdAt: "2026-12-10T06:01:30Z",
                timestampMs: 1_796_882_490_000,
                status: "final",
                truncated: false,
                documentRefs: [
                    PocketDocumentRef(
                        refIndex: 0,
                        label: "docs/adr/0002-ios-swiftui-monorepo-kmp-protocol.md",
                        ext: ".md",
                        rev: "preview-rev-1"
                    ),
                ]
            ),
        ],
    ]

    func checkHealth() async throws -> PocketHealthSummary {
        PocketHealthSummary(
            ok: true,
            app: "agent-pocket-gateway",
            version: "0.9.0-preview",
            gatewayId: "preview-gw",
            sessionWritesHeld: false
        )
    }

    func listSessions(limit: Int, query: String?) async throws -> [PocketSession] {
        let all = [
            PocketSession(
                id: "codex:ios-mvp",
                agent: "codex",
                title: "iOS SwiftUI MVP & KMP Protocol",
                preview: "计划与 ADR 草案已就绪，点击审阅全文",
                status: "running",
                writable: true,
                updatedAt: "2026-12-10T06:01:30Z",
                timestampMs: 1_796_882_490_000,
                turnCount: 6,
                projectName: "AgentPocket",
                runHeadline: "Compiling XCFramework"
            ),
            PocketSession(
                id: "antigravity:design-review",
                agent: "antigravity",
                title: "Gateway Wire Contract Check",
                preview: "验证 /api/agents/sessions 与 Markdown 预览协议",
                status: "idle",
                writable: true,
                updatedAt: "2026-12-10T05:40:00Z",
                timestampMs: 1_796_881_200_000,
                turnCount: 14,
                projectName: "AgentPocket",
                runHeadline: nil
            ),
        ]
        guard let q = query?.trimmingCharacters(in: .whitespacesAndNewlines), !q.isEmpty else {
            return all
        }
        return all.filter {
            $0.title.localizedCaseInsensitiveContains(q) || $0.preview.localizedCaseInsensitiveContains(q)
        }
    }

    func fetchMessages(sessionId: String, limit: Int) async throws -> [PocketMessage] {
        storedMessages[sessionId] ?? []
    }

    func sendMessage(sessionId: String, text: String) async throws -> PocketSendReceipt {
        let opId = "preview_\(UUID().uuidString.prefix(8))"
        let appended = PocketMessage(
            id: opId,
            role: "user",
            kind: "",
            text: text,
            createdAt: ISO8601DateFormatter().string(from: Date()),
            timestampMs: Int64(Date().timeIntervalSince1970 * 1000),
            status: "accepted",
            truncated: false,
            documentRefs: []
        )
        storedMessages[sessionId, default: []].append(appended)
        return PocketSendReceipt(operationId: opId, state: "accepted", queued: false)
    }

    func fetchMarkdownDocument(
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String
    ) async throws -> PocketMarkdownDocument {
        PocketMarkdownDocument(
            sessionId: sessionId,
            messageId: messageId,
            refIndex: refIndex,
            title: "0002-ios-swiftui-monorepo-kmp-protocol.md",
            displayPath: "docs/adr/0002-ios-swiftui-monorepo-kmp-protocol.md",
            content: """
            # ADR 0002: iOS SwiftUI + Shared KMP Protocol

            ## Context
            AgentPocket shares wire DTOs, routing, and Room KMP caching inside `:core:protocol-kmp`.

            ## Decision
            - Build `AgentPocketProtocol.xcframework` with Apple Darwin (`NSURLSession`) engine.
            - Keep iOS presentation 100% native SwiftUI inside `ios-swiftui/`.

            ```swift
            let client = IosGatewayClient(gatewayOrigin: origin, appKey: key, timeoutMillis: 15_000)
            ```
            """,
            truncated: false,
            revision: rev.isEmpty ? "preview-rev-1" : rev,
            byteLength: 382
        )
    }
}
