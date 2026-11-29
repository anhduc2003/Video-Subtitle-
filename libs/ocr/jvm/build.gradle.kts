plugins {
    kotlin("jvm")
    application
}

group = "dev.videosub"
version = "0.1.0"

dependencies {
    implementation(project(":"))
    implementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
    // OrtInference.kt is shared verbatim with the Android module: same ONNX Runtime Java API.
    sourceSets["main"].kotlin.srcDir("../ort")
}

// The bundled model set travels with this module's resources so the benchmark runs straight from
// the classpath; the Android module packages the same directory as assets.
sourceSets["main"].resources.srcDir("../models")

application {
    mainClass = "dev.videosub.ocr.bench.BenchCliKt"
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}
