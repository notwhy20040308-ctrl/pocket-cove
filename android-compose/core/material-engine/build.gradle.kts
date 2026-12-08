plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.compose.compiler)
}

android {
  namespace = "com.lumi.agentpocket.material.engine"
  compileSdk = 36

  defaultConfig {
    minSdk = 28
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }

  buildFeatures {
    compose = true
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.foundation)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.graphics.core)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.yandex.div)
  implementation(libs.yandex.div.core)
  testImplementation(libs.junit)
  testImplementation("org.json:json:20240303")
}
