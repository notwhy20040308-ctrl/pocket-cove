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
include(":skins:skin-glass", ":skins:skin-paper")
