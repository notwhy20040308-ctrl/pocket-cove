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

val isWindowsHost = System.getProperty("os.name").lowercase().contains("win")

tasks.register<Exec>("verifyStructureGates") {
  group = "verification"
  description = "Runs android-compose/tools/check_structure.py architecture, theme decoupling, and Material3 hard gates."
  workingDir(layout.projectDirectory.asFile)
  commandLine(
    if (isWindowsHost) "python" else "python3",
    "-B",
    "-X",
    "utf8",
    "tools/check_structure.py",
  )
}
