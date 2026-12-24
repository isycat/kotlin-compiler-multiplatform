plugins {
    kotlin("jvm") version "2.5.0"
    application
    `maven-publish`
    id("com.isycat.kotlin-compiler-multiplatform")
}

group = "com.isycat"
version = providers.gradleProperty("compiler").get()

kotlin { jvmToolchain(21) }

application { mainClass = "answers.KotlinSession" }

/** Kotlin/Wasm's standard library for JavaScript, which a page's Kotlin is resolved over. */
val wasmStdlib = configurations.create("wasmStdlib") { isTransitive = false }

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    compileOnly("org.graalvm.sdk:nativeimage:25.0.4")
    compileOnly("org.graalvm.sdk:webimage-preview:25.0.4")
    testImplementation(kotlin("test"))
    wasmStdlib("org.jetbrains.kotlin:kotlin-stdlib-wasm-js:2.5.0@klib")
}

/** Tells a program of the build where the standard library is. */
class Stdlib(@get:InputFiles @get:PathSensitive(PathSensitivity.NONE) val klib: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dstdlib=${klib.singleFile}")
}

tasks.test {
    useJUnitPlatform()
    jvmArgumentProviders += Stdlib(wasmStdlib)
}

/** For native-test.py. */
val stdlib = tasks.register<Sync>("stdlib") {
    from(wasmStdlib) { rename { "stdlib.klib" } }
    into(layout.buildDirectory.dir("stdlib"))
}
tasks.installDist { dependsOn(stdlib) }

// A native library with the functions of Library.java.
tasks.nativeImage {
    sharedLibrary = true
    imageName = "answers"
}

// A page's worker: Page.java is given requests by it, and holds the standard library, read as the image is built.
tasks.webImage {
    mainClass = "answers.Page"
    imageName = "k2"
    inputs.files(wasmStdlib).withPathSensitivity(PathSensitivity.NONE)
    val klib: FileCollection = wasmStdlib
    arguments.addAll(provider { listOf("-Dstdlib=${klib.singleFile}", "--initialize-at-build-time=answers.Page") })
}

/** What a page needs, in build/page: index.html is one that uses it. */
val page = tasks.register<Sync>("page") {
    from("page")
    from(tasks.webImage) { rename { it.replace(".js.wasm", ".wasm") } }
    from("licences") { into("licences") }
    from("../../LICENSE") { into("licences") }
    into(layout.buildDirectory.dir("page"))
    doLast {
        // A page is told how much of the compiler has come; served compressed, its answer doesn't say.
        val worker = destinationDir.resolve("worker.js")
        worker.writeText(worker.readText().replace("K2_SIZE", destinationDir.resolve("k2.wasm").length().toString()))
    }
}

val archive = tasks.register<Zip>("archive") {
    description = "Packs what a page needs of the compiler: `-Ppage=<directory>` is a `page` made before."
    from(providers.gradleProperty("page").map<Any> { rootDir.resolve(it) }.orElse(page)) { exclude("index.html") }
    archiveBaseName = "kotlin-compiler-multiplatform-browser"
    destinationDirectory = layout.buildDirectory.dir("package")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

/** The component made of a configuration that no plugin has one for. */
abstract class Components @Inject constructor(val factory: SoftwareComponentFactory)

val files = configurations.consumable("browserFiles") {
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("browser-files")) }
    outgoing.artifact(archive)
}
val browser = objects.newInstance<Components>().factory.adhoc("browser")
browser.addVariantsFromConfiguration(files.get()) {}

publishing {
    repositories.maven("../../build/stage") { name = "stage" }
    publications.create<MavenPublication>("maven") {
        artifactId = "kotlin-compiler-multiplatform-browser"
        from(browser)
        pom {
            packaging = "zip"
            url = "https://github.com/isycat/kotlin-compiler-multiplatform"
        }
    }
}
