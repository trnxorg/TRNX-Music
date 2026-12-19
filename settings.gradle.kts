rootProject.name = "YandexMusicDownloader"

pluginManagement {
    // The R8 bundled with AGP 8.6 cannot read Kotlin 2.4 metadata.
    buildscript {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            classpath("com.android.tools:r8:9.1.57")
        }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        maven("https://dl.frostwire.com/maven") {
            content { includeGroup("com.frostwire") }
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(":audio")
include(":wave")
include(":wave-ai")
include(":catalog")
include(":soundcloud")
include(":desktopApp")
include(":handheld")
include(":shared")
include(":core")
include(":androidApp")
include(":spotify")
