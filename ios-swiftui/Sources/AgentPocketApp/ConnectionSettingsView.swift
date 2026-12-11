import SwiftUI

struct ConnectionSettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var appState: AgentPocketAppState

    @State private var gatewayOrigin: String
    @State private var appKey: String
    @State private var isTesting = false
    @State private var healthResult: PocketHealthSummary?
    @State private var testError: String?

    init(appState: AgentPocketAppState) {
        self.appState = appState
        _gatewayOrigin = State(initialValue: appState.config.gatewayOrigin)
        _appKey = State(initialValue: appState.config.appKey)
    }

    private var draftConfig: GatewayConnectionConfig {
        GatewayConnectionConfig(gatewayOrigin: gatewayOrigin, appKey: appKey)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("http://10.0.0.100:8899", text: $gatewayOrigin)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textContentType(.URL)

                    SecureField("X-Pocket-App-Key", text: $appKey)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("网关连接")
                } footer: {
                    Text("网关地址保存在本地设置，App Key 加密存储在 iOS Keychain。局域网 HTTP 网关已通过 NSAllowsLocalNetworking 放行。")
                }

                Section("连通性测试") {
                    Button {
                        Task { await runHealthCheck() }
                    } label: {
                        HStack {
                            Label("测试 /api/health", systemImage: "antenna.radiowaves.left.and.right")
                            Spacer()
                            if isTesting {
                                ProgressView()
                            }
                        }
                    }
                    .disabled(!draftConfig.isValid || isTesting)

                    if let health = healthResult {
                        VStack(alignment: .leading, spacing: 6) {
                            Label("连接正常 (\(health.app) v\(health.version))", systemImage: "checkmark.circle.fill")
                                .foregroundStyle(.green)
                                .font(.subheadline.weight(.semibold))
                            Text("Gateway ID: \(health.gatewayId)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            if health.sessionWritesHeld {
                                Label("当前网关处于只读/切换保护状态", systemImage: "exclamationmark.triangle.fill")
                                    .font(.caption)
                                    .foregroundStyle(.orange)
                            }
                        }
                        .padding(.vertical, 4)
                    }

                    if let testError {
                        Label(testError, systemImage: "xmark.octagon.fill")
                            .font(.caption)
                            .foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("连接设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        appState.updateConfig(draftConfig)
                        dismiss()
                        Task { await appState.refreshSessions() }
                    }
                    .disabled(!draftConfig.isValid)
                }
            }
        }
    }

    private func runHealthCheck() async {
        isTesting = true
        healthResult = nil
        testError = nil
        defer { isTesting = false }
        do {
            let api = try appState.client(for: draftConfig)
            healthResult = try await api.checkHealth()
        } catch {
            testError = error.localizedDescription
        }
    }
}

#Preview {
    ConnectionSettingsView(
        appState: AgentPocketAppState(
            config: GatewayConnectionConfig(gatewayOrigin: "http://10.0.0.8:8899", appKey: "preview-key"),
            clientFactory: { _ in PreviewMockGatewayClient() }
        )
    )
}
