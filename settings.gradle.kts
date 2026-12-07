pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "crossdeck-android"
include(":crossdeck")
// Optional Jetpack Compose helpers, published as their own artifact
// (com.cross-deck:crossdeck-compose) so the core SDK never carries
// Compose classes, Compose-compiler metadata, or Compose keep-rule
// hazards into non-Compose apps.
include(":crossdeck-compose")
