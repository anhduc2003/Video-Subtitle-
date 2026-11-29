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
// the classpath; the Android module packages the same directory as assets. models-extra holds the
// weights that are benchmark-only and must never reach an APK.
sourceSets["main"].resources.srcDir("../models")
sourceSets["main"].resources.srcDir("../models-extra")

application {
    mainClass = "dev.videosub.ocr.bench.BenchCliKt"
}

// The detector bisect tool: dumps one crop's detector input, output and boxes, for comparing this
// port against tools/det_probe.py on identical pixels.
tasks.register<JavaExec>("detDebug") {
    group = "verification"
    description = "Run the detector stage-by-stage on one crop"
    mainClass.set("dev.videosub.ocr.bench.DetDebugKt")
    classpath = sourceSets["main"].runtimeClasspath
}

// Measures what the text-mask gate saves on a real video: one run over frames from
// `ffmpeg -vf fps=4`, plus an optional per-cue pass using libs/detect's CSV.
tasks.register<JavaExec>("frameGate") {
    group = "verification"
    description = "Measure the fingerprint gate's savings on a frames directory"
    mainClass.set("dev.videosub.ocr.bench.FrameGateCliKt")
    classpath = sourceSets["main"].runtimeClasspath
    args = (project.findProperty("gateArgs") as String? ?: "").split(' ').filter { it.isNotBlank() }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}
