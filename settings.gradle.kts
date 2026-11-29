pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // Repositories live here only; no module declares its own.
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JpegKit (CameraKit's JPEG helper) was only ever published to the now-defunct jcenter; JitPack builds it from source.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.CameraKit") }
        }
    }
}

rootProject.name = "nuadyr-camera"

include(":app")

// Vendored fork of https://github.com/CameraKit/camerakit-android
include(":camerakit")

// Material 3 theme: Android library (NuadyrTheme + Theme.Nuadyr) and the Gradle plugin that adds it to a project.
include(":nuadyr-theme")
include(":nuadyr-gradle-plugin")
