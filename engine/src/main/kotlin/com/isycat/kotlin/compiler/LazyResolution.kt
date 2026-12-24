@file:OptIn(org.jetbrains.kotlin.fir.symbols.SymbolInternals::class, org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess::class)

package com.isycat.kotlin.compiler

import org.jetbrains.kotlin.fir.FirElement
import org.jetbrains.kotlin.fir.FirElementWithResolveState
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.SessionConfiguration
import org.jetbrains.kotlin.fir.declarations.FirAnonymousInitializer
import org.jetbrains.kotlin.fir.declarations.FirCallableDeclaration
import org.jetbrains.kotlin.fir.declarations.FirClass
import org.jetbrains.kotlin.fir.declarations.FirConstructor
import org.jetbrains.kotlin.fir.declarations.FirDeclaration
import org.jetbrains.kotlin.fir.declarations.FirEnumEntry
import org.jetbrains.kotlin.fir.declarations.FirField
import org.jetbrains.kotlin.fir.declarations.FirFile
import org.jetbrains.kotlin.fir.declarations.FirNamedFunction
import org.jetbrains.kotlin.fir.declarations.FirProperty
import org.jetbrains.kotlin.fir.declarations.FirPropertyAccessor
import org.jetbrains.kotlin.fir.declarations.FirRegularClass
import org.jetbrains.kotlin.fir.declarations.FirResolvePhase
import org.jetbrains.kotlin.fir.declarations.FirTypeAlias
import org.jetbrains.kotlin.fir.declarations.FirTypeParameter
import org.jetbrains.kotlin.fir.declarations.utils.isConst
import org.jetbrains.kotlin.fir.resolve.ResolutionMode
import org.jetbrains.kotlin.fir.resolve.ScopeSession
import org.jetbrains.kotlin.fir.resolve.lookupSuperTypes
import org.jetbrains.kotlin.fir.resolve.toClassSymbol
import org.jetbrains.kotlin.fir.resolve.transformers.body.resolve.FirBodyResolveTransformer
import org.jetbrains.kotlin.fir.resolve.transformers.body.resolve.FirImplicitAwareBodyResolveTransformer
import org.jetbrains.kotlin.fir.resolve.transformers.body.resolve.ImplicitBodyResolveComputationSession
import org.jetbrains.kotlin.fir.resolve.transformers.body.resolve.ReturnTypeCalculatorWithJump
import org.jetbrains.kotlin.fir.symbols.FirLazyDeclarationResolver
import org.jetbrains.kotlin.fir.types.FirImplicitTypeRef
import org.jetbrains.kotlin.fir.types.coneType
import org.jetbrains.kotlin.fir.visitors.FirVisitorVoid
import org.jetbrains.kotlin.fir.withFileAnalysisExceptionWrapping

/**
 * The types a session's code leaves out (`val x = f()`, `fun g() = x`), each worked out as something asks for it, with
 * what it is made of: the compiler works out every one of the module's before it resolves
 * a body.
 *
 * It is the session's own [FirLazyDeclarationResolver], which the compiler's code asks before it reads what a phase
 * makes (nothing in the compiler itself, which runs each phase over every file). The other phases before the bodies' are
 * run over all files; bodies are resolved only where asked ([resolveBodies], [resolveBodiesOf]).
 */
internal class LazyResolution private constructor(private val session: FirSession, private val scopeSession: ScopeSession) : FirLazyDeclarationResolver() {
    private val computations = ImplicitBodyResolveComputationSession()
    private val calculator = Calculator()

    // The declarations being resolved, so one whose type leads back to it is not begun again: the compiler says so itself.
    private val resolving = identitySet<FirCallableDeclaration>()

    private inner class Calculator : ReturnTypeCalculatorWithJump(scopeSession, computations) {
        fun resolve(declaration: FirCallableDeclaration) {
            if (!resolving.add(declaration)) return
            try {
                if (declaration.returnTypeRef is FirImplicitTypeRef) tryCalculateReturnType(declaration) else super.resolveDeclaration(declaration)
            } finally {
                resolving.remove(declaration)
            }
        }
    }

    /** Works out [declaration]'s type where its code leaves it out, a constant's value too. */
    private fun type(declaration: FirCallableDeclaration) {
        if (declaration is FirPropertyAccessor) return type(declaration.propertySymbol.fir)
        val left = declaration.returnTypeRef is FirImplicitTypeRef || declaration is FirProperty && declaration.backingField?.returnTypeRef is FirImplicitTypeRef
        if (left) calculator.resolve(declaration)
    }

    /** Works out the constants of [file]: their values are read by the phases after, wherever they are used. */
    fun constants(file: FirFile) {
        fun of(declarations: List<FirDeclaration>) {
            for (declaration in declarations) when (declaration) {
                is FirProperty -> if (declaration.isConst) calculator.resolve(declaration)
                is FirRegularClass -> of(declaration.declarations)
                else -> {}
            }
        }
        of(file.declarations)
    }

    /** Works out every type [file]'s declarations leave out, as the compiler's own phase for them. */
    private fun types(file: FirFile) {
        val transformer = FirImplicitAwareBodyResolveTransformer(session, scopeSession, computations, FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE, implicitTypeOnly = true, calculator)
        withFileAnalysisExceptionWrapping(file) { file.transform<FirFile, ResolutionMode>(transformer, ResolutionMode.ContextIndependent) }
    }

    // The files whose own types are worked out, those whose every body is resolved, and of the others the members whose
    // bodies are: each is resolved once in a session, however often its analysis is asked for.
    private val typed = identitySet<FirFile>()
    private val resolved = identitySet<FirFile>()
    private val members = identitySet<FirDeclaration>()

    /** The members of [file] whose bodies are not resolved: the classes and types in those are as written. */
    fun unresolved(file: FirFile): Set<FirDeclaration> = membersOf(file).filterTo(identitySet()) { it !in members }

    /** Resolves every body of [file] not yet resolved, its own types first, as the compiler's body phase does. */
    fun resolveBodies(file: FirFile) {
        if (file in resolved) return
        resolveBodies(file, null)
    }

    /**
     * Works out the types left out by what [file]'s classes, local ones and objects too, take from theirs above: the
     * compiler's checks compare an override with what it overrides, whose type they take as it stands. [file]'s bodies
     * are resolved.
     */
    fun inherited(file: FirFile) = file.accept(object : FirVisitorVoid() {
        override fun visitElement(element: FirElement) {
            if (element is FirClass) lazyResolveToPhaseWithCallableMembersInSupertypes(element, session, FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE)
            element.acceptChildren(this)
        }
    })

    /**
     * Resolves the bodies of [file]'s members (functions, properties, constructors, initializers, of the file and its
     * classes) that [wanted] says, not yet resolved: enough to complete in those, never to check the file, whose control
     * flow is made of all its bodies in one pass. False where it says none of them.
     */
    fun resolveBodiesOf(file: FirFile, wanted: (FirDeclaration) -> Boolean): Boolean {
        val found = membersOf(file).filterTo(identitySet(), wanted)
        if (found.isNotEmpty() && file !in resolved) resolveBodies(file, found)
        return found.isNotEmpty()
    }

    /** The members of [file] and of its classes. */
    private fun membersOf(file: FirFile): List<FirDeclaration> {
        val out = ArrayList<FirDeclaration>()
        fun of(declarations: List<FirDeclaration>) {
            for (declaration in declarations) when (declaration) {
                is FirRegularClass -> of(declaration.declarations)
                is FirTypeAlias -> {}
                else -> out += declaration
            }
        }
        of(file.declarations)
        return out
    }

    /** Resolves the bodies of [file]'s members in [wanted] not yet resolved; where null, all. */
    private fun resolveBodies(file: FirFile, wanted: Set<FirDeclaration>?) {
        val (before, left) = membersOf(file).partition { it in members }
        val (resolving, others) = left.partition { wanted == null || it in wanted }
        if (wanted == null) {
            if (typed.add(file)) types(file)
        } else {
            if (resolving.isEmpty()) return
            for (member in resolving) if (member is FirCallableDeclaration) type(member)
        }
        val transformer = Bodies(identitySet<FirDeclaration>().apply { addAll(before); addAll(others) }, controlFlow = wanted == null)
        withFileAnalysisExceptionWrapping(file) { file.transform<FirFile, ResolutionMode>(transformer, ResolutionMode.ContextIndependent) }
        members += resolving
        if (wanted == null) resolved += file
    }

    /** Resolves a file's bodies but those of the members [skipped], as the compiler's body phase resolves a file. */
    private inner class Bodies(private val skipped: Set<FirDeclaration>, private val controlFlow: Boolean) :
        FirBodyResolveTransformer(session, FirResolvePhase.BODY_RESOLVE, implicitTypeOnly = false, scopeSession, calculator) {
        override val buildCfgForFiles: Boolean get() = controlFlow

        private inline fun <T : FirDeclaration> member(member: T, resolve: () -> T): T = if (member in skipped) member else resolve()

        override fun transformNamedFunction(namedFunction: FirNamedFunction, data: ResolutionMode) =
            member(namedFunction) { super.transformNamedFunction(namedFunction, data) }

        override fun transformProperty(property: FirProperty, data: ResolutionMode) =
            member(property) { super.transformProperty(property, data) }

        override fun transformField(field: FirField, data: ResolutionMode) =
            member(field) { super.transformField(field, data) }

        override fun transformConstructor(constructor: FirConstructor, data: ResolutionMode) =
            member(constructor) { super.transformConstructor(constructor, data) }

        override fun transformAnonymousInitializer(anonymousInitializer: FirAnonymousInitializer, data: ResolutionMode) =
            member(anonymousInitializer) { super.transformAnonymousInitializer(anonymousInitializer, data) }

        override fun transformEnumEntry(enumEntry: FirEnumEntry, data: ResolutionMode) =
            member(enumEntry) { super.transformEnumEntry(enumEntry, data) }
    }

    override fun startResolvingPhase(phase: FirResolvePhase) {}
    override fun finishResolvingPhase(phase: FirResolvePhase) {}

    override fun lazyResolveToPhase(element: FirElementWithResolveState, toPhase: FirResolvePhase) {
        if (toPhase >= FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE && element is FirCallableDeclaration) type(element)
    }

    override fun lazyResolveToPhaseWithCallableMembers(clazz: FirClass, toPhase: FirResolvePhase) {
        if (toPhase >= FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE) for (member in clazz.declarations) if (member is FirCallableDeclaration) type(member)
    }

    override fun lazyResolveToPhaseWithCallableMembersInSupertypes(clazz: FirClass, useSiteSession: FirSession, toPhase: FirResolvePhase) {
        if (toPhase < FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE) return
        lazyResolveToPhaseWithCallableMembers(clazz, toPhase)
        for (type in lookupSuperTypes(clazz.symbol, lookupInterfaces = true, deep = true, useSiteSession)) {
            type.toClassSymbol(useSiteSession)?.let { lazyResolveToPhaseWithCallableMembers(it.fir, toPhase) }
        }
    }

    override fun lazyResolveBoundsToPhaseWithCallableMembersInSupertypes(typeParameter: FirTypeParameter, useSiteSession: FirSession, toPhase: FirResolvePhase) {
        if (toPhase < FirResolvePhase.IMPLICIT_TYPES_BODY_RESOLVE) return
        for (bound in typeParameter.symbol.resolvedBounds) {
            bound.coneType.toClassSymbol(useSiteSession)?.let { lazyResolveToPhaseWithCallableMembersInSupertypes(it.fir, useSiteSession, toPhase) }
        }
    }

    override fun lazyResolveToPhaseRecursively(element: FirElementWithResolveState, toPhase: FirResolvePhase) {
        if (element is FirClass) lazyResolveToPhaseWithCallableMembers(element, toPhase) else lazyResolveToPhase(element, toPhase)
    }

    private fun <T : Any> identitySet(): MutableSet<T> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    companion object {
        /** Gives [session] its lazy resolution, over [scopeSession], once the phases before the implicit types' have run. */
        @OptIn(SessionConfiguration::class)
        fun of(session: FirSession, scopeSession: ScopeSession): LazyResolution =
            LazyResolution(session, scopeSession).also { session.register(FirLazyDeclarationResolver::class, it) }
    }
}
