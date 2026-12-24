@file:OptIn(org.jetbrains.kotlin.fir.symbols.SymbolInternals::class)

package com.isycat.kotlin.compiler

import org.jetbrains.kotlin.KtPsiSourceElement
import org.jetbrains.kotlin.com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.fir.analysis.diagnostics.FirDiagnosticRenderers
import org.jetbrains.kotlin.fir.declarations.FirDeclarationOrigin
import org.jetbrains.kotlin.fir.originalForSubstitutionOverride
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.resolve.toSymbol
import org.jetbrains.kotlin.fir.resolve.typeParameterSymbol
import org.jetbrains.kotlin.fir.symbols.FirBasedSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirCallableSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirClassifierSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirVariableSymbol
import org.jetbrains.kotlin.fir.types.ConeClassLikeType
import org.jetbrains.kotlin.fir.types.ConeFlexibleType
import org.jetbrains.kotlin.fir.types.ConeKotlinType
import org.jetbrains.kotlin.fir.types.ConeKotlinTypeProjection
import org.jetbrains.kotlin.fir.types.ConeStarProjection
import org.jetbrains.kotlin.fir.types.ConeTypeParameterType
import org.jetbrains.kotlin.fir.types.abbreviatedType
import org.jetbrains.kotlin.fir.types.isMarkedNullable
import org.jetbrains.kotlin.fir.types.type
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeProjection
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * What a name in a file stands for: the declaration's signature as written (annotations, body and initializer left out; a
 * variable's inferred type added), where it is declared, and its KDoc.
 */
internal class Description private constructor(private val resolved: Resolved) {
    private val session = resolved.session
    private val file = resolved.file

    private fun at(offset: Int, path: (String) -> String): String? {
        val leaf = file.findElementAt(offset) ?: return null
        val name = generateSequence(leaf) { it.parent }.take(3).filterIsInstance<KtSimpleNameExpression>().firstOrNull() ?: return null
        val call = name.parent as? KtCallExpression
        val symbol = resolved.references[name]
            ?: call?.takeIf { it.calleeExpression === name && it !in resolved.implicitInvokes }?.let { resolved.calls[it] }
            ?: classifierOf(name)
            ?: return null
        val declared = declared(symbol)
        val declaration = (declared.source as? KtPsiSourceElement)?.psi as? KtDeclaration
            // A library's declaration, of which a klib holds no source.
            ?: return FirDiagnosticRenderers.SYMBOL.render(declared)
        val place = declaration.containingKtFile
        return listOfNotNull(
            signature(declaration, declared),
            listOf(place.packageFqName.asString(), path(place.name)).filter { it.isNotEmpty() }.joinToString(" · "),
            kdoc(declaration.docComment)?.let { "\n$it" },
        ).joinToString("\n")
    }

    /** The declaration [symbol] is of, where it is that with a call's type arguments put in. */
    private fun declared(symbol: FirBasedSymbol<*>): FirBasedSymbol<*> {
        val fir = (symbol as? FirCallableSymbol<*>)?.fir ?: return symbol
        if (fir.origin !is FirDeclarationOrigin.SubstitutionOverride.CallSite) return symbol
        return declared(fir.originalForSubstitutionOverride?.symbol ?: return symbol)
    }

    /** The class, object, alias or type parameter [expression] stands for. */
    /** The classifier a name refers to: a type's name, a qualifier's, or an imported class's. */
    private fun classifierOf(expression: KtSimpleNameExpression): FirClassifierSymbol<*>? {
        (resolved.references[expression] as? FirClassifierSymbol<*>)?.let { return it }
        val userType = expression.parent as? KtUserType
        if (userType != null && userType.referenceExpression == expression) return typeNameSymbol(userType)
        if (expression.getParentOfType<KtImportDirective>(true) != null) return importedClass(expression)
        return null
    }

    /** The classifier a user type's name stands for, from the resolved type of the type reference it is in. */
    private fun typeNameSymbol(userType: KtUserType): FirClassifierSymbol<*>? {
        // The outermost user type of this qualified chain, and how many qualifiers this name is from its end.
        var outer = userType
        var depth = 0
        while (true) {
            val parent = outer.parent as? KtUserType ?: break
            outer = parent
            depth++
        }
        val reference = referenceOf(outer) ?: return null
        val type = typeOf(reference)
        // A type alias's name names the alias, which the resolved type keeps as its abbreviation.
        val written = (if (depth == 0) (type?.abbreviatedType as? ConeClassLikeType) else null) ?: type
        val found = when (written) {
            is ConeTypeParameterType -> if (depth == 0) written.lookupTag.typeParameterSymbol else null
            is ConeClassLikeType -> {
                var classId: ClassId? = written.lookupTag.classId
                repeat(depth) { classId = classId?.outerClassId }
                if (depth == 0) written.lookupTag.toSymbol(session) else classId?.let { session.symbolProvider.getClassLikeSymbolByClassId(it) }
            }
            else -> null
        }
        // Where the type did not resolve (an alias whose expansion is missing from the classpath), the name still
        // names what the file imports or its package declares by it, as IntelliJ resolves a name.
        return found ?: if (outer === userType && userType.qualifier == null) userType.referencedName?.let(::classByName) else null
    }

    /** The class the file sees by its short [name]: imported by that name, else in the file's package. */
    private fun classByName(name: String): FirClassifierSymbol<*>? {
        val provider = session.symbolProvider
        for (directive in file.importDirectives) {
            val fq = directive.importedFqName ?: continue
            if (directive.isAllUnder || (directive.aliasName ?: fq.shortName().asString()) != name) continue
            val parts = fq.pathSegments()
            for (split in parts.size - 1 downTo 0) {
                val packageName = FqName.fromSegments(parts.subList(0, split).map { it.asString() })
                val relative = FqName.fromSegments(parts.subList(split, parts.size).map { it.asString() })
                provider.getClassLikeSymbolByClassId(ClassId(packageName, relative, false))?.let { return it }
            }
        }
        return provider.getClassLikeSymbolByClassId(ClassId(file.packageFqName, Name.identifier(name)))
    }

    /** The type reference [element] is the whole of, through `?`. */
    private fun referenceOf(element: KtTypeElement): KtTypeReference? {
        var e: PsiElement = element
        while (e.parent is KtNullableType) e = e.parent
        return e.parent as? KtTypeReference
    }

    /**
     * The resolved type of [reference]: its own, where the compiler kept one, else found in the type around it: a
     * type argument in its owner's arguments, a function type's receiver, parameter or result in the function type's.
     */
    private fun typeOf(reference: KtTypeReference): ConeKotlinType? {
        resolved.types[reference]?.let { return it.lowerBoundIfFlexible() }
        val parent = reference.parent
        if (parent is KtTypeProjection) {
            val arguments = parent.parent as? KtTypeArgumentList ?: return null
            val owner = arguments.parent as? KtUserType ?: return null
            // Only the last part's arguments come first in the resolved type's.
            if (owner.parent is KtUserType) return null
            val ownerType = typeOf(referenceOf(owner) ?: return null) as? ConeClassLikeType ?: return null
            return ownerType.typeArguments.getOrNull(arguments.arguments.indexOf(parent))?.type?.lowerBoundIfFlexible()
        }
        val function = generateSequence(parent) { it.parent }.take(3).firstOrNull { it is KtFunctionType } as? KtFunctionType ?: return null
        val functionType = typeOf(referenceOf(function) ?: return null) as? ConeClassLikeType ?: return null
        val receiver = if (function.receiverTypeReference != null) 1 else 0
        val index = when {
            reference === function.receiverTypeReference -> 0
            reference === function.returnTypeReference -> functionType.typeArguments.size - 1
            else -> function.parameters.indexOfFirst { it.typeReference === reference }.takeIf { it >= 0 }?.plus(receiver) ?: return null
        }
        return functionType.typeArguments.getOrNull(index)?.type?.lowerBoundIfFlexible()
    }

    /** A class named in an import: the name's own class if the import's path up to it names one. */
    private fun importedClass(expression: KtSimpleNameExpression): FirClassifierSymbol<*>? {
        val path = generateSequence<PsiElement>(expression) { (it.parent as? KtDotQualifiedExpression)?.takeIf { q -> q.selectorExpression === it || q.receiverExpression === it } }
            .last()
        val fqName = (path.parent as? KtImportDirective)?.importedFqName ?: return null
        val segments = fqName.pathSegments()
        val upTo = expressionIndex(path, expression) ?: return null
        // The longest package prefix whose remainder resolves as a class, as the import resolves.
        for (packageLength in upTo downTo 1) {
            val packageFq = FqName.fromSegments(segments.take(packageLength).map { it.asString() })
            val relative = FqName.fromSegments(segments.subList(packageLength, upTo + 1).map { it.asString() })
            session.symbolProvider.getClassLikeSymbolByClassId(ClassId(packageFq, relative, false))?.let { return it }
        }
        return null
    }

    /** Which segment of a dotted path [name] is, counting from 0. */
    private fun expressionIndex(path: PsiElement, name: KtSimpleNameExpression): Int? {
        val names = ArrayList<PsiElement>()
        fun walk(e: PsiElement) {
            if (e is KtDotQualifiedExpression) {
                walk(e.receiverExpression)
                e.selectorExpression?.let(::walk)
            } else names += e
        }
        walk(path)
        return names.indexOf(name).takeIf { it >= 0 }
    }

    private fun ConeKotlinType.lowerBoundIfFlexible(): ConeKotlinType = (this as? ConeFlexibleType)?.lowerBound ?: this

    /** [declaration] up to its body or initializer, its annotations and KDoc left out, its spaces folded. */
    private fun signature(declaration: KtDeclaration, symbol: FirBasedSymbol<*>): String {
        val start = declaration.startOffset
        val text = declaration.text
        val end = when (declaration) {
            is KtDeclarationWithBody -> (declaration.equalsToken ?: declaration.bodyExpression)?.startOffset
            is KtProperty -> (declaration.equalsToken ?: declaration.delegate ?: declaration.accessors.firstOrNull())?.startOffset
            is KtClassOrObject -> declaration.body?.startOffset
            else -> null
        }?.minus(start) ?: text.length
        val cut = ArrayList<TextRange>()
        declaration.docComment?.let { cut += it.textRange }
        declaration.collectDescendantsOfType<KtAnnotationEntry>().filter { it.textRange.endOffset - start <= end }.forEach { cut += it.textRange }
        val written = buildString {
            var at = 0
            for (range in cut.sortedBy { it.startOffset }) {
                val from = range.startOffset - start
                if (from >= end) break
                if (from > at) append(text, at, from)
                at = maxOf(at, range.endOffset - start)
            }
            if (at < end) append(text, at, end)
        }.replace(Regex("""\s+"""), " ").trim()
        // A variable without a written type: the type the compiler inferred.
        val inferred = (symbol as? FirVariableSymbol<*>)?.takeIf { (declaration as? KtCallableDeclaration)?.typeReference == null && declaration !is KtClassOrObject }
            ?.let { runCatching { shown(it.resolvedReturnType) }.getOrNull() }
        return if (inferred != null) "$written: $inferred" else written
    }

    /** A KDoc's text: its markers taken off each line, its paragraphs kept. */
    private fun kdoc(doc: KDoc?): String? {
        val text = doc?.text ?: return null
        return text.removePrefix("/**").removeSuffix("*/").lines()
            .map { it.trim().removePrefix("*").removePrefix(" ").trimEnd() }
            .dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
            .joinToString("\n").ifEmpty { null }
    }

    /** [type] with short names only: `Vector<Float,N>`. */
    private fun shown(type: ConeKotlinType): String = when (type) {
        is ConeFlexibleType -> shown(type.lowerBound)
        is ConeClassLikeType -> type.lookupTag.classId.shortClassName.asString() +
            (if (type.typeArguments.isEmpty()) "" else type.typeArguments.joinToString(",", "<", ">") { argument ->
                when (argument) {
                    is ConeStarProjection -> "*"
                    is ConeKotlinTypeProjection -> argument.kind.name.let { if (it == "IN") "in" else if (it == "OUT") "out" else "" } + shown(argument.type)
                }
            })
        is ConeTypeParameterType -> type.lookupTag.name.asString()
        else -> type.toString()
    } + if (type.isMarkedNullable) "?" else ""

    companion object {
        /** What the name at [offset] in [resolved] stands for, or null; [path] says the file name shown of a source. */
        fun at(resolved: Resolved, offset: Int, path: (String) -> String): String? = Description(resolved).at(offset, path)
    }
}
