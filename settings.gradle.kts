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

// An included build is a separate build and never reads the root local.properties, so libs/ocr's
// Android module needs its own sdk.dir. Rather than commit or hand-copy a gitignored file, derive it
// here from the same three places AGP itself looks (root local.properties, ANDROID_HOME,
// ANDROID_SDK_ROOT) and write it only when it is missing: a fresh clone then builds with no setup
// step, and a machine that already exports the SDK never sees a file appear.
fun ensureIncludedBuildSdk(buildDir: File, modules: List<String>) {
    if (modules.none { File(buildDir, "$it/build.gradle.kts").isFile }) return
    val props = File(buildDir, "local.properties")
    val existing = props.takeIf { it.isFile }?.let { file ->
        java.util.Properties().apply { file.inputStream().use { load(it) } }.getProperty("sdk.dir")
    }
    if (!existing.isNullOrBlank()) return
    val rootProps = file("local.properties").takeIf { it.isFile }?.let { file ->
        java.util.Properties().apply { file.inputStream().use { load(it) } }.getProperty("sdk.dir")
    }
    val sdk = rootProps?.takeIf { it.isNotBlank() }
        ?: System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }
        ?: System.getenv("ANDROID_SDK_ROOT")?.takeIf { it.isNotBlank() }
        ?: return
    props.parentFile.mkdirs()
    props.writeText("sdk.dir=" + sdk.replace("\\", "\\\\") + "\n")
}

// libs/ocr is a three-project build: the pure core, a desktop JVM module and the Android module the
// app consumes. Only the Android module is substituted in; it carries the core and the runtime.
if (file("libs/ocr/build.gradle.kts").isFile) {
    ensureIncludedBuildSdk(file("libs/ocr"), listOf("android"))
    includeBuild("libs/ocr") {
        dependencySubstitution {
            substitute(module("dev.videosub:ocr-android")).using(project(":android"))
        }
    }
}
