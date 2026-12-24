package example

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.security.MessageDigest
import org.jetbrains.kotlin.cli.common.CLICompiler
import org.jetbrains.kotlin.cli.js.KotlinWasmCompiler
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler

private val sources = listOf(
    "core/common/Common.kt", "core/jvm/Platform.kt", "core/jvm/Machine.java", "core/wasm/Platform.kt", "app/App.kt", "app/Mistakes.kt",
    "notes/Notes.kt", "notes/Mistakes.kt",
)

/**
 * Compiles a project of three modules, one of them with the compiler plugins of Compose and serialization, with Kotlin's own compiler, for Java and for WebAssembly, and tells what it said and made:
 * the same wherever this program runs. The project and the libraries are resources, unpacked into a directory first.
 */
fun main() {
    val work = Files.createTempDirectory("modules").toFile()
    fun unpacked(name: String) = File(work, name).also { file ->
        file.parentFile.mkdirs()
        val resource = checkNotNull(K2JVMCompiler::class.java.classLoader.getResourceAsStream(name)) { name }
        resource.use { from -> file.outputStream().use(from::copyTo) }
    }
    for (source in sources) unpacked("project/$source")
    val jdk = unpacked("libraries/jdk.jar")

    fun compile(title: String, compiler: CLICompiler<*>, vararg arguments: String) {
        val said = ByteArrayOutputStream()
        val code = compiler.exec(PrintStream(said, true), *arguments)
        println("$title: $code")
        print(said.toString().replace(work.path, "").replace('\\', '/').lines().filter(String::isNotBlank).joinToString("") { "  $it\n" })
    }

    /** One module's sources of two source sets, the second made for one platform. */
    fun fragments(platform: String): Array<String> {
        val of = mapOf("common" to listOf("Common.kt"), platform to listOf("Platform.kt"))
        val files = of.flatMap { (set, names) -> names.map { set to "$work/project/core/$set/$it" } }
        return arrayOf(
            "-Xmulti-platform", "-Xfragments=common,$platform", "-Xfragment-refines=$platform:common",
            "-Xfragment-sources=" + files.joinToString(",") { (set, file) -> "$set:$file" }, *files.map { it.second }.toTypedArray(),
        )
    }

    val stdlib = unpacked("libraries/stdlib.jar")
    val java = arrayOf("-no-jdk", "-no-stdlib", "-no-reflect", "-Xdisable-default-scripting-plugin")
    compile("core for Java", K2JVMCompiler(), *java, "-cp", listOf(jdk, stdlib).joinToString(File.pathSeparator),
        "-module-name", "core", "-d", "$work/java/core", *fragments("jvm"), "$work/project/core/jvm/Machine.java")
    val classes = listOf(jdk, stdlib, File("$work/java/core")).joinToString(File.pathSeparator)
    compile("app for Java", K2JVMCompiler(), *java, "-cp", classes, "-module-name", "app", "-d", "$work/java/app", "$work/project/app/App.kt")
    compile("mistakes for Java", K2JVMCompiler(), *java, "-cp", classes, "-module-name", "app", "-d", "$work/java/none", "$work/project/app")

    val plugins = arrayOf(
        "-Xplugin=" + listOf("compose-compiler", "serialization-compiler").joinToString(",") { unpacked("libraries/$it.jar").path },
        "-P", "plugin:androidx.compose.compiler.plugins.kotlin:sourceInformation=true",
    )
    val used = listOf(jdk, stdlib, unpacked("libraries/runtime.jar"), unpacked("libraries/serialization-core.jar")).joinToString(File.pathSeparator)
    compile("notes for Java", K2JVMCompiler(), *java, *plugins, "-jvm-target", "11", "-cp", used, "-module-name", "notes", "-d", "$work/java/notes", "$work/project/notes/Notes.kt")
    compile("mistakes in notes for Java", K2JVMCompiler(), *java, *plugins, "-jvm-target", "11", "-cp", used, "-module-name", "notes", "-d", "$work/java/none", "$work/project/notes")

    val klib = unpacked("libraries/stdlib.klib")
    fun web(module: String, libraries: List<String>, vararg files: String) = compile("$module for WebAssembly", KotlinWasmCompiler(),
        "-nopack", "-Xklib-relative-path-base=$work", "-Xdisable-default-scripting-plugin", "-libraries", libraries.joinToString(File.pathSeparator),
        "-Xir-module-name=$module", "-ir-output-name", module, "-ir-output-dir", "$work/web/$module", *files)
    web("core", listOf(klib.path), *fragments("wasm"))
    web("app", listOf(klib.path, "$work/web/core"), "$work/project/app/App.kt")
    web("mistakes", listOf(klib.path, "$work/web/core"), "$work/project/app")
    val usedOnWeb = listOf(klib.path, unpacked("libraries/runtime.klib").path, unpacked("libraries/serialization-core.klib").path)
    web("notes", usedOnWeb, *plugins, "$work/project/notes/Notes.kt")
    web("mistakes in notes", usedOnWeb, *plugins, "$work/project/notes")

    for (made in listOf("java", "web")) for (file in File(work, made).walk().filter(File::isFile).sortedBy { it.invariantSeparatorsPath }) {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        println("${file.relativeTo(work).invariantSeparatorsPath} ${file.length()} ${digest.take(16)}")
    }
    work.deleteRecursively()
}
