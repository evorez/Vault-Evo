// Root build file for Vault Evo.
//
// Vault Evo is a multi-module Android project:
//   :core  -> pure Kotlin/JVM security + vault logic (no Android dependencies)
//   :app   -> Android application module (Kotlin + Jetpack Compose)
//
// The :core module deliberately has zero Android dependencies so the entire
// cryptographic vault can be compiled and unit-tested on a plain JVM. This is
// what makes host-side verification of the security foundation possible.

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose.compiler) apply false
}

tasks.register("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}
