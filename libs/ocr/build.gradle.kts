plugins {
    kotlin("jvm")
    // Declared here, applied in :android. Without both markers on the root build script the Kotlin
    // Android plugin loads before AGP and fails with NoClassDefFoundError BaseVariant.
    id("com.android.library") apply false
    kotlin("android") apply false
}

group = "dev.videosub"
version = "0.1.0"

dependencies {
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
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
    }
}
