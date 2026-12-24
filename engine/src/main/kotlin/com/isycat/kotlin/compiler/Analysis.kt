@file:OptIn(org.jetbrains.kotlin.fir.symbols.SymbolInternals::class)

package com.isycat.kotlin.compiler

import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import org.jetbrains.kotlin.CoreEnvironmentDeprecation
import org.jetbrains.kotlin.K1Deprecation
import org.jetbrains.kotlin.KtFakeSourceElementKind
import org.jetbrains.kotlin.KtPsiSourceElement
import org.jetbrains.kotlin.KtRealSourceElementKind
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.compiler.plugin.getCompilerExtensions
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.JVMConfigurationKeys
import org.jetbrains.kotlin.diagnostics.KtDiagnosticWithSource
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.impl.DiagnosticsCollectorImpl
import org.jetbrains.kotlin.fir.DependencyListForCliModule
import org.jetbrains.kotlin.fir.FirElement
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.FirSourceModuleData
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.builder.PsiRawFirBuilder
import org.jetbrains.kotlin.fir.declarations.FirAnonymousFunction
import org.jetbrains.kotlin.fir.declarations.FirDeclaration
import org.jetbrains.kotlin.fir.declarations.FirFile
import org.jetbrains.kotlin.fir.declarations.FirResolvePhase
import org.jetbrains.kotlin.fir.expressions.FirBlock
import org.jetbrains.kotlin.fir.expressions.FirExpression
import org.jetbrains.kotlin.fir.expressions.FirFunctionCall
import org.jetbrains.kotlin.fir.expressions.FirImplicitInvokeCall
import org.jetbrains.kotlin.fir.expressions.FirResolvedQualifier
import org.jetbrains.kotlin.fir.expressions.UnresolvedExpressionTypeAccess
import org.jetbrains.kotlin.fir.extensions.FirExtensionRegistrar
import org.jetbrains.kotlin.fir.pipeline.SingleModuleFrontendOutput
import org.jetbrains.kotlin.fir.pipeline.runCheckers
import org.jetbrains.kotlin.fir.pipeline.runPlatformCheckers
import org.jetbrains.kotlin.fir.references.FirResolvedNamedReference
import org.jetbrains.kotlin.fir.resolve.ScopeSession
import org.jetbrains.kotlin.fir.resolve.providers.firProvider
import org.jetbrains.kotlin.fir.resolve.providers.impl.FirBuiltinSyntheticFunctionInterfaceProvider
import org.jetbrains.kotlin.fir.resolve.providers.impl.FirProviderImpl
import org.jetbrains.kotlin.fir.resolve.providers.impl.syntheticFunctionInterfacesSymbolProvider
import org.jetbrains.kotlin.fir.resolve.transformers.FirGlobalResolveProcessor
import org.jetbrains.kotlin.fir.resolve.transformers.FirTransformerBasedResolveProcessor
import org.jetbrains.kotlin.fir.resolve.transformers.createAllCompilerResolveProcessors
import org.jetbrains.kotlin.fir.session.FirWasmSessionFactory
import org.jetbrains.kotlin.fir.session.KmpModuleKind
import org.jetbrains.kotlin.fir.symbols.FirBasedSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirVariableSymbol
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.fir.visitors.FirVisitorVoid
import org.jetbrains.kotlin.io.ZipFileSystemCacheableAccessor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.library.KotlinAbiVersion
import org.jetbrains.kotlin.library.loader.KlibLoader
import org.jetbrains.kotlin.library.loader.KlibPlatformChecker
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.platform.wasm.WasmPlatforms
import org.jetbrains.kotlin.platform.wasm.WasmTarget
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassLikeDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.wasm.config.WasmConfigurationKeys

/** A source: its file's name and text. */
internal data class Source(val name: String, val text: String)

/** What the compiler finds in a source: the kind of problem (`UNRESOLVED_REFERENCE`), and where, from [start] to just before [end]. */
internal class Problem(val name: String, val error: Boolean, val start: Int, val end: Int, val message: String)

/** One file resolved: its tree, and what each name, call, expression and type in it is, by its place in the tree. */
internal class Resolved(val file: KtFile, val session: FirSession, val scopeSession: ScopeSession) {
    /** Each declaration's symbol (a constructor's `val` parameter has two: the parameter and the property). */
    val declarations = HashMap<PsiElement, MutableList<FirBasedSymbol<*>>>()
    val expressionTypes = HashMap<PsiElement, ConeKotlinType>()
    val references = HashMap<PsiElement, FirBasedSymbol<*>>()
    val calls = HashMap<PsiElement, FirBasedSymbol<*>>()
    val implicitInvokes = HashSet<PsiElement>()
    val types = HashMap<KtTypeReference, ConeKotlinType>()
}

/**
 * Kotlin sources resolved together as one module by the compiler's K2 frontend, over [libraries] (Kotlin/Wasm's klibs for
 * JavaScript, each a file or a directory). What it reads of the libraries is read once. The module is kept as resolved
 * until a text changes, whichever of its files is asked about. One request at a time.
 */
internal class Analysis(libraries: List<File>) : AutoCloseable {
    private val disposable = Disposer.newDisposable("Kotlin analysis")
    private val configuration = CompilerConfiguration.create(messageCollector = MessageCollector.NONE).apply {
        put(CommonConfigurationKeys.MODULE_NAME, MODULE)
        put(JVMConfigurationKeys.NO_JDK, true)
        put(WasmConfigurationKeys.WASM_TARGET, WasmTarget.JS)
    }
    // The compiler's own environment, which its K2 pipeline makes too, though the class is named part of K1's API.
    @OptIn(K1Deprecation::class, CoreEnvironmentDeprecation::class)
    private val environment = KotlinCoreEnvironment.createForProduction(disposable, configuration, EnvironmentConfigFiles.JVM_CONFIG_FILES)
    private val trees = KtPsiFactory(environment.project, markGenerated = false)

    private val factory = FirWasmSessionFactory.of(WasmTarget.JS)
    private val rootName = Name.special("<$MODULE>")
    private val extensions = configuration.getCompilerExtensions(FirExtensionRegistrar)
    private val sharedSession = factory.createSharedLibrarySession(rootName, configuration, extensions)
    private val dependencies: DependencyListForCliModule

    init {
        val klibs = KlibLoader {
            libraryPaths(libraries.map { it.absolutePath })
            platformChecker(KlibPlatformChecker.Wasm(WasmTarget.JS.alias))
            maxPermittedAbiVersion(KotlinAbiVersion.CURRENT)
            // Opening a klib reads its whole index: each stays open until the environment is freed.
            zipFileSystemAccessor(ZipFileSystemCacheableAccessor(KLIBS_OPEN).also { Disposer.register(disposable, it::reset) })
        }.load().librariesStdlibFirst
        dependencies = DependencyListForCliModule.build(Name.identifier(MODULE)) { dependencies(klibs.map { it.path.toString() }) }
        factory.createLibrarySession(klibs, sharedSession, dependencies.moduleDataProvider, extensions, configuration)
    }

    /** A module: its trees [files], built as [fir], its declarations resolved, its bodies as they are asked for. */
    private class Module(val files: List<KtFile>, val fir: List<FirFile>, val session: FirSession, val scopes: ScopeSession, val resolution: LazyResolution) {
        fun firOf(file: KtFile) = fir[files.indexOfFirst { it === file }]
    }

    private var parsed = emptyMap<Source, KtFile>()
    private var last: Module? = null

    /** Forgets the module: what a failure left half resolved is not to be used again. */
    fun release() {
        last = null
        parsed = emptyMap()
    }

    /** Every one of [sources] checked as the compiler checks a module: each one's problems. */
    fun check(sources: List<Source>): List<List<Problem>> {
        val files = parse(sources)
        val module = module(files)
        files.forEach { module.resolution.resolveBodies(module.firOf(it)) }
        return files.map { problems(module, it) }
    }

    /** [target] alone checked, beside [others]: its problems. */
    fun check(target: Source, others: List<Source>): List<Problem> {
        val files = parse(listOf(target) + others)
        val module = module(files)
        module.resolution.resolveBodies(module.firOf(files[0]))
        return problems(module, files[0])
    }

    /** The one of [sources] at [index] resolved, among them all. */
    fun resolve(sources: List<Source>, index: Int): Resolved {
        val files = parse(sources)
        val module = module(files)
        module.resolution.resolveBodies(module.firOf(files[index]))
        return resolved(module, files[index])
    }

    /**
     * [target] resolved beside [others], of its bodies only the one [offset] is in (all where it is in none). It is a text
     * in passing, with completion's placeholder in it: the module kept stays the last one's.
     */
    fun resolvePassing(target: Source, others: List<Source>, offset: Int): Resolved {
        val file = trees.createFile(target.name, target.text)
        val module = make(listOf(file) + others.map { parsed[it] ?: trees.createFile(it.name, it.text) })
        val there = module.resolution.resolveBodiesOf(module.fir[0]) { member -> member.source?.let { offset in it.startOffset..it.endOffset } == true }
        if (!there) module.resolution.resolveBodies(module.fir[0])
        return resolved(module, file)
    }

    override fun close() = Disposer.dispose(disposable)

    /** The trees of [sources], those the last request had given again. */
    private fun parse(sources: List<Source>): List<KtFile> {
        val now = HashMap<Source, KtFile>()
        // Two sources of one name and text are two files, each its own tree.
        val files = sources.map { source ->
            if (source in now) trees.createFile(source.name, source.text)
            else (parsed[source] ?: trees.createFile(source.name, source.text)).also { now[source] = it }
        }
        parsed = now
        return files
    }

    /**
     * The module of [files]: the last one where it is of the same trees, whichever of them is first; else made. The first
     * file's declarations stand before others' of the same name and kind, as in loose files that belong to no one program:
     * where it has such, a module made for another file is not its.
     */
    private fun module(files: List<KtFile>): Module {
        last?.let { kept ->
            val same = Collections.newSetFromMap(IdentityHashMap<KtFile, Boolean>()).apply { addAll(kept.files) }
            if (files.size == kept.files.size && files.all(same::contains) && (files.isEmpty() || kept.files[0] === files[0] || !declaredTwice(files[0], files))) return kept
        }
        // Freed before another is made in its place.
        last = null
        return make(files).also { last = it }
    }

    /** Whether another of [files] declares what [file] does at its top level. */
    private fun declaredTwice(file: KtFile, files: List<KtFile>): Boolean {
        fun declared(of: KtFile): List<String> = of.declarations.mapNotNull { declaration ->
            when (declaration) {
                is KtClassLikeDeclaration -> declaration.name
                is KtCallableDeclaration -> if (declaration.hasModifier(KtTokens.PRIVATE_KEYWORD)) null else {
                    val parameters = if (declaration is KtNamedFunction) declaration.valueParameters.joinToString(prefix = "(") { it.typeReference?.text.orEmpty() } else ""
                    "${declaration.receiverTypeReference?.text.orEmpty()}.${declaration.name}$parameters"
                }
                else -> null
            }
        }
        val own = declared(file).toSet()
        return own.isNotEmpty() && files.any { it !== file && it.packageFqName == file.packageFqName && declared(it).any(own::contains) }
    }

    /** The module of [files], in a session of its own over the libraries': its declarations resolved as the compiler's phases before the bodies' do. */
    private fun make(files: List<KtFile>): Module {
        val data = FirSourceModuleData(rootName, dependencies.regularDependencies, dependencies.dependsOnDependencies, dependencies.friendDependencies, WasmPlatforms.wasmJs)
        val session = factory.createSourceSession(data, extensions, configuration, KmpModuleKind.SingleModule, null) {
            registerComponent(FirBuiltinSyntheticFunctionInterfaceProvider::class, sharedSession.syntheticFunctionInterfacesSymbolProvider)
        }
        val provider = session.firProvider as FirProviderImpl
        val fir = files.map { PsiRawFirBuilder(session, provider.kotlinScopeProvider).buildFirFile(it).also(provider::recordFile) }
        val scopes = ScopeSession()
        val phases = FirResolvePhase.entries.filter { !it.noProcessor }
        val processors = createAllCompilerResolveProcessors(session, scopes)
        check(phases.size == processors.size) { "${processors.size} resolve processors for ${phases.size} phases" }
        for ((phase, processor) in phases.zip(processors)) {
            if (phase == FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE) break
            processor.beforePhase()
            when (processor) {
                is FirTransformerBasedResolveProcessor -> fir.forEach(processor::processFile)
                is FirGlobalResolveProcessor -> processor.process(fir)
            }
            processor.afterPhase()
        }
        // The types the code leaves out, and the bodies, are resolved as they are asked for.
        val resolution = LazyResolution.of(session, scopes)
        fir.forEach(resolution::constants)
        return Module(files, fir, session, scopes, resolution)
    }

    /** What the parser and the compiler's checks find in [file], whose bodies are resolved. */
    private fun problems(module: Module, file: KtFile): List<Problem> {
        val fir = module.firOf(file)
        val reporter = DiagnosticsCollectorImpl()
        module.resolution.inherited(fir)
        module.session.runCheckers(module.scopes, listOf(fir), reporter, MppCheckerKind.Common)
        listOf(SingleModuleFrontendOutput(module.session, module.scopes, listOf(fir))).runPlatformCheckers(reporter)
        val syntax = PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java)
            .map { Problem("SYNTAX", true, it.textRange.startOffset, it.textRange.endOffset, it.errorDescription) }
        return syntax + reporter.diagnostics.mapNotNull { found ->
            val at = found as? KtDiagnosticWithSource ?: return@mapNotNull null
            if ((at.element as? KtPsiSourceElement)?.psi?.containingFile !== file) return@mapNotNull null
            val message = runCatching { found.renderMessage() }.getOrDefault(found.factoryName)
            Problem(found.factoryName, found.severity == Severity.ERROR, at.textRanges.firstOrNull()?.startOffset ?: 0, at.textRanges.lastOrNull()?.endOffset ?: 0, message)
        }
    }

    // Bodies left unresolved have no types: reading them as such is the case being handled, not hidden.
    @OptIn(UnresolvedExpressionTypeAccess::class)
    private fun resolved(module: Module, file: KtFile): Resolved {
        val resolved = Resolved(file, module.session, module.scopes)
        val fir = module.firOf(file)
        // Of a member whose body is not resolved, only what is declared outside it: a class in it has no supertypes yet.
        val unresolved = module.resolution.unresolved(fir)
        var within = false
        // An implicit `invoke`'s reference has the callee's name as its source: the name refers to the variable.
        val invokes = Collections.newSetFromMap(IdentityHashMap<FirElement, Boolean>())
        fir.accept(object : FirVisitorVoid() {
            override fun visitElement(element: FirElement) {
                if (within && element is FirExpression) return
                (element.source as? KtPsiSourceElement)?.let { note(element, it) }
                val left = !within && element in unresolved
                if (left) within = true
                element.acceptChildren(this)
                if (left) within = false
            }

            private fun note(element: FirElement, source: KtPsiSourceElement) {
                val psi = source.psi
                val real = source.kind == KtRealSourceElementKind
                if (element is FirImplicitInvokeCall) invokes += element.calleeReference
                if (element is FirDeclaration && (real || source.kind == KtFakeSourceElementKind.PropertyFromParameter || element is FirAnonymousFunction)) {
                    resolved.declarations.getOrPut(psi) { ArrayList(2) } += element.symbol
                }
                if (element is FirExpression && real && element !is FirBlock) element.coneTypeOrNull?.let { resolved.expressionTypes.putIfAbsent(psi, it) }
                when (element) {
                    // A name's reference may come from code the compiler writes around it (a name read alone, the receiver
                    // of an implicit `invoke`): the name's own, real one wins where there are both. Nor is it the variable
                    // the compiler makes of what a name read stands for (`<receiver>`, for `a.b += 1`).
                    is FirResolvedNamedReference -> if (element !in invokes && (element.resolvedSymbol as? FirVariableSymbol<*>)?.name?.isSpecial != true) {
                        if (real) resolved.references[psi] = element.resolvedSymbol else resolved.references.putIfAbsent(psi, element.resolvedSymbol)
                    }
                    is FirResolvedTypeRef -> if (real && psi is KtTypeReference) resolved.types.putIfAbsent(psi, element.coneType)
                    // A qualifier's source is its whole expression (`a.b.C`); its name is the selector's.
                    is FirResolvedQualifier -> if (real) element.qualifierSymbol?.let {
                        resolved.references.putIfAbsent((psi as? KtQualifiedExpression)?.selectorExpression ?: psi, it)
                    }
                    // Only calls written in the source: a `for` loop's `iterator()` or a comparison's `compareTo` share
                    // their expression's.
                    is FirFunctionCall -> if (real || source.kind == KtFakeSourceElementKind.DesugaredSafeCallExpression) {
                        val call = (psi as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression ?: psi
                        (element.calleeReference as? FirResolvedNamedReference)?.let { resolved.calls.putIfAbsent(call, it.resolvedSymbol) }
                        if (element is FirImplicitInvokeCall) resolved.implicitInvokes += call
                    }
                    else -> {}
                }
            }
        })
        return resolved
    }

    private companion object {
        const val MODULE = "sources"

        /** How many klibs are kept open at most, those last read. */
        const val KLIBS_OPEN = 64
    }
}
