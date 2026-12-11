import SwiftUI

@main
struct AgentPocketApp: App {
    @StateObject private var appState = AgentPocketAppState()

    var body: some Scene {
        WindowGroup {
            NavigationSplitView {
                SessionListView(appState: appState)
            } detail: {
                if let session = appState.selectedSession {
                    ChatDetailView(session: session, appState: appState)
                } else {
                    ContentUnavailableView {
                        Label("选择一个会话", systemImage: "bubble.left.and.bubble.right")
                    } description: {
                        Text("从左侧列表进入会话、审阅 Markdown 方案文档，或点击右上角配置网关连接。")
                    } actions: {
                        if !appState.config.isValid {
                            Button("配置网关连接") {
                                appState.showSettings = true
                            }
                            .buttonStyle(.borderedProminent)
                        }
                    }
                }
            }
            .sheet(isPresented: $appState.showSettings) {
                ConnectionSettingsView(appState: appState)
            }
        }
    }
}
