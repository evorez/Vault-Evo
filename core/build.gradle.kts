// :core is a pure Kotlin/JVM module.  It must never depend on Android.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

sourceSets {
    main {
        // src/kdbx is the Kotpass-backed KDBX engine, compiled only here where
        // app.keemobile:kotpass resolves from Maven Central. The sandbox build
        // compiles src/builtin instead (the no-library stub).
        kotlin.srcDirs("src/main/kotlin", "src/kdbx/kotlin")
    }
    test {
        kotlin.srcDirs("src/test/kotlin")
    }
}

dependencies {
    implementation(kotlin("stdlib"))
    // Maintained KDBX (KeePass 2.x) implementation, Maven Central (MIT).
    // Resolved only in the Gradle/CI build; the sandbox compiles src/builtin.
    implementation(libs.kotpass)
    // Kotpass exposes okio.ByteString in its public API.
    implementation(libs.okio)
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
