// A project of its own, as anyone's would be. `-Prepository=<directory> -Pcompiler=<version>` takes a trial's packages.
pluginManagement {
    repositories {
        providers.gradleProperty("repository").orNull?.let { maven(uri(it)) }
        maven("https://repo.isycat.com")
        gradlePluginPortal()
        mavenCentral()
    }
    plugins { id("com.isycat.kotlin-compiler-multiplatform") version providers.gradleProperty("compiler").get() }
}
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        providers.gradleProperty("repository").orNull?.let { maven(uri(it)) }
        maven("https://repo.isycat.com")
        // Google's copy of Maven Central first, which doesn't turn away busy builds.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "answers"
