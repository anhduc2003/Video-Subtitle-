pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("jvm") version "2.0.21"
    }
}

// Only used when this module builds on its own; inside the app build the root settings decides.
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "video-subtitle-detect"
