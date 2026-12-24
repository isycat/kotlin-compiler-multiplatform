import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

plugins {
    kotlin("jvm") version "2.5.0"
    application
    // The one line that adds `nativeImage` and `webImage`. Without it, this is an ordinary program for Java.
    id("com.isycat.kotlin-compiler-multiplatform")
}

kotlin { jvmToolchain(21) }

application { mainClass = "example.MainKt" }

/** What the project that the program compiles is given: the standard library, for Java and for WebAssembly. */
val libraries = configurations.create("libraries") { isTransitive = false }
/** The compiler plugins that it is compiled with: `-Xplugin` names their jars. */
val compilerPlugins = configurations.create("compilerPlugins") { isTransitive = false }

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.5.0")
    // On the program's own class path too: an image has no other classes.
    for (plugin in listOf("compose", "serialization")) {
        implementation("org.jetbrains.kotlin:kotlin-$plugin-compiler-plugin-embeddable:2.5.0")
        compilerPlugins("org.jetbrains.kotlin:kotlin-$plugin-compiler-plugin-embeddable:2.5.0")
    }
    libraries("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
    libraries("org.jetbrains.kotlin:kotlin-stdlib-wasm-js:2.5.0@klib")
    libraries("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.9.0")
    libraries("org.jetbrains.kotlinx:kotlinx-serialization-core-wasm-js:1.9.0@klib")
    libraries("org.jetbrains.compose.runtime:runtime-desktop:1.8.2")
    libraries("org.jetbrains.compose.runtime:runtime-wasm-js:1.8.2@klib")
}

/** The JDK's own classes as a jar, as a web page has no JDK: those of the one that runs the build. */
abstract class JdkClasses : DefaultTask() {
    @get:Input val version: String = System.getProperty("java.version")
    @get:OutputDirectory abstract val directory: DirectoryProperty

    @TaskAction fun copy() {
        val base = Path.of(URI("jrt:/java.base"))
        for (name in listOf("java/lang", "java/util", "java/io")) Files.walk(base.resolve(name)).use { files ->
            for (file in files.filter { it.toString().endsWith(".class") }) {
                val to = directory.get().asFile.resolve(base.relativize(file).toString())
                to.parentFile.mkdirs()
                to.writeBytes(Files.readAllBytes(file))
            }
        }
    }
}
val jdkClasses = tasks.register<JdkClasses>("jdkClasses") { directory = layout.buildDirectory.dir("jdkClasses") }
val jdk = tasks.register<Zip>("jdk") {
    from(jdkClasses)
    archiveFileName = "jdk.jar"
    destinationDirectory = layout.buildDirectory.dir("jdk")
}

tasks.processResources {
    into("libraries") {
        from(jdk)
        // By what they are, not their versions: "kotlin-stdlib-wasm-js-2.5.0.klib" is "stdlib.klib".
        from(files(libraries, compilerPlugins)) {
            rename { file ->
                val name = listOf("stdlib", "serialization-core", "runtime", "serialization-compiler", "compose-compiler").single { "-$it" in "-$file" }
                name + "." + file.substringAfterLast('.')
            }
        }
    }
}
