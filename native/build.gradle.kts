plugins { base }

/**
 * Each system's library, as image.py makes it on that system: in the directory `natives` names, by its target's name, as
 * CI's package job has them. A build without them has no publication of them.
 */
val natives = providers.gradleProperty("natives").map { rootDir.resolve(it) }

/** The component made of a configuration that no plugin has one for. */
abstract class Components @Inject constructor(val factory: SoftwareComponentFactory)

/**
 * Packs a system's library with 7-Zip: repo.isycat.com takes at most 32 MiB in a file, and the zip that Gradle makes of
 * the same files is 3 % larger, which is just over it.
 */
abstract class Archive @Inject constructor(private val processes: ExecOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val library: DirectoryProperty
    @get:OutputFile abstract val archive: RegularFileProperty

    @TaskAction fun pack() {
        val files = library.get().asFile
        check(files.resolve("kotlin-compiler.h").isFile) { "$files has no library: see native/image.py" }
        val packed = archive.get().asFile
        packed.delete()
        processes.exec {
            workingDir = files
            commandLine("7z", "a", "-tzip", "-mx=9", "-bso0", "-bsp0", packed.path, ".")
        }
    }
}

if (natives.isPresent) for (target in listOf("linux-x64", "windows-x64", "macos-arm64")) {
    val directory = natives.get().resolve(target)
    val name = target.split("-").joinToString("") { it.replaceFirstChar(Char::uppercase) }
    val archive = tasks.register<Archive>("archive$name") {
        description = "Packs the compiler's library for $target."
        library = directory
        archive = layout.buildDirectory.file("package/kotlin-compiler-multiplatform-$target-$version.zip")
    }
    val files = configurations.consumable("files$name") {
        attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("native-library")) }
        outgoing.artifact(archive.flatMap { it.archive })
    }
    val component = objects.newInstance<Components>().factory.adhoc(target)
    component.addVariantsFromConfiguration(files.get()) {}
    publishing.publications.create<MavenPublication>(name) {
        artifactId = "kotlin-compiler-multiplatform-$target"
        from(component)
        pom { packaging = "zip" }
    }
}
