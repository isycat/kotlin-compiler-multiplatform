@file:OptIn(org.jetbrains.kotlin.fir.symbols.SymbolInternals::class, org.jetbrains.kotlin.fir.declarations.DirectDeclarationsAccess::class)

package com.isycat.kotlin.compiler

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirResolvePhase
import org.jetbrains.kotlin.fir.declarations.utils.visibility
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.resolve.toSymbol
import org.jetbrains.kotlin.fir.resolve.scope
import org.jetbrains.kotlin.fir.scopes.CallableCopyTypeCalculator
import org.jetbrains.kotlin.fir.scopes.FirContainingNamesAwareScope
import org.jetbrains.kotlin.fir.scopes.defaultImportsProvider
import org.jetbrains.kotlin.fir.scopes.unsubstitutedScope
import org.jetbrains.kotlin.fir.symbols.impl.FirCallableSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirEnumEntrySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirFieldSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirNamedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirPropertySymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirTypeAliasSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirVariableSymbol
import org.jetbrains.kotlin.fir.types.ConeClassLikeType
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.ConeTypeParameterType
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.fir.types.coneType
import org.jetbrains.kotlin.fir.types.renderReadable
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDestructuringDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin
import org.jetbrains.kotlin.descriptors.Visibility
import org.jetbrains.kotlin.fir.symbols.FirBasedSymbol
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtTypeAlias

/** What an offer is. */
internal enum class OfferKind { LOCAL, PARAMETER, PROPERTY, FUNCTION, CLASS, INTERFACE, OBJECT, ENUM, ENUM_ENTRY, TYPE_ALIAS, KEYWORD }

/** A completion: its name, what it is, its type or package, what is put in for it, and where the caret then goes in that. */
internal class Offer(val text: String, val kind: OfferKind, val detail: String, val insert: String = text, val caretAt: Int = insert.length)

/**
 * Completion, from the compiler's analysis of the text with a placeholder name at the caret: after a dot, the receiver's members (its type's scope: declared and inherited) and the
 * extensions visible for it; elsewhere, the names in scope nearest first: locals and parameters, the members of the
 * classes around the caret, the file's declarations, its package's, imported ones, Kotlin's default imports, and
 * keywords. Offers match the typed prefix by its start or its camel humps.
 */
internal object Completions {
    /** The name put at the caret before analysing, so the code reads as complete there. */
    const val PLACEHOLDER = "completionPlaceholder"

    /** Kotlin's keywords offered where names are. */
    private val KEYWORDS = listOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null", "object",
        "return", "super", "this", "throw", "true", "try", "typealias", "val", "var", "when", "while", "override", "private",
        "internal", "protected", "public", "open", "abstract", "data", "enum", "sealed", "inline", "suspend", "lateinit", "const",
        "companion", "operator", "infix", "import", "package", "by", "init", "constructor", "where",
    )

    /** The packages every file sees whole, as the compiler has them for what the code is compiled for (`kotlin.js`). */
    private fun defaultImports(session: FirSession): List<FqName> =
        session.defaultImportsProvider.getDefaultImports(true).filter { it.isAllUnder }.map { it.fqName }

    /** The most offers given, nearest and best matching first. */
    private const val MOST = 200

    /** The offers for the word typed before [offset], in [resolved], analysed with [PLACEHOLDER] at [offset]. */
    fun at(resolved: Resolved, offset: Int, prefix: String): List<Offer> {
        val leaf = resolved.file.findElementAt(offset) ?: return emptyList()
        val name = generateSequence<PsiElement>(leaf) { it.parent }.take(3).filterIsInstance<KtSimpleNameExpression>().firstOrNull() ?: return emptyList()
        val found = LinkedHashMap<String, Pair<Int, Offer>>()
        fun add(rank: Int, offer: Offer) {
            if (offer.text == PLACEHOLDER || !matches(prefix, offer.text)) return
            val key = offer.text + "|" + offer.kind + "|" + offer.detail
            val kept = found[key]
            if (kept == null || kept.first > rank) found[key] = rank to offer
        }
        // The receiver before a dot (of a name or a call) or before `::`.
        val selector = (name.parent as? KtCallExpression)?.takeIf { it.calleeExpression === name } ?: name
        val qualified = (selector.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === selector }
        val reference = (name.parent as? KtCallableReferenceExpression)?.takeIf { it.callableReference === name }
        val receiver = qualified?.receiverExpression ?: reference?.receiverExpression
        if (receiver != null) {
            members(resolved, receiver, reference != null, ::add)
        } else {
            names(resolved, name, ::add)
        }
        // Exact-case prefix first, then by nearness, then shorter and alphabetical.
        return found.values.sortedWith(
            compareBy<Pair<Int, Offer>> { if (it.second.text.startsWith(prefix)) 0 else if (it.second.text.startsWith(prefix, ignoreCase = true)) 1 else 2 }
                .thenBy { it.first }.thenBy { it.second.text.length }.thenBy { it.second.text },
        ).take(MOST).map { it.second }
    }

    /** Whether [candidate] starts with [prefix], ignoring case, or matches it by camel humps (`gI` for `getItem`). */
    fun matches(prefix: String, candidate: String): Boolean {
        if (prefix.isEmpty() || candidate.startsWith(prefix, ignoreCase = true)) return true
        if (!candidate.startsWith(prefix.substring(0, 1), ignoreCase = true)) return false
        var p = 0
        for ((i, c) in candidate.withIndex()) {
            if (p == prefix.length) return true
            val hump = i == 0 || c.isUpperCase() || candidate[i - 1] == '_'
            if (c.equals(prefix[p], ignoreCase = true) && (hump || p > 0 && candidate[i - 1].equals(prefix[p - 1], ignoreCase = true))) p++
        }
        return p == prefix.length
    }

    /**
     * After a dot: the receiver's members, or a class's nested classes, enum entries and companion's, or an object's
     * own; after `::` ([reference]), a class's own members as well.
     */
    private fun members(resolved: Resolved, receiver: KtExpression, reference: Boolean, add: (Int, Offer) -> Unit) {
        val session = resolved.session
        // A class named before the dot: its companion's members, its nested classes, its enum entries.
        val classifier = resolved.references[receiver] ?: (receiver as? KtQualifiedExpression)?.selectorExpression?.let { resolved.references[it] }
        if (classifier is FirClassSymbol<*>) {
            val scope = classifier.unsubstitutedScope(session, resolved.scopeSession, false, FirResolvePhase.STATUS)
            if (reference) {
                callables(scope, 0, null, add)
                return
            }
            for (name in scope.getClassifierNames()) scope.processClassifiersByNameWithSubstitution(name) { symbol, _ -> offerClassifier(symbol, 0, add) }
            (classifier as? FirRegularClassSymbol)?.fir?.declarations?.forEach { declaration ->
                if (declaration is org.jetbrains.kotlin.fir.declarations.FirEnumEntry) add(0, Offer(declaration.name.asString(), OfferKind.ENUM_ENTRY, classifier.classId.shortClassName.asString()))
            }
            (classifier as? FirRegularClassSymbol)?.fir?.companionObjectSymbol?.let { companion ->
                callables(companion.unsubstitutedScope(session, resolved.scopeSession, false, FirResolvePhase.STATUS), 1, null, add)
            }
            // An object's own members.
            if (classifier is FirRegularClassSymbol && classifier.classKind == ClassKind.OBJECT) callables(scope, 0, null, add)
            return
        }
        val type = resolved.expressionTypes[receiver] ?: return
        type.scope(session, resolved.scopeSession, CallableCopyTypeCalculator.DoNothing, FirResolvePhase.STATUS)?.let { callables(it, 0, null, add) }
        extensions(resolved, type, 2, add)
    }

    /** The callables of [scope], public ones (and those of the classes around the caret), each once. */
    private fun callables(scope: FirContainingNamesAwareScope, rank: Int, inside: Set<ClassId>?, add: (Int, Offer) -> Unit) {
        for (name in scope.getCallableNames()) {
            scope.processFunctionsByName(name) { if (visible(it, inside)) add(rank, offerOf(it)) }
            scope.processPropertiesByName(name) { if (visible(it, inside)) offerOfVariable(it)?.let { offer -> add(rank, offer) } }
        }
    }

    private fun visible(symbol: FirCallableSymbol<*>, inside: Set<ClassId>?): Boolean {
        val visibility = symbol.visibility
        if (visibility == Visibilities.Public || visibility == Visibilities.Unknown) return true
        // A library's internal declarations are its own.
        if (visibility == Visibilities.Internal) return symbol.origin == FirDeclarationOrigin.Source
        val owner = symbol.callableId?.classId ?: return true
        return inside != null && owner in inside && visibility != Visibilities.PrivateToThis
    }

    /** Top-level extensions visible in the file whose receiver [type] can be. */
    private fun extensions(resolved: Resolved, type: ConeKotlinType, rank: Int, add: (Int, Offer) -> Unit) {
        val session = resolved.session
        val supertypes = supertypeClasses(resolved, type)
        for (pkg in packagesInScope(resolved)) {
            val names = session.symbolProvider.symbolNamesProvider.getTopLevelCallableNamesInPackage(pkg) ?: continue
            for (name in names) {
                for (symbol in session.symbolProvider.getTopLevelCallableSymbols(pkg, name)) {
                    val receiver = (symbol.fir.receiverParameter?.typeRef as? FirResolvedTypeRef)?.coneType ?: continue
                    val applies = when (receiver) {
                        is ConeTypeParameterType -> true
                        is ConeClassLikeType -> receiver.lookupTag.classId in supertypes || receiver.lookupTag.classId == ANY
                        else -> false
                    }
                    if (applies) when (symbol) {
                        is FirNamedFunctionSymbol -> add(rank, offerOf(symbol))
                        is FirVariableSymbol<*> -> offerOfVariable(symbol)?.let { add(rank, it) }
                        else -> {}
                    }
                }
            }
        }
    }

    /** The classes [type] is or extends, by their ids. */
    private fun supertypeClasses(resolved: Resolved, type: ConeKotlinType): Set<ClassId> {
        val out = HashSet<ClassId>()
        fun collect(type: ConeKotlinType?) {
            val tag = (type as? ConeClassLikeType)?.lookupTag ?: return
            if (!out.add(tag.classId)) return
            val symbol = tag.toSymbol(resolved.session) as? FirClassSymbol<*> ?: return
            for (superType in symbol.fir.superTypeRefs) collect((superType as? FirResolvedTypeRef)?.coneType)
        }
        collect(type.lowerBoundIfFlexible())
        out += ANY
        return out
    }

    private fun ConeKotlinType.lowerBoundIfFlexible(): ConeKotlinType = (this as? org.jetbrains.kotlin.fir.types.ConeFlexibleType)?.lowerBound ?: this

    /** The packages whose declarations the file sees without importing them by name: its own, star imports, the defaults. */
    private fun packagesInScope(resolved: Resolved): List<FqName> {
        val file = resolved.file
        return listOf(file.packageFqName) + file.importDirectives.filter { it.isAllUnder }.mapNotNull { it.importedFqName } + defaultImports(resolved.session) +
            file.importDirectives.filter { !it.isAllUnder }.mapNotNull { it.importedFqName?.parent() }
    }

    /** A plain name: what is in scope at it, nearest first. */
    private fun names(resolved: Resolved, name: KtSimpleNameExpression, add: (Int, Offer) -> Unit) {
        val session = resolved.session
        val at = name.textRange.startOffset
        // Locals and parameters, the nearest first.
        var rank = 0
        var element: PsiElement? = name
        val classesAround = LinkedHashSet<KtClassOrObject>()
        // The DSLs (`@DslMarker` annotations) whose receivers the caret is already inside, nearest first.
        val dslsEntered = HashSet<ClassId>()
        while (element != null && element !is KtFile) {
            val parent = element.parent
            when (parent) {
                is KtBlockExpression -> for (statement in parent.statements) {
                    if (statement.textRange.startOffset >= at) break
                    when (statement) {
                        is KtProperty -> statement.name?.let { add(rank, Offer(it, OfferKind.LOCAL, typeText(resolved, statement))) }
                        is KtDestructuringDeclaration -> statement.entries.forEach { e -> e.name?.let { add(rank, Offer(it, OfferKind.LOCAL, "")) } }
                        is KtNamedFunction -> statement.name?.let { add(rank, functionOffer(it, statement)) }
                        else -> {}
                    }
                }
                is KtFunctionLiteral -> {
                    if (parent.valueParameters.isEmpty() && !parent.hasParameterSpecification()) add(rank, Offer("it", OfferKind.PARAMETER, "the lambda's parameter"))
                    // A lambda with a receiver (`apply { }`, a builder's block): the receiver's members are in scope
                    // without a name, unless a nearer receiver of the same DSL hides it, as the compiler has it.
                    receiverOf(resolved, parent)?.let { receiver ->
                        val markers = dslMarkers(resolved, receiver)
                        if (markers.none { it in dslsEntered }) {
                            receiver.scope(session, resolved.scopeSession, CallableCopyTypeCalculator.DoNothing, FirResolvePhase.STATUS)?.let { callables(it, rank, null, add) }
                            extensions(resolved, receiver, rank + 1, add)
                        }
                        dslsEntered += markers
                    }
                }
                is KtForExpression -> parent.loopParameter?.name?.let { add(rank, Offer(it, OfferKind.LOCAL, "")) }
                is KtCatchClause -> parent.catchParameter?.name?.let { add(rank, Offer(it, OfferKind.LOCAL, parent.catchParameter?.typeReference?.text ?: "")) }
                is KtClassOrObject -> classesAround += parent
                else -> {}
            }
            if (parent is KtFunction) for (parameter in parent.valueParameters) parameter.name?.let { add(rank, Offer(it, OfferKind.PARAMETER, parameter.typeReference?.text ?: "")) }
            if (parent is KtClassOrObject) parent.primaryConstructorParameters.forEach { p -> p.name?.let { add(rank + 1, Offer(it, if (p.hasValOrVar()) OfferKind.PROPERTY else OfferKind.PARAMETER, p.typeReference?.text ?: "")) } }
            element = parent
            rank++
        }
        // The members of the classes around, with what they inherit, and their companions'.
        val inside = classesAround.mapNotNull { it.getClassId() }.toSet()
        for (klass in classesAround) {
            val symbol = klass.getClassId()?.let { session.symbolProvider.getClassLikeSymbolByClassId(it) } as? FirClassSymbol<*> ?: continue
            val scope = symbol.unsubstitutedScope(session, resolved.scopeSession, false, FirResolvePhase.STATUS)
            callables(scope, rank, inside, add)
            for (n in scope.getClassifierNames()) scope.processClassifiersByNameWithSubstitution(n) { symbol, _ -> offerClassifier(symbol, rank, add) }
            (symbol as? FirRegularClassSymbol)?.fir?.companionObjectSymbol?.let { companion ->
                callables(companion.unsubstitutedScope(session, resolved.scopeSession, false, FirResolvePhase.STATUS), rank, inside, add)
            }
            rank++
        }
        // The file's own declarations.
        for (declaration in resolved.file.declarations) offerDeclaration(resolved, declaration, rank, add)
        rank++
        // Its package's, those imported by name, then star imports and Kotlin's defaults.
        val provider = session.symbolProvider
        val pkg = resolved.file.packageFqName
        offerPackage(resolved, pkg, rank++, add)
        for (import in resolved.file.importDirectives) {
            val fq = import.importedFqName ?: continue
            if (import.isAllUnder) continue
            val shown = import.aliasName ?: fq.shortName().asString()
            provider.getClassLikeSymbolByClassId(ClassId.topLevel(fq))?.let { offerClassifier(it, rank, add, shown) }
            for (symbol in provider.getTopLevelCallableSymbols(fq.parent(), fq.shortName())) offerCallable(symbol, rank, add, shown)
        }
        rank++
        for (star in resolved.file.importDirectives.filter { it.isAllUnder }.mapNotNull { it.importedFqName }) offerPackage(resolved, star, rank, add)
        rank++
        for (default in defaultImports(session)) offerPackage(resolved, default, rank, add)
        rank++
        for (keyword in KEYWORDS) add(rank, Offer(keyword, OfferKind.KEYWORD, ""))
    }

    /** The type the lambda [literal] has as its receiver (`T.() -> Unit` given a block), or null where it has none. */
    private fun receiverOf(resolved: Resolved, literal: KtFunctionLiteral): ConeKotlinType? {
        val function = (resolved.declarations[literal] ?: resolved.declarations[literal.parent])
            ?.firstNotNullOfOrNull { it as? org.jetbrains.kotlin.fir.symbols.impl.FirAnonymousFunctionSymbol } ?: return null
        return (function.fir.receiverParameter?.typeRef as? FirResolvedTypeRef)?.coneType
    }

    /**
     * The DSLs [type] is a receiver of: the annotations marked `@DslMarker` of its class and of every class it extends,
     * as the compiler has them (a builder's scopes sharing one marked base are one DSL).
     */
    private fun dslMarkers(resolved: Resolved, type: ConeKotlinType): Set<ClassId> {
        val provider = resolved.session.symbolProvider
        val found = HashSet<ClassId>()
        val seen = HashSet<ClassId>()
        fun visit(type: ConeKotlinType) {
            val classId = (type.lowerBoundIfFlexible() as? ConeClassLikeType)?.lookupTag?.classId ?: return
            if (!seen.add(classId)) return
            val symbol = provider.getClassLikeSymbolByClassId(classId) ?: return
            symbol.resolvedAnnotationClassIds.filterTo(found) { annotation ->
                provider.getClassLikeSymbolByClassId(annotation)?.resolvedAnnotationClassIds?.contains(DSL_MARKER) == true
            }
            (symbol as? FirClassSymbol<*>)?.resolvedSuperTypes?.forEach(::visit)
        }
        visit(type)
        return found
    }

    private val DSL_MARKER = ClassId.topLevel(FqName("kotlin.DslMarker"))

    /** A package's top-level classes and callables that [file] can use (not extensions, which are offered after a dot). */
    private fun offerPackage(resolved: Resolved, pkg: FqName, rank: Int, add: (Int, Offer) -> Unit) {
        val provider = resolved.session.symbolProvider
        val names = provider.symbolNamesProvider
        names.getTopLevelClassifierNamesInPackage(pkg)?.forEach { n ->
            provider.getClassLikeSymbolByClassId(ClassId(pkg, n))?.takeIf { usable(resolved.file, it, it.rawStatus.visibility) }?.let { offerClassifier(it, rank, add) }
        }
        names.getTopLevelCallableNamesInPackage(pkg)?.forEach { n ->
            for (symbol in provider.getTopLevelCallableSymbols(pkg, n)) {
                if (symbol.fir.receiverParameter == null && usable(resolved.file, symbol, symbol.rawStatus.visibility)) offerCallable(symbol, rank, add)
            }
        }
    }

    /**
     * Whether [file] can use a top-level declaration: a public one, the module's internal ones, its own private ones
     * (not a library's internal ones).
     */
    private fun usable(file: KtFile, symbol: FirBasedSymbol<*>, visibility: Visibility): Boolean = when {
        visibility == Visibilities.Public || visibility == Visibilities.Unknown -> true
        symbol.origin != FirDeclarationOrigin.Source -> false
        visibility == Visibilities.Internal -> true
        visibility == Visibilities.Private -> (symbol.source as? org.jetbrains.kotlin.KtPsiSourceElement)?.psi?.containingFile === file
        else -> false
    }

    private fun offerDeclaration(resolved: Resolved, declaration: KtDeclaration, rank: Int, add: (Int, Offer) -> Unit) {
        val name = (declaration as? KtNamedDeclaration)?.name ?: return
        when (declaration) {
            is KtNamedFunction -> if (declaration.receiverTypeReference == null) add(rank, functionOffer(name, declaration))
            is KtProperty -> if (declaration.receiverTypeReference == null) add(rank, Offer(name, OfferKind.PROPERTY, typeText(resolved, declaration)))
            is KtClassOrObject -> add(rank, Offer(name, when {
                declaration is org.jetbrains.kotlin.psi.KtObjectDeclaration -> OfferKind.OBJECT
                (declaration as? org.jetbrains.kotlin.psi.KtClass)?.isInterface() == true -> OfferKind.INTERFACE
                (declaration as? org.jetbrains.kotlin.psi.KtClass)?.isEnum() == true -> OfferKind.ENUM
                else -> OfferKind.CLASS
            }, resolved.file.packageFqName.asString()))
            is KtTypeAlias -> add(rank, Offer(name, OfferKind.TYPE_ALIAS, resolved.file.packageFqName.asString()))
            else -> {}
        }
    }

    private fun offerCallable(symbol: FirCallableSymbol<*>, rank: Int, add: (Int, Offer) -> Unit, shown: String? = null) {
        when (symbol) {
            is FirNamedFunctionSymbol -> add(rank, offerOf(symbol, shown))
            is FirVariableSymbol<*> -> offerOfVariable(symbol, shown)?.let { add(rank, it) }
            else -> {}
        }
    }

    private fun offerClassifier(symbol: org.jetbrains.kotlin.fir.symbols.impl.FirClassifierSymbol<*>, rank: Int, add: (Int, Offer) -> Unit, shown: String? = null) {
        val classLike = symbol as? FirClassLikeSymbol<*> ?: return
        val name = shown ?: classLike.classId.shortClassName.asString()
        val kind = when (classLike) {
            is FirTypeAliasSymbol -> OfferKind.TYPE_ALIAS
            is FirRegularClassSymbol -> when (classLike.classKind) {
                ClassKind.INTERFACE -> OfferKind.INTERFACE
                ClassKind.OBJECT -> OfferKind.OBJECT
                ClassKind.ENUM_CLASS -> OfferKind.ENUM
                else -> OfferKind.CLASS
            }
            else -> OfferKind.CLASS
        }
        add(rank, Offer(name, kind, classLike.classId.packageFqName.asString()))
    }

    /** A function's offer: its name and parameters, put in with its parentheses, or a trailing lambda's braces. */
    private fun offerOf(symbol: FirNamedFunctionSymbol, shown: String? = null): Offer {
        val name = shown ?: symbol.name.asString()
        val parameters = symbol.fir.valueParameters
        val signature = parameters.joinToString(", ", "(", ")") { p -> "${p.name}: ${render(p.returnTypeRef)}" } + ": " + render(symbol.fir.returnTypeRef)
        val lambdaOnly = parameters.size == 1 && (parameters[0].returnTypeRef as? FirResolvedTypeRef)?.coneType?.let(::isFunctionType) == true
        return when {
            lambdaOnly -> Offer(name, OfferKind.FUNCTION, signature, "$name {  }", name.length + 3)
            parameters.isEmpty() -> Offer(name, OfferKind.FUNCTION, signature, "$name()")
            else -> Offer(name, OfferKind.FUNCTION, signature, "$name()", name.length + 1)
        }
    }

    private fun functionOffer(name: String, function: KtNamedFunction): Offer {
        val parameters = function.valueParameters
        val signature = parameters.joinToString(", ", "(", ")") { it.text } + (function.typeReference?.let { ": ${it.text}" } ?: "")
        return if (parameters.isEmpty()) Offer(name, OfferKind.FUNCTION, signature, "$name()") else Offer(name, OfferKind.FUNCTION, signature, "$name()", name.length + 1)
    }

    private fun offerOfVariable(symbol: FirVariableSymbol<*>, shown: String? = null): Offer? {
        val kind = when (symbol) {
            is FirEnumEntrySymbol -> OfferKind.ENUM_ENTRY
            is FirPropertySymbol, is FirFieldSymbol -> OfferKind.PROPERTY
            else -> return null
        }
        return Offer(shown ?: symbol.name.asString(), kind, render(symbol.fir.returnTypeRef))
    }

    private fun isFunctionType(type: ConeKotlinType): Boolean =
        (type as? ConeClassLikeType)?.lookupTag?.classId?.asFqNameString()?.matches(Regex("""kotlin\.(coroutines\.)?(Suspend)?Function\d+""")) == true

    private fun render(typeRef: org.jetbrains.kotlin.fir.types.FirTypeRef): String =
        (typeRef as? FirResolvedTypeRef)?.coneType?.let { runCatching { it.renderReadable() }.getOrNull() } ?: ""

    /** A local or property's type as written, else as resolved. */
    private fun typeText(resolved: Resolved, property: KtProperty): String =
        property.typeReference?.text ?: property.initializer?.let { resolved.expressionTypes[it] }?.let { runCatching { it.renderReadable() }.getOrNull() } ?: ""

    private val ANY = ClassId.topLevel(FqName("kotlin.Any"))
}
