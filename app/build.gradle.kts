import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// One source of truth for the version: version.properties in the app root.
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

android {
    namespace = "com.spywell.photohider"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.spywell.photohider"
        minSdk = 29
        targetSdk = 36
        versionCode = versionProps.getProperty("VERSION_CODE").trim().toInt()
        versionName = versionProps.getProperty("VERSION_NAME").trim()
    }

    // Fixed sideload key, so every APK installs over the previous one.
    signingConfigs {
        create("photohider") {
            storeFile = file("../signing/photo-hider.jks")
            storePassword = "photohider-sideload"
            keyAlias = "photohider"
            keyPassword = "photohider-sideload"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("photohider")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("photohider")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
