# Keep ServiceLoader-discovered feature extensions and UI skin plugin providers
-keep class * implements com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension { public <init>(); }
-keep class * implements com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider { public <init>(); }
