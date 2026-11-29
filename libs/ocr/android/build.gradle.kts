plugins {
    id("com.android.library")
    kotlin("android")
}

android {
    namespace = "dev.videosub.ocr.android"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].assets.srcDir("../models")
    sourceSets["main"].java.srcDirs("../ort")
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

/**
 * Which ONNX Runtime to link against, because the two differ by 66 MB of APK:
 *
 *  - `mobile` (default) onnxruntime-mobile 1.18.0, 3.6 MB per ABI. Measured: the whole library adds
 *            20.5 MB to a two-ABI APK. Every one of the 28 operators the PP-OCRv6 models use is named
 *            in its binary, but that is evidence, not proof: it still has to be smoke-tested on a
 *            device, which is why the engine must fall back to ML Kit rather than crash.
 *  - `full`   onnxruntime-android 1.32.0, libonnxruntime.so 34.6 MB arm64 + 24.6 MB arm32. Measured:
 *            +71.6 MB, three times the budget. Opt in only for a size-is-no-object build or to
 *            compare kernels.
 *
 * `mobile` is the default because the alternative is an app that quietly gains 66 MB when nobody
 * remembers a `-P` flag.
 */
val ocrRuntime: String = (findProperty("ocrRuntime") as String?) ?: "mobile"

dependencies {
    api(project(":"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
    when (ocrRuntime) {
        "mobile" -> implementation("com.microsoft.onnxruntime:onnxruntime-mobile:1.18.0")
        "full" -> implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
        else -> error("unknown -PocrRuntime=$ocrRuntime, expected full or mobile")
    }
}
