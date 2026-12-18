plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    alias(libs.plugins.composeCompiler)
}

android {
    namespace = "org.trnx.music.spotify"
    compileSdk = 35
    testOptions.targetSdk = 35
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures {
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    implementation(project(":handheld"))
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
}
