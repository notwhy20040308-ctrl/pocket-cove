import groovy.json.JsonSlurper
import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.androidx.baselineprofile)
}

abstract class GenerateBrandResourcesTask : DefaultTask() {
  @get:Input
  abstract val brandName: Property<String>

  @get:Input
  abstract val brandNameZh: Property<String>

  @get:Input
  abstract val brandShortZh: Property<String>

  @get:OutputDirectory
  abstract val outputDir: DirectoryProperty

  @TaskAction
  fun generate() {
    val outRoot = outputDir.get().asFile
    writeBrandStringsXml(File(outRoot, "values"), brandName.get(), brandName.get())
    writeBrandStringsXml(File(outRoot, "values-zh"), brandNameZh.get(), brandShortZh.get())
  }

  private fun writeBrandStringsXml(dir: File, appName: String, brandShort: String) {
    dir.mkdirs()
    val xml = buildString {
      appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
      appendLine("<resources>")
      appendLine("""    <string name="app_name">${escapeAndroidXmlString(appName)}</string>""")
      appendLine("""    <string name="app_brand_short">${escapeAndroidXmlString(brandShort)}</string>""")
      appendLine("</resources>")
    }
    File(dir, "brand_strings.xml").writeText(xml, Charsets.UTF_8)
  }

  private fun escapeAndroidXmlString(raw: String): String {
    val sb = StringBuilder(raw.length)
    for ((index, ch) in raw.withIndex()) {
      when (ch) {
        '&' -> sb.append("&amp;")
        '<' -> sb.append("&lt;")
        '>' -> sb.append("&gt;")
        '\\' -> sb.append("\\\\")
        '\'' -> sb.append("\\'")
        '"' -> sb.append("\\\"")
        '\n' -> sb.append("\\n")
        '\t' -> sb.append("\\t")
        '@', '?' -> {
          if (index == 0) sb.append('\\')
          sb.append(ch)
        }
        else -> sb.append(ch)
      }
    }
    return sb.toString()
  }
}

data class LoadedBrandConfig(
  val brandName: String = "Pocket Cove",
  val brandNameZh: String = "Pocket Cove",
  val brandShortZh: String = "Pocket Cove",
  val androidPackageName: String = "com.pocketcove.app",
  val androidDefaultVersionCode: Int = 1,
  val androidDefaultVersionName: String = "0.1.0",
  val androidMinifyRelease: Boolean = false,
  val androidKeystorePath: String? = null,
  val androidKeystorePasswordFile: String? = null,
  val androidKeystoreAlias: String? = null,
)

fun readBrandJsonMap(file: File, required: Boolean = false): Map<String, Any?> {
  val text = providers.fileContents(layout.projectDirectory.file(file.absolutePath)).asText.orNull
  if (text == null) {
    if (required) {
      throw GradleException("Brand config file not found: ${file.absolutePath}")
    }
    return emptyMap()
  }
  val parsed = JsonSlurper().parseText(text)
  if (parsed !is Map<*, *>) {
    throw GradleException("Brand config file must contain a JSON object: ${file.absolutePath}")
  }
  @Suppress("UNCHECKED_CAST")
  return parsed as Map<String, Any?>
}

fun Map<String, Any?>.nonBlankString(key: String): String? =
  (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }

fun Map<String, Any?>.positiveInt(key: String): Int? =
  (this[key] as? Number)?.toInt()?.takeIf { it > 0 }

fun Map<String, Any?>.boolOrNull(key: String): Boolean? =
  this[key] as? Boolean

val repoRootDir: File? = rootDir.parentFile
val privateOverlayDir: File? = providers.gradleProperty("privateOverlayDir")
  .orElse(providers.environmentVariable("AGENT_POCKET_OVERLAY_DIR"))
  .orNull
  ?.trim()
  ?.takeIf { it.isNotEmpty() }
  ?.let(::File)
  ?.takeIf { it.isDirectory }
val privateJavaDir: File? = providers.gradleProperty("privateJavaDir")
  .orNull
  ?.trim()
  ?.takeIf { it.isNotEmpty() }
  ?.let(::File)
  ?.takeIf { it.isDirectory }
val privateAssetsDir: File? = providers.gradleProperty("privateAssetsDir")
  .orNull
  ?.trim()
  ?.takeIf { it.isNotEmpty() }
  ?.let(::File)
  ?.takeIf { it.isDirectory }
val overlayResDir: File? = privateOverlayDir?.resolve("android-compose/app-res")?.takeIf { it.isDirectory }

val excludeInternalBrand = providers.gradleProperty("excludeInternalBrand")
  .orNull
  ?.trim()
  .equals("true", ignoreCase = true)
val customBrandFileProp = providers.gradleProperty("brandConfigFile")
  .orNull
  ?.trim()
  ?.takeIf { it.isNotEmpty() }

val mergedBrandMap = linkedMapOf<String, Any?>()
if (repoRootDir != null) {
  mergedBrandMap.putAll(readBrandJsonMap(repoRootDir.resolve("config/brand.json")))
  if (!excludeInternalBrand) {
    mergedBrandMap.putAll(readBrandJsonMap(repoRootDir.resolve("config/brand.internal.json")))
    privateOverlayDir?.resolve("config/brand.internal.json")?.let { overlayBrand ->
      mergedBrandMap.putAll(readBrandJsonMap(overlayBrand))
    }
  }
}
if (customBrandFileProp != null) {
  val rawFile = File(customBrandFileProp)
  val resolvedCustomFile = if (rawFile.isAbsolute) {
    rawFile
  } else {
    val fromRepo = repoRootDir?.resolve(customBrandFileProp)
    if (fromRepo != null && fromRepo.isFile) fromRepo else rootDir.resolve(customBrandFileProp)
  }
  mergedBrandMap.putAll(readBrandJsonMap(resolvedCustomFile, required = true))
}

val loadedBrand = LoadedBrandConfig(
  brandName = mergedBrandMap.nonBlankString("brandName") ?: "Pocket Cove",
  brandNameZh = mergedBrandMap.nonBlankString("brandNameZh")
    ?: mergedBrandMap.nonBlankString("brandName")
    ?: "Pocket Cove",
  brandShortZh = mergedBrandMap.nonBlankString("brandShortZh")
    ?: mergedBrandMap.nonBlankString("brandNameZh")
    ?: mergedBrandMap.nonBlankString("brandName")
    ?: "Pocket Cove",
  androidPackageName = mergedBrandMap.nonBlankString("androidPackageName") ?: "com.pocketcove.app",
  androidDefaultVersionCode = mergedBrandMap.positiveInt("androidDefaultVersionCode") ?: 1,
  androidDefaultVersionName = mergedBrandMap.nonBlankString("androidDefaultVersionName") ?: "0.1.0",
  androidMinifyRelease = mergedBrandMap.boolOrNull("androidMinifyRelease") ?: false,
  androidKeystorePath = mergedBrandMap.nonBlankString("androidKeystorePath"),
  androidKeystorePasswordFile = mergedBrandMap.nonBlankString("androidKeystorePasswordFile"),
  androidKeystoreAlias = mergedBrandMap.nonBlankString("androidKeystoreAlias"),
)

android {
  namespace = "com.lumi.agentpocket"
  compileSdk = 36

  defaultConfig {
    applicationId = loadedBrand.androidPackageName
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    minSdk = 28
    targetSdk = 35
    versionCode = providers.gradleProperty("appVersionCode").orNull?.toIntOrNull()
      ?: loadedBrand.androidDefaultVersionCode
    versionName = providers.gradleProperty("appVersionName").orNull
      ?: loadedBrand.androidDefaultVersionName
  }

  signingConfigs {
    val envOrPropKsPath = providers.gradleProperty("AGENT_POCKET_KEYSTORE_PATH").orNull
      ?: providers.environmentVariable("AGENT_POCKET_KEYSTORE_PATH").orNull
    val envOrPropKsPassword = providers.gradleProperty("AGENT_POCKET_KEYSTORE_PASSWORD").orNull
      ?: providers.environmentVariable("AGENT_POCKET_KEYSTORE_PASSWORD").orNull
    val envOrPropKeyAlias = providers.gradleProperty("AGENT_POCKET_KEY_ALIAS").orNull
      ?: providers.environmentVariable("AGENT_POCKET_KEY_ALIAS").orNull
    val envOrPropKeyPassword = providers.gradleProperty("AGENT_POCKET_KEY_PASSWORD").orNull
      ?: providers.environmentVariable("AGENT_POCKET_KEY_PASSWORD").orNull

    val resolvedKsPath = envOrPropKsPath?.trim()?.takeIf { it.isNotEmpty() }
      ?: loadedBrand.androidKeystorePath
    val resolvedKeyAlias = envOrPropKeyAlias?.trim()?.takeIf { it.isNotEmpty() }
      ?: loadedBrand.androidKeystoreAlias
    val resolvedKsPassword = envOrPropKsPassword?.trim()?.takeIf { it.isNotEmpty() }
      ?: loadedBrand.androidKeystorePasswordFile?.let { passPath ->
        providers.fileContents(layout.projectDirectory.file(File(passPath).absolutePath))
          .asText
          .orNull
          ?.trim()
          ?.takeIf { it.isNotEmpty() }
      }
    val resolvedKeyPassword = envOrPropKeyPassword?.trim()?.takeIf { it.isNotEmpty() }
      ?: resolvedKsPassword

    val ksFile = resolvedKsPath?.let(::File)
    if (ksFile != null && ksFile.isFile && !resolvedKsPassword.isNullOrBlank() && !resolvedKeyAlias.isNullOrBlank()) {
      create("pocketRelease") {
        storeFile = ksFile
        storePassword = resolvedKsPassword
        keyAlias = resolvedKeyAlias
        keyPassword = resolvedKeyPassword ?: resolvedKsPassword
        if (ksFile.extension.equals("p12", ignoreCase = true) || ksFile.extension.equals("pfx", ignoreCase = true)) {
          storeType = "PKCS12"
        }
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = loadedBrand.androidMinifyRelease
      isShrinkResources = loadedBrand.androidMinifyRelease
      signingConfigs.findByName("pocketRelease")?.let { signingConfig = it }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    create("benchmark") {
      initWith(getByName("release"))
      applicationIdSuffix = ".benchmark"
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += "release"
    }
    create("nonMinifiedBenchmark") {
      initWith(getByName("benchmark"))
      isMinifyEnabled = false
      isShrinkResources = false
    }
    debug {
      if (providers.gradleProperty("themeCandidate").isPresent) applicationIdSuffix = ".themeqa"
      signingConfigs.findByName("pocketRelease")?.let { signingConfig = it }
    }
  }
  sourceSets.configureEach {
    if (name == "main") {
      if (privateJavaDir != null) {
        java.directories.add(privateJavaDir.absolutePath)
      } else {
        java.directories.add("src/ossConfig/java")
      }
      if (overlayResDir != null) {
        res.directories.add(overlayResDir.absolutePath)
      } else {
        res.directories.add("src/ossRes")
      }
    }
    if (name == "nonMinifiedBenchmark" || name == "benchmarkBenchmark") {
      manifest.srcFile("src/benchmark/AndroidManifest.xml")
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

androidComponents.onVariants { variant ->
  if (variant.buildType != "debug" && variant.buildType != "release") {
    variant.sources.kotlin?.addStaticSourceDirectory("src/release/kotlin")
  }
  val variantCap = variant.name.replaceFirstChar { it.uppercaseChar() }
  val generateBrandRes = tasks.register<GenerateBrandResourcesTask>("generate${variantCap}BrandResources") {
    group = "build"
    description = "Generates brand_strings.xml for ${variant.name} from config/brand*.json."
    brandName.set(loadedBrand.brandName)
    brandNameZh.set(loadedBrand.brandNameZh)
    brandShortZh.set(loadedBrand.brandShortZh)
  }
  variant.sources.res?.addGeneratedSourceDirectory(
    generateBrandRes,
    GenerateBrandResourcesTask::outputDir,
  )
  if (privateAssetsDir != null) {
    variant.sources.assets?.addStaticSourceDirectory(privateAssetsDir.absolutePath)
  }
}

baselineProfile {
  automaticGenerationDuringBuild = false
}

dependencies {
  baselineProfile(project(":benchmarks"))
  implementation(libs.androidx.profileinstaller)
  implementation(project(":core:protocol-kmp"))
  implementation(project(":core:ui-contract"))
  implementation(project(":core:ui-components"))
  implementation(project(":core:material-engine"))
  rootProject.subprojects
    .filter { it.path.startsWith(":skins:") }
    .sortedBy { it.path }
    .forEach { skinProject ->
      implementation(skinProject)
    }
  rootProject.subprojects
    .filter { it.path.startsWith(":extensions:") }
    .sortedBy { it.path }
    .forEach { extProject ->
      implementation(extProject)
    }
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)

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

tasks.named("check") {
  dependsOn(rootProject.tasks.named("verifyStructureGates"))
}
