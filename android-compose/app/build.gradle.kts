import java.io.File

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "com.lumi.agentpocket"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.pocketcove.app"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    minSdk = 28
    targetSdk = 35
    versionCode = providers.gradleProperty("appVersionCode").orNull?.toIntOrNull() ?: 1
    versionName = providers.gradleProperty("appVersionName").orNull ?: "0.1.0"
  }

  signingConfigs {
    val ksPath = providers.gradleProperty("AGENT_POCKET_KEYSTORE_PATH").orNull
      ?: System.getenv("AGENT_POCKET_KEYSTORE_PATH")
    val ksPassword = providers.gradleProperty("AGENT_POCKET_KEYSTORE_PASSWORD").orNull
      ?: System.getenv("AGENT_POCKET_KEYSTORE_PASSWORD")
    val keyAliasValue = providers.gradleProperty("AGENT_POCKET_KEY_ALIAS").orNull
      ?: System.getenv("AGENT_POCKET_KEY_ALIAS")
    val keyPasswordValue = providers.gradleProperty("AGENT_POCKET_KEY_PASSWORD").orNull
      ?: System.getenv("AGENT_POCKET_KEY_PASSWORD")
    val ksFile = ksPath?.takeIf { it.isNotBlank() }?.let(::File)
    if (ksFile != null && ksFile.isFile && !ksPassword.isNullOrBlank() && !keyAliasValue.isNullOrBlank()) {
      create("pocketRelease") {
        storeFile = ksFile
        storePassword = ksPassword
        keyAlias = keyAliasValue
        keyPassword = keyPasswordValue?.takeIf { it.isNotBlank() } ?: ksPassword
        if (ksFile.extension.equals("p12", ignoreCase = true) || ksFile.extension.equals("pfx", ignoreCase = true)) {
          storeType = "PKCS12"
        }
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      signingConfigs.findByName("pocketRelease")?.let { signingConfig = it }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    debug {
      // Uses Android's standard automatic debug signing.
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    shaders = false
  }
  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  implementation(project(":core:ui-contract"))
  implementation(project(":core:ui-components"))
  implementation(project(":core:material-engine"))
  implementation(project(":core:block-host"))
  implementation(project(":skins:skin-glass"))
  implementation(project(":skins:skin-paper"))
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.core)
  androidTestImplementation(composeBom)
  androidTestImplementation("androidx.compose.ui:ui-test-junit4")
  debugImplementation("androidx.compose.ui:ui-test-manifest")
  debugImplementation(libs.androidx.compose.ui.tooling)

  // Lean high-craft UI libraries: Apple Continuous Squircle, Haze 1.7.2 cross-version real-time blur, Full Material 3 Markdown, Coil 3
  implementation(libs.kyant.capsule)
  implementation(libs.haze)
  implementation(libs.haze.materials)
  implementation(libs.markdown.m3)
  implementation(libs.coil.compose)

  // Pure Apache-2.0 in-app QR pairing scanner (zero GMS / zero proprietary ML Kit)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.zxing.core)

  implementation("org.apache.commons:commons-compress:1.28.0")
  testImplementation(libs.junit)
  testImplementation("org.json:json:20250517")
}
