# Keep ServiceLoader-discovered feature extensions and UI skin plugin providers (interfaces + implementations)
-keep interface com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension { *; }
-keep class * implements com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension { public <init>(); }
-keep interface com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider { *; }
-keep class * implements com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider { public <init>(); }
