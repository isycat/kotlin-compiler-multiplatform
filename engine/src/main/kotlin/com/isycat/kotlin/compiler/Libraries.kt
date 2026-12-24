package com.isycat.kotlin.compiler

import java.io.File
import org.jetbrains.kotlin.CoreEnvironmentDeprecation
import org.jetbrains.kotlin.K1Deprecation
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.arguments.CommonCompilerArgumentsConfigurator
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.parseCommandLineArguments
import org.jetbrains.kotlin.cli.common.arguments.toLanguageVersionSettings
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.psiJavaInterop
import org.jetbrains.kotlin.cli.jvm.compiler.toVfsBasedProjectEnvironment
import org.jetbrains.kotlin.cli.jvm.config.addJvmClasspathRoots
import org.jetbrains.kotlin.cli.jvm.plugins.PluginCliParser
import org.jetbrains.kotlin.cli.pipeline.jvm.JvmFrontendPipelinePhase
import org.jetbrains.kotlin.com.intellij.openapi.Disposable
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.compiler.plugin.getCompilerExtensions
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.JVMConfigurationKeys
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.languageVersionSettings
import org.jetbrains.kotlin.fir.DependencyListForCliModule
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.FirSourceModuleData
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.fir.resolve.providers.impl.FirBuiltinSyntheticFunctionInterfaceProvider
import org.jetbrains.kotlin.fir.resolve.providers.impl.syntheticFunctionInterfacesSymbolProvider
import org.jetbrains.kotlin.fir.session.FirJavaInterop
import org.jetbrains.kotlin.fir.session.FirJvmSessionFactory
import org.jetbrains.kotlin.fir.session.FirWasmSessionFactory
import org.jetbrains.kotlin.fir.session.KmpModuleKind
import org.jetbrains.kotlin.io.ZipFileSystemCacheableAccessor
import org.jetbrains.kotlin.jvm.environment.JvmClasspath
import org.jetbrains.kotlin.jvm.environment.JvmCompilationEnvironment
import org.jetbrains.kotlin.library.KotlinAbiVersion
import org.jetbrains.kotlin.library.loader.KlibLoader
import org.jetbrains.kotlin.library.loader.KlibPlatformChecker
import org.jetbrains.kotlin.load.kotlin.PackagePartProvider
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.wasm.WasmPlatforms
import org.jetbrains.kotlin.platform.wasm.WasmTarget
import org.jetbrains.kotlin.wasm.config.WasmConfigurationKeys

/** What code is compiled for, and the libraries it is compiled against. */
sealed class Target {
    /** Tells the compiler's configuration of the target, before its environment is made. What it opens is closed with [disposable]. */
    internal abstract fun configure(configuration: CompilerConfiguration, disposable: Disposable)

    /** The libraries, read in [environment], until [disposable] is disposed of. */
    internal abstract fun libraries(configuration: CompilerConfiguration, environment: KotlinCoreEnvironment, disposable: Disposable): Libraries

    /** A web page, as Kotlin/Wasm for JavaScript: [klibs], each a file or a directory. */
    class Web(private val klibs: List<File>) : Target() {
        override fun configure(configuration: CompilerConfiguration, disposable: Disposable) {
            configuration.put(JVMConfigurationKeys.NO_JDK, true)
            configuration.put(WasmConfigurationKeys.WASM_TARGET, WasmTarget.JS)
        }

        override fun libraries(configuration: CompilerConfiguration, environment: KotlinCoreEnvironment, disposable: Disposable): Libraries =
            WebLibraries(klibs, configuration, disposable)
    }

    /**
     * A JVM: the JDK in the directory [jdk], and [classpath]'s jars and directories of classes. [arguments] are `kotlinc`'s,
     * such as `-jvm-target 21` or `-Xcontext-parameters`, and `-Xplugin=<jar>` and `-P` for its plugins. One that the engine
     * has on its own class path (gradle/libs.versions.toml) is taken from there, at the compiler's version, whichever the jar's.
     */
    class Jvm(private val jdk: File, private val classpath: List<File>, private val arguments: List<String> = emptyList()) : Target() {
        override fun configure(configuration: CompilerConfiguration, disposable: Disposable) {
            // Read by the compiler's own reader of its arguments, so each means what it means to a build.
            val given = parseCommandLineArguments<K2JVMCompilerArguments>(arguments)
            configuration.languageVersionSettings = given.toLanguageVersionSettings(CommonCompilerArgumentsConfigurator.Reporter.DoNothing)
            configuration.put(JVMConfigurationKeys.JVM_TARGET, given.jvmTarget?.let(JvmTarget::fromString) ?: JvmTarget.DEFAULT)
            configuration.put(JVMConfigurationKeys.JDK_HOME, jdk)
            configuration.addJvmClasspathRoots(classpath)
            val loaded = PluginCliParser.loadPluginsSafe(given.pluginClasspaths, given.pluginOptions, given.pluginConfigurations, given.pluginOrderConstraints, configuration, disposable, null)
            require(loaded == ExitCode.OK) { "The compiler's plugins can't be loaded: ${given.pluginClasspaths.orEmpty().asList()}" }
        }

        override fun libraries(configuration: CompilerConfiguration, environment: KotlinCoreEnvironment, disposable: Disposable): Libraries =
            JvmLibraries(configuration, environment)
    }
}

/** The target's libraries, read once and kept, over which a session is made for each module of sources. */
internal abstract class Libraries(protected val configuration: CompilerConfiguration, private val platform: TargetPlatform) {
    protected val rootName: Name = Name.special("<$MODULE>")
    protected val extensions: List<FirExtensionRegistrar> = configuration.getCompilerExtensions(FirExtensionRegistrar)

    protected abstract val dependencies: DependencyListForCliModule

    protected fun moduleData() =
        FirSourceModuleData(rootName, dependencies.regularDependencies, dependencies.dependsOnDependencies, dependencies.friendDependencies, platform)

    /** A new session for a module's sources. */
    abstract fun sourceSession(): FirSession

    companion object {
        const val MODULE = "sources"
    }
}

private class WebLibraries(files: List<File>, configuration: CompilerConfiguration, disposable: Disposable) : Libraries(configuration, WasmPlatforms.wasmJs) {
    private val factory = FirWasmSessionFactory.of(WasmTarget.JS)
    private val shared = factory.createSharedLibrarySession(rootName, configuration, extensions)
    override val dependencies: DependencyListForCliModule

    init {
        val klibs = KlibLoader {
            libraryPaths(files.map { it.absolutePath })
            platformChecker(KlibPlatformChecker.Wasm(WasmTarget.JS.alias))
            maxPermittedAbiVersion(KotlinAbiVersion.CURRENT)
            // Opening a klib reads its whole index: each stays open until the environment is freed.
            zipFileSystemAccessor(ZipFileSystemCacheableAccessor(KLIBS_OPEN).also { Disposer.register(disposable, it::reset) })
        }.load().librariesStdlibFirst
        dependencies = DependencyListForCliModule.build(Name.identifier(MODULE)) { dependencies(klibs.map { it.path.toString() }) }
        factory.createLibrarySession(klibs, shared, dependencies.moduleDataProvider, extensions, configuration)
    }

    override fun sourceSession() = factory.createSourceSession(moduleData(), extensions, configuration, KmpModuleKind.SingleModule, null) {
        registerComponent(FirBuiltinSyntheticFunctionInterfaceProvider::class, shared.syntheticFunctionInterfacesSymbolProvider)
    }

    private companion object {
        /** How many klibs are kept open at most, those last read. */
        const val KLIBS_OPEN = 64
    }
}

private class JvmLibraries(configuration: CompilerConfiguration, environment: KotlinCoreEnvironment) : Libraries(configuration, JvmPlatforms.unspecifiedJvmPlatform) {
    @OptIn(K1Deprecation::class, CoreEnvironmentDeprecation::class)
    private val project = environment.toVfsBasedProjectEnvironment()

    /** The compiler's, but for its finder of a session's Kotlin declarations as Java: each session's would stay for as long as the environment does. */
    private val java: FirJavaInterop = object : FirJavaInterop by project.psiJavaInterop() {
        override fun registerKotlinDeclarationsForJava(session: FirSession) {}
    }

    /** The compiler's, which reads every library's index of packages again for each session: here once. */
    private val compilation: JvmCompilationEnvironment = object : JvmCompilationEnvironment by project {
        private val packages = HashMap<JvmClasspath, PackagePartProvider>()
        override fun getPackagePartProvider(classpath: JvmClasspath) = packages.getOrPut(classpath) { project.getPackagePartProvider(classpath) }
    }

    // Each session has a context of its own, and so its own Java components.
    private fun context() = FirJvmSessionFactory.Context(configuration, compilation, JvmClasspath.ProjectLibraries(), java)

    override val dependencies: DependencyListForCliModule = JvmFrontendPipelinePhase.createLibraryListForJvm(MODULE, configuration, emptyList())
    private val library = FirJvmSessionFactory.createLibrarySession(
        FirJvmSessionFactory.createSharedLibrarySession(rootName, extensions, configuration.languageVersionSettings, context()),
        dependencies.moduleDataProvider, extensions, configuration.languageVersionSettings, context(),
    )

    override fun sourceSession() = FirJvmSessionFactory.createSourceSession(moduleData(), { null }, extensions, configuration, context(), KmpModuleKind.SingleModule) {
        registerComponent(FirBuiltinSyntheticFunctionInterfaceProvider::class, library.syntheticFunctionInterfacesSymbolProvider)
    }
}
