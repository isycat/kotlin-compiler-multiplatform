plugins { base }

/** The page's files, made by image.py where they are (Linux), or where `page` says they are, as CI's publish job does. */
val page = providers.gradleProperty("page").orElse("browser/build/page").map { rootDir.resolve(it) }

val archive = tasks.register<Zip>("archive") {
    description = "Packs what a page needs of the compiler."
    from(page)
    archiveBaseName = "kotlin-compiler-multiplatform-browser"
    destinationDirectory = layout.buildDirectory.dir("package")
    val module = page.map { it.resolve("k2.wasm") }
    doFirst { check(module.get().isFile) { "${module.get()} is not there: run browser/image.py first" } }
}

val files = configurations.consumable("browserFiles") {
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("browser-files")) }
    outgoing.artifact(archive)
}

/** The component made of a configuration that no plugin has one for. */
abstract class Components @Inject constructor(val factory: SoftwareComponentFactory)

val browser = objects.newInstance<Components>().factory.adhoc("browser")
browser.addVariantsFromConfiguration(files.get()) {}

publishing {
    publications.create<MavenPublication>("maven") {
        artifactId = "kotlin-compiler-multiplatform-browser"
        from(browser)
        pom { packaging = "zip" }
    }
}
