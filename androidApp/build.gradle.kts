import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    alias(libs.plugins.composeCompiler)
}

// Версия приложения: тег релиза из CI (APP_VERSION, вида v1.2.3 или v1.2.3-beta) либо appVersion из gradle.properties
val appVersion: String = providers.environmentVariable("APP_VERSION").orNull
    ?.removePrefix("v")?.substringBefore("-")?.takeIf { Regex("""\d+(\.\d+){1,2}""").matches(it) }
    ?: providers.gradleProperty("appVersion").get()

val appVersionCode: Int = appVersion.split(".")
    .mapNotNull { it.toIntOrNull() }
    .let { parts ->
        val major = parts.getOrElse(0) { 1 }
        val minor = parts.getOrElse(1) { 0 }
        val patch = parts.getOrElse(2) { 0 }
        (major * 10000 + minor * 100 + patch).coerceAtLeast(1)
    }

// -ParmApks=true produces both ARM variants and a combined APK in a single build.
val armApks = providers.gradleProperty("armApks").orNull == "true"
// Include the web player in standard APKs. Enabling it in the app is a separate, local choice.
val spotifyFree = providers.gradleProperty("spotifyFree").orNull != "false"

val releaseKeystoreFile = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
    ?.takeIf { it.isNotBlank() }
    ?.let { file(it) }
    ?.takeIf { it.exists() }
    ?: file("release.jks").takeIf { it.exists() }
val releaseStorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
val hasReleaseSigning = releaseKeystoreFile != null &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    sourceSets["main"].java.srcDir(if (spotifyFree) "src/withSpotify" else "src/noSpotify")
    namespace = "io.github.audiz.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.trnx.music"
        minSdk = 26
        if (!armApks && providers.gradleProperty("hammerArm64").orNull == "true") {
            ndk.abiFilters += "arm64-v8a"
        }
        targetSdk = 34
        versionCode = appVersionCode
        versionName = "$appVersion-handheld"
    }

    splits {
        abi {
            isEnable = armApks
            if (armApks) {
                reset()
                include("arm64-v8a", "armeabi-v7a")
                isUniversalApk = true
            }
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            // Keep the existing signing identity for in-place updates. Authenticated
            // WebViews should not expose DevTools by default on a personal handheld.
            if (spotifyFree) isDebuggable = providers.gradleProperty("spotifyDebuggable").orNull == "true"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (!armApks) ndk.abiFilters += "arm64-v8a"
            // Leave unsigned builds for local signing with apksigner.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    applicationVariants.all {
        val variant = this
        outputs.all {
            val output = this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val abi = output?.getFilter(com.android.build.OutputFile.ABI) ?: "universal"
            val suffix = if (armApks) "-$abi" else ""
            val kind = when {
                variant.buildType.name != "release" -> "-debug"
                !hasReleaseSigning -> "-unsigned"
                else -> ""
            }
            output?.outputFileName = "TRNX-Music-$appVersion$suffix$kind.apk"
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        jniLibs {
            // yt-dlp launches the bundled Python executable from nativeLibraryDir.
            useLegacyPackaging = true
            if (armApks) {
                // A universal APK would otherwise include other ABIs from transitive AARs.
                excludes += listOf("**/x86/**", "**/x86_64/**", "**/armeabi/**", "**/mips/**", "**/mips64/**")
            }
        }
        resources {
            excludes += "META-INF/AL2.0"
            excludes += "META-INF/LGPL2.1"
        }
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    if (spotifyFree) {
        implementation(project(":spotify"))
        implementation(libs.compose.runtime)
    }
    implementation(project(":shared")) {
        exclude(group = "net.java.dev.jna", module = "jna")
    }
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("net.java.dev.jna:jna:5.16.0@aar")
}
