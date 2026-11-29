pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
    }
    plugins {
        kotlin("jvm") version "2.2.21"
        kotlin("android") version "2.2.21"
        id("com.android.library") version "8.13.2"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "video-subtitle-ocr"

// The root project is the pure-Kotlin core: no Android classes, no ONNX Runtime, so every piece of
// image maths and model post-processing is unit-testable on a plain JVM.
//
// :jvm      adds ONNX Runtime for the desktop (the benchmark and the integration tests)
// :android  adds onnxruntime-android and the Bitmap adapter the app consumes
include(":jvm")
include(":android")
