// :probe — on-device acceptance harness for the :core vault engine.
//
// This module exists so the security core can be exercised on a real Android
// device without the AndroidX/Compose artifact graph.  It uses only framework
// APIs (android.app / android.widget) and is the module built by
// scripts/build-probe-apk.sh inside restricted CI sandboxes where Google Maven
// is unreachable.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "in.evorez.vault.probe"
    compileSdk = 34

    defaultConfig {
        applicationId = "in.evorez.vault.agent2.probe"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0-probe"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

dependencies {
    implementation(project(":core"))
}
