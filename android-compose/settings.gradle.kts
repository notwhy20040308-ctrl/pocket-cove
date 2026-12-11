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

rootDir.resolve("skins")
  .listFiles { dir ->
    dir.isDirectory &&
      dir.name.startsWith("skin-") &&
      dir.resolve("build.gradle.kts").isFile
  }
  ?.sortedBy { it.name }
  ?.forEach { skinDir ->
    include(":skins:${skinDir.name}")
  }

val excludePrivateExtensions = providers.gradleProperty("excludePrivateExtensions")
  .orNull
  ?.trim()
  .equals("true", ignoreCase = true)

if (!excludePrivateExtensions) {
  rootDir.resolve("extensions")
    .listFiles { dir ->
      dir.isDirectory &&
        dir.name.startsWith("ext-") &&
        dir.resolve("build.gradle.kts").isFile
    }
    ?.sortedBy { it.name }
    ?.forEach { extDir ->
      include(":extensions:${extDir.name}")
    }
}
