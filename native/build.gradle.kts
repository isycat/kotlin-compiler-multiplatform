plugins { base }

/**
 * Each system's library, as image.py makes it on that system: in the directory `natives` names, by its target's name, as
 * CI's package job has them. A build without them has no publication of them.
 */
val natives = providers.gradleProperty("natives").map { rootDir.resolve(it) }

/** The component made of a configuration that no plugin has one for. */
abstract class Components @Inject constructor(val factory: SoftwareComponentFactory)

if (natives.isPresent) for (target in listOf("linux-x64", "windows-x64", "macos-arm64")) {
    val directory = natives.get().resolve(target)
    val name = target.split("-").joinToString("") { it.replaceFirstChar(Char::uppercase) }
    val archive = tasks.register<Zip>("archive$name") {
        description = "Packs the compiler's library for $target."
        from(directory)
        archiveBaseName = "kotlin-compiler-multiplatform-$target"
        destinationDirectory = layout.buildDirectory.dir("package")
        doFirst { check(directory.resolve("kotlin-compiler.h").isFile) { "$directory has no library: see native/image.py" } }
    }
    val files = configurations.consumable("files$name") {
        attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("native-library")) }
        outgoing.artifact(archive)
    }
    val component = objects.newInstance<Components>().factory.adhoc(target)
    component.addVariantsFromConfiguration(files.get()) {}
    publishing.publications.create<MavenPublication>(name) {
        artifactId = "kotlin-compiler-multiplatform-$target"
        from(component)
        pom { packaging = "zip" }
    }
}
