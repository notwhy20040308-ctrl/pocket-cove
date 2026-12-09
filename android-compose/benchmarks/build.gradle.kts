plugins {
  alias(libs.plugins.android.test)
  alias(libs.plugins.androidx.baselineprofile)
}

android {
  namespace = "com.lumi.agentpocket.benchmarks"
  compileSdk = 36
  targetProjectPath = ":app"
  experimentalProperties["android.experimental.self-instrumenting"] = true

  defaultConfig {
    minSdk = 28
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
  }
  buildTypes.create("benchmark") {
    isDebuggable = true
    signingConfig = signingConfigs.getByName("debug")
    matchingFallbacks += "release"
  }
}

androidComponents {
  beforeVariants(selector().withBuildType("benchmark")) { it.enable = true }
}

baselineProfile {
  useConnectedDevices = true
}

dependencies {
  implementation(libs.androidx.benchmark.macro.junit4)
  implementation(libs.androidx.test.uiautomator)
  implementation(libs.androidx.test.junit)
}
