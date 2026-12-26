import java.io.File
import java.io.IOException
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release builds are signed with a key that is not in this repository. The signing passwords and
// keystore path live outside the repository, in ~/.config/nod-android/signing.properties.
val releaseSigningFile = File(
    System.getProperty("user.home"),
    ".config/nod-android/signing.properties",
)
val releaseSigning = Properties()
var releaseSigningProblem: String? = null
if (!releaseSigningFile.isFile) {
    releaseSigningProblem = "missing ${releaseSigningFile.path}"
} else {
    try {
        releaseSigningFile.inputStream().use { input -> releaseSigning.load(input) }
    } catch (e: IOException) {
        releaseSigningProblem = "cannot read ${releaseSigningFile.path}: ${e.message}"
    }
}
fun releaseSigningValue(name: String): String? =
    releaseSigning.getProperty(name)?.takeIf { it.isNotBlank() }
val releaseStoreFile = releaseSigningValue("storeFile")
val releaseStorePassword = releaseSigningValue("storePassword")
val releaseKeyAlias = releaseSigningValue("keyAlias")
val releaseKeyPassword = releaseSigningValue("keyPassword")
if (releaseSigningProblem == null) {
    val missing = listOf(
        "storeFile" to releaseStoreFile,
        "storePassword" to releaseStorePassword,
        "keyAlias" to releaseKeyAlias,
        "keyPassword" to releaseKeyPassword,
    ).filter { it.second == null }.map { it.first }
    releaseSigningProblem = when {
        missing.isNotEmpty() -> "incomplete ${releaseSigningFile.path}: missing ${missing.joinToString()}"
        !File(releaseStoreFile!!).isFile -> "missing keystore ${releaseStoreFile}"
        else -> null
    }
}

android {
    namespace = "nod.client"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0" // as in release/toolchain.lock
    defaultConfig {
        applicationId = providers.gradleProperty("nod.applicationId").get()
        minSdk = 35
        targetSdk = 36
        versionCode = 21
        versionName = "0.20.0"
        // The ABIs that libgojni.so is built for. On any other the app could not start.
        ndk.abiFilters += listOf("arm64-v8a", "x86_64")
    }
    androidResources {
        localeFilters += listOf("en", "de")
    }
    signingConfigs {
        if (releaseSigningProblem == null) {
            create("release") {
                storeFile = File(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            vcsInfo.include = false
        }
    }
    // A block that only Google Play can read.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    // Nothing in the APK depends on whether AGP finds an NDK.
    packaging.jniLibs.keepDebugSymbols += "**/*.so"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxHeapSize = "1g"
            // C2 of OpenJDK 21 crashed test JVMs, and they end before it pays off.
            // It also leaves only 48 MB for compiled code, which the screen tests fill.
            it.jvmArgs("-XX:TieredStopAtLevel=1", "-XX:ReservedCodeCacheSize=240m")
        }
    }
    lint {
        warningsAsErrors = true
        // New versions come through a pull request of their own, not through a red build.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

// Robolectric downloads its Android runtimes itself, unchecked, while the tests run. Here
// Gradle fetches and verifies them like any other dependency.
val robolectricRuntime = configurations.create("robolectricRuntime") {
    isCanBeConsumed = false
    isTransitive = false
}
val robolectricJars = tasks.register<Sync>("robolectricJars") {
    from(robolectricRuntime)
    into(layout.buildDirectory.dir("robolectric"))
}
tasks.withType<Test>().configureEach {
    dependsOn(robolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricJars.get().destinationDir.path)
}

// A release APK or bundle must never be built unsigned or with the debug key.
gradle.taskGraph.whenReady {
    val buildsRelease = allTasks.any { task ->
        task.name == "assembleRelease" ||
            task.name == "bundleRelease" ||
            (task.name.startsWith("packageRelease") && !task.name.endsWith("Resources")) ||
            task.name.startsWith("signRelease")
    }
    if (buildsRelease && releaseSigningProblem != null) {
        throw GradleException(
            "Release signing is not configured: ${releaseSigningProblem!!}. " +
                "Create ${releaseSigningFile.path} (mode 600) with storeFile, storePassword, " +
                "keyAlias and keyPassword. Release builds never fall back to the debug key.",
        )
    }
}

dependencies {
    implementation(project(":bridge"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    robolectricRuntime(libs.robolectric.runtime)
}
