# AgentPocket Release R8 optimization rules (P-2HG)
# Enables full Compose lambda inlining, modifier chain flattening, and bytecode optimization
# while preserving kotlinx.serialization models, theme SDK contracts, and native libraries.

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# kotlinx.serialization
-keep,includedescriptorclasses class com.lumi.agentpocket.**$$serializer { *; }
-keepclassmembers class com.lumi.agentpocket.** {
    *** Companion;
}
-keepclasseswithmembers class com.lumi.agentpocket.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.lumi.agentpocket.** { *; }

# Keep Android components, WebView @JavascriptInterface bridges & Theme SDK public interfaces
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.lumi.agentpocket.theme.sdk.** { *; }

# Keep ServiceLoader-discovered UI skin plugin providers & feature extensions (interfaces + implementations)
-keep interface com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider { *; }
-keep class * implements com.lumi.agentpocket.ui.contract.registry.UiSkinPluginProvider { public <init>(); }
-keep interface com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension { *; }
-keep class * implements com.lumi.agentpocket.ui.contract.extension.PocketFeatureExtension { public <init>(); }

# Keep Kyant backdrop / capsule, Markdown, graphics-core EGL JNI, and DivKit runtime classes safely
-keep class com.kyant.** { *; }
-keep class dev.chrisbanes.haze.** { *; }
-keep class org.intellij.markdown.** { *; }
-keep class androidx.opengl.** { *; }
-keep class androidx.graphics.opengl.** { *; }
-keep class com.yandex.div.** { *; }
-keep class com.yandex.div2.** { *; }

# Suppress benign warnings from optional transitive JVM references
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
-dontwarn sun.misc.Unsafe
-dontwarn java.lang.invoke.StringConcatFactory
-dontwarn org.apache.commons.compress.**
-dontwarn com.google.zxing.**
