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
// The tasks that do it.
include(":gradle-plugin")
// The compiler as a session that answers requests, on a JVM; every other package is made from it.
include(":engine")
// It as WebAssembly, for a web page.
include(":browser")
// It as a native library, for a program on each system.
include(":native")
