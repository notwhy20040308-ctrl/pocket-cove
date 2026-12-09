plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kmp.library)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
  alias(libs.plugins.androidx.room)
}

kotlin {
  jvmToolchain(21)
  jvm {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
  }
  android {
    namespace = "com.lumi.agentpocket.protocol"
    compileSdk = 36
    minSdk = 28
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
  }
  sourceSets {
    commonMain.dependencies {
      api(libs.ktor.client.core)
      api(libs.kotlinx.coroutines.core)
      implementation(libs.androidx.room.runtime)
      implementation(libs.androidx.sqlite.bundled)
      implementation(libs.ktor.client.cio)
      implementation(libs.ktor.client.content.negotiation)
      implementation(libs.ktor.serialization.kotlinx.json)
      implementation(libs.kotlinx.serialization.json)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.ktor.client.mock)
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}

dependencies {
  add("kspJvm", libs.androidx.room.compiler)
  add("kspAndroid", libs.androidx.room.compiler)
}

room {
  schemaDirectory("$projectDir/schemas")
}
