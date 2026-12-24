pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        // Google's copy of Maven Central first, which doesn't turn away busy builds.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "kotlin-compiler-multiplatform"

// Kotlin's compiler, and what GraalVM needs to compile it with a program.
include(":compiler")
// The tasks that compile it, as a Gradle plugin.
include(":gradle-plugin")
