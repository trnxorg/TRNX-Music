plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    kotlin("plugin.serialization") version "2.1.0"
    id("com.android.library")
}

kotlin {
    applyDefaultHierarchyTemplate()
    jvm()
    androidTarget {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }

    listOf(
        iosArm64(),
        iosSimulatorArm64()
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
            binaryOption("bundleId", "io.github.audiz.ComposeApp")
            if (optimized) {
                // Межпроцедурный анализ статических инициализаторов в K/N LTO строит гигантские BitSet
                // для Compose Multiplatform и падает с Java heap OOM на 7 ГБ CI-раннерах.
                linkTaskProvider.configure {
                    toolOptions.freeCompilerArgs.add(
                        "-Xdisable-phases=RemoveRedundantCallsToStaticInitializersPhase"
                    )
                }
            }
        }
    }

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":core"))
                implementation(project(":catalog"))
                implementation(project(":audio"))
                implementation(project(":wave"))
                implementation(project(":wave-ai"))
                implementation(project(":soundcloud"))
                implementation(project(":handheld"))
                implementation(libs.compose.runtime)
                implementation(libs.compose.foundation)
                implementation(libs.compose.material3)
                implementation(libs.compose.ui)
                implementation(libs.compose.components.resources)
                implementation(libs.compose.uiToolingPreview)
                implementation(libs.androidx.lifecycle.viewmodelCompose)
                implementation(libs.androidx.lifecycle.runtimeCompose)
                implementation(compose.materialIconsExtended)
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
                implementation("io.ktor:ktor-client-core:3.0.0")
                implementation("io.ktor:ktor-client-content-negotiation:3.0.0")
                implementation("io.ktor:ktor-serialization-kotlinx-json:3.0.0")
            }
        }

        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
            }
        }

        val jvmTest by getting {
            dependencies {
                implementation("io.ktor:ktor-client-mock:3.0.0")
                implementation("com.google.zxing:core:3.5.3")
                implementation("com.google.zxing:javase:3.5.3")
            }
        }

        val jvmAndAndroidMain by creating {
            dependsOn(commonMain.get())
        }
        jvmMain.get().dependsOn(jvmAndAndroidMain)
        androidMain.get().dependsOn(jvmAndAndroidMain)

        jvmMain {
            dependencies {
                implementation(libs.kotlinx.coroutinesSwing)
                // Вызовы Objective-C (MediaPlayer.framework) для медиаклавиш macOS
                implementation("net.java.dev.jna:jna:5.16.0")
                // MP3 playback fallback
                implementation("javazoom:jlayer:1.0.1")
                // FLAC playback fallback
                implementation("org.jflac:jflac-codec:1.5.2")

                // JavaFX Media (AAC, M4A, MP3, WAV) — подключаем нативные артефакты только текущей ОС сборки
                val javafxVersion = "21.0.6"
                val osName = System.getProperty("os.name").lowercase()
                val osArch = System.getProperty("os.arch").lowercase()
                val isArm64 = osArch.contains("aarch64") || osArch.contains("arm64")
                val javafxPlatform = when {
                    osName.contains("win") -> "win"
                    osName.contains("mac") || osName.contains("darwin") -> if (isArm64) "mac-aarch64" else "mac"
                    else -> if (isArm64) "linux-aarch64" else "linux"
                }
                implementation("org.openjfx:javafx-base:$javafxVersion:$javafxPlatform")
                implementation("org.openjfx:javafx-graphics:$javafxVersion:$javafxPlatform")
                implementation("org.openjfx:javafx-media:$javafxVersion:$javafxPlatform")
            }
        }

        val androidUnitTest by getting {
            dependencies {
                implementation("org.json:json:20240303")
            }
        }

        androidMain {
            dependencies {
                implementation("androidx.activity:activity-compose:1.9.0")
                implementation("androidx.media3:media3-exoplayer:1.5.1")
                implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
                implementation("com.squareup.okhttp3:okhttp:4.12.0")
                implementation("com.frostwire:jlibtorrent-android:2.1.3.1")
                implementation("org.jsoup:jsoup:1.24.1")
            }
        }
    }
}

android {
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    namespace = "io.github.audiz.shared"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/androidMain/jniLibs")
        }
    }
}

tasks.withType<Test> {
    systemProperty("user.home", "${layout.buildDirectory.get().asFile.absolutePath}/test-home")
    systemProperty("java.util.prefs.userRoot", "${layout.buildDirectory.get().asFile.absolutePath}/test-prefs")
    // Тесты не должны регистрировать MPRIS / SMTC в пользовательской сессии: каждая регистрация
    // оставляет «плеер» в звуковом апплете рабочего стола
    systemProperty("yamsync.systemMediaControls.disabled", "true")
}

