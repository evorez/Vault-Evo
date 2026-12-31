// Android application module — Kotlin, framework Views.
//
// The UI is deliberately built on the Android framework (Activity + framework
// widgets + GradientDrawable) rather than Jetpack Compose.  Rationale:
//   * the Agent 2 build environment cannot resolve Google Maven artifacts, so
//     a Compose build cannot be produced or verified here;
//   * the whole app is one Activity of framework views, which keeps the APK
//     small, dependency-free and trivially auditable.
// A Compose UI can be layered on later without touching :core.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "in.evorez.vault"
    compileSdk = 35

    // QR decode engine source set.
    //  * Gradle (CI, Maven reachable): the ZXing-backed engine in src/zxing,
    //    which calls the maintained com.google.zxing:core API directly (typed,
    //    no reflection).
    //  * Sandbox build (no Maven): src/builtin, delegating to the pure-Kotlin
    //    QrDecoder.  scripts/build-apk.sh compiles src/builtin instead.
    // Only one of the two declares `QrDecodeEngine`, so the two must not be
    // compiled together.
    sourceSets {
        getByName("main") {
            // src/credentials is the AndroidX Credential Manager provider,
            // compiled only here where androidx.credentials resolves from
            // Google Maven. The sandbox build compiles src/builtin instead and
            // strips the provider manifest blocks (scripts/build-apk.sh).
            kotlin.srcDirs("src/main/kotlin", "src/zxing/kotlin", "src/credentials/kotlin")
        }
        getByName("test") {
            kotlin.srcDirs("src/test/kotlin")
        }
        getByName("androidTest") {
            kotlin.srcDirs("src/androidTest/kotlin")
        }
    }

    defaultConfig {
        // Development application id for the independent Agent 2 build.
        // The shipped product uses in.evorez.vault; keeping a distinct id lets
        // both implementations coexist on one device during the friendly
        // competition without stepping on each other's data.
        applicationId = "in.evorez.vault.agent2"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        create("ci") {
            // A stable development signing identity supplied by CI secrets.
            // Nothing is hard-coded and no key material is ever committed.
            val storePath = System.getenv("EVOREZ_KEYSTORE_PATH")
            if (!storePath.isNullOrBlank() && file(storePath).exists()) {
                storeFile = file(storePath)
                storePassword = System.getenv("EVOREZ_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("EVOREZ_KEY_ALIAS")
                keyPassword = System.getenv("EVOREZ_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // No applicationIdSuffix: the CI-built APK and the sandbox-built
            // APK (scripts/build-apk.sh) must share one application id so they
            // upgrade each other on a device instead of installing twice.
            // The CI signing identity is applied when the secrets are present,
            // so successive CI APKs also upgrade in place.
            if (!System.getenv("EVOREZ_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("ci")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Signing config is intentionally empty: no signing material is
            // ever committed to this repository.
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
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = false
        warningsAsErrors = false
    }
}

dependencies {
    implementation(project(":core"))

    // Maintained QR decoder, resolved from Maven Central by Gradle in CI and
    // called directly through the typed API in src/zxing/kotlin (no
    // reflection). The sandbox build compiles src/builtin/kotlin instead,
    // which delegates to the project's pure-Kotlin QrDecoder.
    implementation(libs.zxing.core)

    // Official AndroidX Credential Manager provider API (Phase 3B).
    implementation(libs.androidx.credentials)

    // No third-party runtime dependencies are required by the framework UI.
    // The only optional additions for a future release are listed in
    // gradle/libs.versions.toml (biometric, security-crypto, datastore).

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
