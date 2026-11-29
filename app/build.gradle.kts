import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The stage libraries (`libs/detect`, `libs/translate`) arrive on their own branches. Their adapter
// sources are compiled only when the library is actually in the tree, so this branch builds, tests
// and ships with or without them — the app simply falls back to its built-in detector and provider.
val detectLibrary = rootProject.file("libs/detect/build.gradle.kts")
val translateLibrary = rootProject.file("libs/translate/build.gradle.kts")
val hasDetectLibrary = detectLibrary.isFile
val hasTranslateLibrary = translateLibrary.isFile
val ocrLibrary = rootProject.file("libs/ocr/build.gradle.kts")
val hasOcrLibrary = ocrLibrary.isFile

// Where the screenshot tests write: one PNG per screen state and theme.
val screenshotsDir = layout.buildDirectory.dir("renders/VIDE-6").get().asFile

android {
    namespace = "dev.videosub.vi"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.videosub.vi"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "1.0.0-beta.5"
    }

    // ML Kit ships native libraries per ABI; 64-bit phones are the target and 32-bit still matters
    // for older hardware, but the x86 emulator libraries only bloat the phase-1 APK.
    defaultConfig {
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        localeFilters += listOf("vi", "en")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    defaultConfig {
        // Which PP-OCR models are bundled. `tiered` (the default) ships the bundled recogniser and
        // reads with the downloaded accurate one once the installer has put it in place; `tiny` pins
        // the bundled tier, and `small` bundles the accurate 31 MB set for a build that must not
        // depend on a download at all.
        buildConfigField(
            "String",
            "OCR_MODEL_SET",
            "\"${providers.gradleProperty("ocrModelSet").orElse("tiered").get()}\"",
        )
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
    }

    testOptions {
        unitTests.all {
            it.maxHeapSize = "2g"
            it.systemProperty("renders.dir", screenshotsDir.absolutePath)
        }
        unitTests.isReturnDefaultValues = true
        // JVM screenshot tests (Robolectric + Roborazzi) need the merged manifest and resources.
        unitTests.isIncludeAndroidResources = true
    }

    // One adapter at a time: the library-backed file when its library is present, the null-returning
    // stub otherwise. Both declare the same object, so callers never see the difference.
    sourceSets {
        getByName("main") {
            java.srcDir(if (hasDetectLibrary) "src/library/detect" else "src/library/detect-stub")
            java.srcDir(if (hasTranslateLibrary) "src/library/translate" else "src/library/translate-stub")
            java.srcDir(if (hasOcrLibrary) "src/library/ocr" else "src/library/ocr-stub")
        }
    }
}

// The screenshot, layout-audit and dialog tests host a ComponentActivity from ui-test-manifest, which
// only exists in the debug variant. Running them twice buys nothing and would fail in release.
tasks.withType<Test>().configureEach {
    if (name.contains("Release")) {
        filter {
            excludeTestsMatching("dev.videosub.vi.ui.*")
            excludeTestsMatching("dev.videosub.vi.ocr.OcrModelPromptTest")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)

    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.text.recognition.chinese)
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.language.id)
    implementation(libs.okhttp)


    // Structural dependencies on the stage libraries; both are included builds, substituted to this
    // repository's `libs/<name>` when the directory exists.
    if (hasDetectLibrary) implementation("dev.videosub:detect:0.1.0")
    if (hasTranslateLibrary) implementation("dev.videosub:translate:0.1.0")
    // PP-OCR through ONNX Runtime: the default recogniser, with ML Kit as the automatic fallback.
    if (hasOcrLibrary) implementation("dev.videosub:ocr-android")

    // Screenshot tests: the real Compose tree rendered to PNG on the JVM by Robolectric's native
    // graphics, captured by Roborazzi. No device, no emulator, runs inside `./gradlew test`.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.serialization.json)
}
