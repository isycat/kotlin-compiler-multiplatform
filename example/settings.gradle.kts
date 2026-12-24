rootProject.name = "example"

dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            // `-Prepository=<address>` takes the package from elsewhere, as CI does before it is published.
            forRepository { maven(providers.gradleProperty("repository").getOrElse("https://repo.isycat.com")) }
            filter { includeGroup("com.isycat") }
        }
    }
}
