pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "VideoSubVi"
include(":app")

// The stage libraries land on their own branches as standalone Gradle projects (`libs/detect`,
// `libs/translate`). Each is included as a separate build when its directory is present: the app
// build never depends on them, and neither can change the app's toolchain or repositories. Their
// adapter sources activate on the same condition (see `app/build.gradle.kts`).
listOf("detect", "translate").forEach { name ->
    if (file("libs/$name/build.gradle.kts").isFile) {
        includeBuild("libs/$name") {
            dependencySubstitution {
                substitute(module("dev.videosub:$name")).using(project(":"))
            }
        }
    }
}
