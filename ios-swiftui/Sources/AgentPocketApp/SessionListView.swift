import SwiftUI

/// Progressive Apple-native material chrome: uses Liquid Glass on iOS 26 SDK+ and
/// `.ultraThinMaterial` on iOS 17–25 without any platform-emulation hacks.
struct AdaptiveMaterialChromeModifier: ViewModifier {
    var cornerRadius: CGFloat = 16

    func body(content: Content) -> some View {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            content
                .glassEffect(.regular, in: .rect(cornerRadius: cornerRadius))
        } else {
            materialFallback(content)
        }
        #else
        materialFallback(content)
        #endif
    }

    @ViewBuilder
    private func materialFallback(_ content: Content) -> some View {
        content
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(.primary.opacity(0.08), lineWidth: 0.5)
            )
    }
}

extension View {
    func adaptiveMaterialChrome(cornerRadius: CGFloat = 16) -> some View {
        modifier(AdaptiveMaterialChromeModifier(cornerRadius: cornerRadius))
    }
}

struct SessionListView: View {
    @ObservedObject var appState: AgentPocketAppState
    @State private var searchText = ""

    private var filteredSessions: [PocketSession] {
        let trimmed = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return appState.sessions }
        return appState.sessions.filter { session in
            session.title.localizedCaseInsensitiveContains(trimmed)
                || session.preview.localizedCaseInsensitiveContains(trimmed)
                || session.agent.localizedCaseInsensitiveContains(trimmed)
                || (session.projectName?.localizedCaseInsensitiveContains(trimmed) ?? false)
        }
    }

    var body: some View {
        Group {
            if !appState.config.isValid {
                ContentUnavailableView {
                    Label("尚未连接网关", systemImage: "network.slash")
                } description: {
                    Text("配置本地或局域网 AgentPocket 网关地址与 App Key 后即可同步会话。")
                } actions: {
                    Button("配置网关连接") {
                        appState.showSettings = true
                    }
                    .buttonStyle(.borderedProminent)
                }
            } else if appState.sessions.isEmpty && appState.isLoadingSessions {
                ProgressView("正在同步会话…")
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if filteredSessions.isEmpty {
                ContentUnavailableView {
                    Label(searchText.isEmpty ? "暂无会话" : "没有匹配的会话", systemImage: "tray")
                } description: {
                    Text(appState.sessionsError ?? "下拉刷新以从网关拉取最新会话列表。")
                } actions: {
                    Button("重新加载") {
                        Task { await appState.refreshSessions(query: searchText.isEmpty ? nil : searchText) }
                    }
                    .buttonStyle(.bordered)
                }
            } else {
                List(selection: $appState.selectedSessionId) {
                    if let error = appState.sessionsError {
                        Section {
                            Label(error, systemImage: "exclamationmark.triangle.fill")
                                .font(.footnote)
                                .foregroundStyle(.orange)
                        }
                    }

                    ForEach(filteredSessions) { session in
                        NavigationLink(value: session.id) {
                            SessionRowView(session: session)
                        }
                        .listRowSeparator(.hidden)
                        .listRowInsets(EdgeInsets(top: 6, leading: 12, bottom: 6, trailing: 12))
                        .listRowBackground(Color.clear)
                    }
                }
                .listStyle(.plain)
            }
        }
        .navigationTitle("AgentPocket")
        .searchable(text: $searchText, prompt: "搜索会话、项目或平台")
        .refreshable {
            await appState.refreshSessions(query: searchText.isEmpty ? nil : searchText)
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    appState.showSettings = true
                } label: {
                    Image(systemName: "gearshape")
                }
                .accessibilityLabel("连接设置")
            }
        }
        .task(id: appState.config) {
            if appState.config.isValid {
                await appState.refreshSessions()
            }
        }
    }
}

private struct SessionRowView: View {
    let session: PocketSession

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .center, spacing: 8) {
                PlatformBadge(agent: session.agent)
                if let projectName = session.projectName, !projectName.isEmpty {
                    Text(projectName)
                        .font(.caption2.weight(.medium))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 4)
                StatusPill(status: session.status)
            }

            Text(session.title)
                .font(.headline)
                .foregroundStyle(.primary)
                .lineLimit(2)

            if let headline = session.runHeadline, !headline.isEmpty {
                Label(headline, systemImage: "bolt.horizontal.fill")
                    .font(.caption)
                    .foregroundStyle(.tint)
                    .lineLimit(1)
            } else if !session.preview.isEmpty {
                Text(session.preview)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }

            HStack {
                if session.turnCount > 0 {
                    Text("\(session.turnCount) 轮")
                        .font(.caption2)
                        .foregroundStyle(.tertiary)
                }
                if !session.writable {
                    Label("只读", systemImage: "lock.fill")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                if !session.updatedAt.isEmpty {
                    Text(shortTimestamp(session.updatedAt))
                        .font(.caption2)
                        .foregroundStyle(.tertiary)
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .adaptiveMaterialChrome(cornerRadius: 16)
    }

    private func shortTimestamp(_ iso: String) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let date = formatter.date(from: iso) ?? ISO8601DateFormatter().date(from: iso)
        guard let date else { return String(iso.prefix(16)) }
        return date.formatted(date: .abbreviated, time: .shortened)
    }
}

struct PlatformBadge: View {
    let agent: String

    private var tint: Color {
        switch agent.lowercased() {
        case "codex":
            return .teal
        case "antigravity":
            return .indigo
        case "claude", "claude-code":
            return .orange
        case "ai-studio":
            return .blue
        default:
            return .secondary
        }
    }

    var body: some View {
        Text(agent.uppercased())
            .font(.caption2.weight(.bold))
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .foregroundStyle(tint)
            .background(tint.opacity(0.14), in: Capsule())
    }
}

struct StatusPill: View {
    let status: String

    private var normalized: String { status.lowercased() }

    private var tint: Color {
        switch normalized {
        case "running", "streaming", "applied":
            return .green
        case "waiting", "queued", "accepted":
            return .orange
        case "error", "rejected":
            return .red
        default:
            return .secondary
        }
    }

    private var label: String {
        switch normalized {
        case "running", "streaming":
            return "运行中"
        case "waiting", "queued":
            return "等待中"
        case "error", "rejected":
            return "异常"
        default:
            return "空闲"
        }
    }

    var body: some View {
        HStack(spacing: 4) {
            Circle()
                .fill(tint)
                .frame(width: 6, height: 6)
            Text(label)
                .font(.caption2.weight(.semibold))
        }
        .foregroundStyle(tint)
        .padding(.horizontal, 8)
        .padding(.vertical, 3)
        .background(tint.opacity(0.12), in: Capsule())
    }
}

#Preview {
    NavigationStack {
        SessionListView(
            appState: AgentPocketAppState(
                config: GatewayConnectionConfig(gatewayOrigin: "http://10.0.0.8:8899", appKey: "preview-key"),
                clientFactory: { _ in PreviewMockGatewayClient() }
            )
        )
    }
}
