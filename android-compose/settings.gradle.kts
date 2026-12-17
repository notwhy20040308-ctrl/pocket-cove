pluginManagement {
  repositories {
    if (!System.getenv("CI")?.trim().equals("true", ignoreCase = true)) {
      maven("https://maven.aliyun.com/repository/gradle-plugin")
      maven("https://maven.aliyun.com/repository/google")
      maven("https://maven.aliyun.com/repository/public")
    }
    google {
      content {
        includeGroupByRegex("androidx.*")
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        excludeGroup("com.google.devtools.ksp")
      }
    }
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    if (!System.getenv("CI")?.trim().equals("true", ignoreCase = true)) {
      maven("https://maven.aliyun.com/repository/google")
      maven("https://maven.aliyun.com/repository/public")
    }
    google {
      content {
        includeGroupByRegex("androidx.*")
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        excludeGroup("com.google.devtools.ksp")
      }
    }
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    mavenCentral()
  }
}

rootProject.name = "AgentPocket"

include(":app", ":benchmarks")
include(":core:protocol-kmp", ":core:ui-contract", ":core:ui-components", ":core:material-engine")

val privateOverlayDir = providers.gradleProperty("privateOverlayDir")
  .orElse(providers.environmentVariable("AGENT_POCKET_OVERLAY_DIR"))
  .orNull
  ?.trim()
  ?.takeIf { it.isNotEmpty() }
  ?.let(::file)
  ?.takeIf { it.isDirectory }

val includedSkins = linkedSetOf<String>()
rootDir.resolve("skins")
  .listFiles { dir ->
    dir.isDirectory &&
      dir.name.startsWith("skin-") &&
      dir.resolve("build.gradle.kts").isFile
  }
  ?.sortedBy { it.name }
  ?.forEach { skinDir ->
    includedSkins += skinDir.name
    include(":skins:${skinDir.name}")
  }

privateOverlayDir?.resolve("android-compose/skins")
  ?.listFiles { dir ->
    dir.isDirectory &&
      dir.name.startsWith("skin-") &&
      dir.resolve("build.gradle.kts").isFile
  }
  ?.sortedBy { it.name }
  ?.forEach { skinDir ->
    if (includedSkins.add(skinDir.name)) {
      include(":skins:${skinDir.name}")
      project(":skins:${skinDir.name}").projectDir = skinDir
    }
  }

val excludePrivateExtensions = providers.gradleProperty("excludePrivateExtensions")
  .orNull
  ?.trim()
  .equals("true", ignoreCase = true)

if (!excludePrivateExtensions) {
  val includedExtensions = linkedSetOf<String>()
  rootDir.resolve("extensions")
    .listFiles { dir ->
      dir.isDirectory &&
        dir.name.startsWith("ext-") &&
        dir.resolve("build.gradle.kts").isFile
    }
    ?.sortedBy { it.name }
    ?.forEach { extDir ->
      includedExtensions += extDir.name
      include(":extensions:${extDir.name}")
    }

  val overlayExtensionsDir = privateOverlayDir?.resolve("android-compose/extensions")?.takeIf { it.isDirectory }
  val overlayExtDirs = overlayExtensionsDir
    ?.listFiles { dir ->
      dir.isDirectory &&
        dir.name.startsWith("ext-") &&
        dir.resolve("build.gradle.kts").isFile
    }
    ?.sortedBy { it.name }
    .orEmpty()
  if (overlayExtDirs.isNotEmpty()) {
    overlayExtDirs.forEach { extDir ->
      if (includedExtensions.add(extDir.name)) {
        include(":extensions:${extDir.name}")
        project(":extensions:${extDir.name}").projectDir = extDir
      }
    }
    if (!rootDir.resolve("extensions").isDirectory && overlayExtensionsDir != null) {
      project(":extensions").projectDir = overlayExtensionsDir
    }
  }
}
