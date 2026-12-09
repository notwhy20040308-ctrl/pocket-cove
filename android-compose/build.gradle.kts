// Top-level build file where you can add configuration options common to all sub-projects/modules.
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.android.test) apply false
  alias(libs.plugins.androidx.baselineprofile) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.ksp) apply false
  alias(libs.plugins.androidx.room) apply false
  alias(libs.plugins.android.kmp.library) apply false
  alias(libs.plugins.ktlint) apply false
}

subprojects {
  pluginManager.apply("org.jlleitschuh.gradle.ktlint")
  extensions.configure<KtlintExtension> {
    version.set("1.8.0")
    baseline.set(layout.projectDirectory.file("config/ktlint-baseline.xml"))
    filter {
      exclude("**/*.kts")
    }
  }
}
