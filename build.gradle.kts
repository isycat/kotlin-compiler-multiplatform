plugins {
    base
    alias(libs.plugins.kotlin.jvm) apply false
}

/** Every publication, as group:artifact:version: what a publish promises to upload, each or none. */
val coordinates: ListProperty<String> = objects.listProperty<String>()

allprojects {
    group = "com.isycat"
    version = providers.gradleProperty("version").get()
}

subprojects {
    apply(plugin = "maven-publish")
    extensions.configure<PublishingExtension> {
        // A build publishes only to the stage, which scripts/publication-check.py checks whole and uploads.
        repositories.maven(rootProject.layout.buildDirectory.dir("stage")) { name = "stage" }
        publications.withType<MavenPublication>().configureEach {
            coordinates.add(provider { "$groupId:$artifactId:$version" })
            pom {
                url = "https://github.com/isycat/kotlin-compiler-multiplatform"
                scm {
                    url = "https://github.com/isycat/kotlin-compiler-multiplatform"
                    connection = "scm:git:https://github.com/isycat/kotlin-compiler-multiplatform.git"
                }
            }
        }
    }
    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

tasks.register("publicationManifest") {
    description = "Writes build/publication-manifest.txt: the publications a publish uploads."
    val listed = coordinates
    val manifest = layout.buildDirectory.file("publication-manifest.txt")
    inputs.property("coordinates", listed)
    outputs.file(manifest)
    doLast { manifest.get().asFile.writeText(listed.get().sorted().joinToString("\n", postfix = "\n")) }
}
