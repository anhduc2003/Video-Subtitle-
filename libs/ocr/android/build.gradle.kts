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
 * Which ONNX Runtime to link against, because the two differ by 50 MB of APK:
 *
 *  - `full`   (default) onnxruntime-android 1.32.0, libonnxruntime.so 34.6 MB per arm64 ABI.
 *             Everything works; the library adds ~41 MB to a single-ABI APK and ~65 MB to the
 *             app's current arm64 + arm32 build.
 *  - `mobile` onnxruntime-mobile 1.18.0, 3.6 MB per ABI, a reduced-operator build whose last
 *             release was 1.18.0. Every one of the 28 operators the PP-OCRv6 models use is named
 *             in its binary, but that is evidence, not proof: it has to be smoke-tested on a
 *             device before it ships.
 *
 * Build with `-PocrRuntime=mobile` to measure it; the default stays on the build the benchmark in
 * the README was measured against.
 */
val ocrRuntime: String = (findProperty("ocrRuntime") as String?) ?: "full"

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
