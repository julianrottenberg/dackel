// Versions are in gradle/libs.versions.toml. AGP 9 compiles Kotlin itself.
import org.gradle.api.artifacts.component.ModuleComponentIdentifier

buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
        rootDir.resolve("gradle/patched-versions.txt").readLines().filter { ":" in it && !it.startsWith("#") }
            .forEach { resolutionStrategy.force(it) }
    }
    dependencyLocking { lockMode = LockMode.STRICT }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

val patched = rootDir.resolve("gradle/patched-versions.txt").readLines().filter { ":" in it && !it.startsWith("#") }

subprojects {
    configurations.configureEach { patched.forEach { resolutionStrategy.force(it) } }
    dependencyLocking {
        lockAllConfigurations()
        lockMode = LockMode.STRICT
    }
    // Downloads and verifies what a build needs, so that the build itself runs with --offline
    // and without network (SUP-1). With an empty cache it has to run twice: Gradle finds the
    // signatures of the first run offline only once another run has looked at them.
    tasks.register("fetch") {
        // AGP asks for this one in the middle of a task, outside of every configuration.
        val aapt2 = rootProject.buildscript.configurations["classpath"].incoming.resolutionResult.allComponents
            .mapNotNull { it.moduleVersion }.first { it.name == "aapt2-proto" }
            .let { configurations.detachedConfiguration(dependencies.create("${it.group}:aapt2:${it.version}:linux")) }
        val files = configurations.matching { it.isCanBeResolved && !it.name.endsWith("Metadata") }
            .map { it.incoming.artifactView { componentFilter { id -> id is ModuleComponentIdentifier } }.files }
        doLast {
            files.forEach { it.files }
            aapt2.files
        }
    }
}
