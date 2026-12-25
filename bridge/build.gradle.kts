plugins {
    alias(libs.plugins.android.library)
}

// What release/build-tsbridge.sh writes. A library with the test switches never
// goes here.
val tsbridge = layout.buildDirectory.dir("tsbridge")

android {
    namespace = "nod.client.bridge"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0" // as in release/toolchain.lock
    defaultConfig {
        minSdk = 35
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        warningsAsErrors = true
        // As in :app.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
    // release/build-tsbridge.sh strips the library. AGP would do it again if it found an NDK.
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
    sourceSets.named("main") {
        java.directories.add(tsbridge.get().dir("java").asFile.path)
        jniLibs.directories.add(tsbridge.get().dir("jni").asFile.path)
    }
}

val checkTsbridge = tasks.register("checkTsbridge") {
    val library = tsbridge.map { it.asFile.resolve("jni/arm64-v8a/libgojni.so") }
    doLast {
        check(library.get().exists()) { "First run: release/build-tsbridge.sh bridge/build/tsbridge" }
    }
}
tasks.named("preBuild") { dependsOn(checkTsbridge) }
