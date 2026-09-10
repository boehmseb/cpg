/*
 * Copyright (c) 2026, Fraunhofer AISEC. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 *                    $$$$$$\  $$$$$$$\   $$$$$$\
 *                   $$  __$$\ $$  __$$\ $$  __$$\
 *                   $$ /  \__|$$ |  $$ |$$ /  \__|
 *                   $$ |      $$$$$$$  |$$ |$$$$\
 *                   $$ |      $$  ____/ $$ |\_$$ |
 *                   $$ |  $$\ $$ |      $$ |  $$ |
 *                   \$$$$$   |$$ |      \$$$$$   |
 *                    \______/ \__|       \______/
 *
 */
package de.fraunhofer.aisec.cpg.frontends.kotlin

import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.frontends.Language
import de.fraunhofer.aisec.cpg.frontends.LanguageFrontend
import de.fraunhofer.aisec.cpg.frontends.SupportsParallelParsing
import de.fraunhofer.aisec.cpg.frontends.TranslationException
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Namespace
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.edges.scopes.ImportStyle
import de.fraunhofer.aisec.cpg.graph.types.FunctionType
import de.fraunhofer.aisec.cpg.graph.types.Type
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import de.fraunhofer.aisec.cpg.sarif.Region
import java.io.File
import java.net.URI
import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtTypeElement
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.getChildOfType

/**
 * The [LanguageFrontend] for Kotlin source. It uses `kotlin-compiler-embeddable` to obtain a
 * [KtFile] PSI tree (see [KotlinParserEnvironment]) and translates it into CPG nodes. No semantic
 * analysis is performed; type/symbol/call resolution is delegated to the regular CPG passes.
 */
@SupportsParallelParsing(false)
class KotlinLanguageFrontend(ctx: TranslationContext, language: Language<KotlinLanguageFrontend>) :
    LanguageFrontend<PsiElement, KtTypeReference?>(ctx, language) {

    val declarationHandler = DeclarationHandler(this)
    val statementHandler = StatementHandler(this)
    val expressionHandler = ExpressionHandler(this)

    /** The whole source text of the file currently being parsed. */
    private lateinit var fileContent: String

    /** The URI of the file currently being parsed. */
    private lateinit var uri: URI

    /**
     * `lineStartOffsets[i]` is the character offset at which line `i + 1` (1-based) starts. Used to
     * turn a PSI [PsiElement.getTextRange] offset into a 1-based (line, column).
     */
    private var lineStartOffsets: IntArray = IntArray(0)

    @Throws(TranslationException::class)
    override fun parse(file: File): TranslationUnit {
        fileContent = file.readText(Charsets.UTF_8)
        uri = file.toURI()
        lineStartOffsets = computeLineStartOffsets(fileContent)

        val ktFile =
            try {
                KotlinParserEnvironment.parse(file.name, fileContent)
            } catch (ex: Exception) {
                throw TranslationException("Could not parse Kotlin file $file: ${ex.message}")
            }

        val tu = newTranslationUnit(file.path, rawNode = ktFile)
        currentTU = tu
        scopeManager.resetToGlobal(tu)

        // Fold the package directive into nested namespaces so that top-level symbols end up under
        // the right fully-qualified name (mirrors the Java frontend).
        val packageFqName = ktFile.packageFqName.asString()
        val holder: DeclarationHolder =
            if (packageFqName.isEmpty()) {
                tu
            } else {
                packageFqName.split(".").fold(null as Namespace?) { previous, segment ->
                    val fqn = previous?.name.fqn(segment)
                    val nsd =
                        newNamespace(
                            fqn,
                            rawNode = ktFile.packageDirective ?: ktFile,
                            holder = previous ?: tu,
                        )
                    scopeManager.enterScope(nsd)
                    nsd
                } ?: tu
            }

        // Imports live on the file scope so they are not visible as symbols in the whole namespace.
        scopeManager.enterScope(tu)
        for (import in ktFile.importDirectives) {
            val importedFqName = import.importedFqName ?: continue
            val style =
                if (import.isAllUnder) ImportStyle.IMPORT_ALL_SYMBOLS_FROM_NAMESPACE
                else ImportStyle.IMPORT_SINGLE_SYMBOL_FROM_NAMESPACE
            newImport(
                parseName(importedFqName.asString()),
                style = style,
                alias = import.aliasName?.let { parseName(it) },
                rawNode = import,
                holder = tu,
            )
        }
        scopeManager.leaveScope(tu)

        for (declaration in ktFile.declarations) {
            val handled = declarationHandler.handle(declaration)
            if (handled != null) {
                scopeManager.addDeclaration(handled)
                holder.addDeclaration(handled)
            }
        }

        // Leave the namespace scopes we entered, in reverse order.
        tu.allChildren<Namespace>().reversed().forEach { scopeManager.leaveScope(it) }

        return tu
    }

    override fun typeOf(type: KtTypeReference?): Type {
        // A missing type reference means the type is inferred by the Kotlin compiler; we let the
        // CPG's type resolution figure it out.
        val typeElement = type?.typeElement ?: return autoType()
        return typeOf(typeElement)
    }

    /** Resolves a [KtTypeElement] into a CPG [Type]. Nullability (`?`) is currently ignored. */
    fun typeOf(typeElement: KtTypeElement): Type {
        return when (typeElement) {
            is KtNullableType -> typeElement.innerType?.let { typeOf(it) } ?: unknownType()
            is KtUserType -> {
                val name = typeElement.referencedName ?: return unknownType()
                val generics =
                    typeElement.typeArguments.mapNotNull { it.typeReference }.map { typeOf(it) }
                // Prepend any qualifier (e.g. `Foo.Bar`).
                val qualified =
                    generateSequence(typeElement.qualifier) { it.qualifier }
                        .mapNotNull { it.referencedName }
                        .toList()
                        .asReversed()
                val fqn = (qualified + name).joinToString(".")
                objectType(fqn, generics)
            }
            is KtFunctionType -> {
                val paramTypes =
                    typeElement.parameters.mapNotNull { it.typeReference }.map { typeOf(it) }
                val returnType =
                    typeElement.returnTypeReference?.let { typeOf(it) } ?: unknownType()
                FunctionType(
                    funcTypeName(paramTypes, listOf(returnType)),
                    paramTypes,
                    listOf(returnType),
                    this.language,
                )
            }
            else -> objectType(typeElement.text.removeSuffix("?").trim())
        }
    }

    private fun funcTypeName(paramTypes: List<Type>, returnTypes: List<Type>): String {
        val params = paramTypes.joinToString(", ") { it.name.toString() }
        val returns = returnTypes.joinToString(", ") { it.name.toString() }
        return "($params) -> $returns"
    }

    override fun codeOf(astNode: PsiElement): String? {
        if (astNode is KtFile) {
            return fileContent
        }
        val range = astNode.textRange ?: return astNode.text
        return fileContent.substring(range.startOffset, range.endOffset)
    }

    override fun locationOf(astNode: PsiElement): PhysicalLocation? {
        val range = astNode.textRange ?: return null
        val (startLine, startColumn) = lineAndColumnOf(range.startOffset)
        val (endLine, endColumn) = lineAndColumnOf(range.endOffset)
        return PhysicalLocation(uri, Region(startLine, startColumn, endLine, endColumn))
    }

    override fun setComment(node: Node, astNode: PsiElement) {
        // Attach a directly preceding comment / KDoc, if any. This is a best-effort heuristic; the
        // precise comment-to-node matching is done via the core CommentMatcher elsewhere.
        val declaration = astNode as? KtDeclaration ?: return
        val doc = declaration.getChildOfType<KDoc>()
        if (doc != null) {
            node.comment = doc.text
            return
        }
        var prev = declaration.prevSibling
        while (prev != null && prev.text.isBlank()) {
            prev = prev.prevSibling
        }
        if (prev is PsiComment) {
            node.comment = prev.text
        }
    }

    /** Converts a 0-based character [offset] into a 1-based (line, column) pair. */
    private fun lineAndColumnOf(offset: Int): Pair<Int, Int> {
        if (lineStartOffsets.isEmpty()) return -1 to -1
        var lo = 0
        var hi = lineStartOffsets.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (lineStartOffsets[mid] <= offset) lo = mid else hi = mid - 1
        }
        val line = lo + 1
        val column = offset - lineStartOffsets[lo] + 1
        return line to column
    }

    private fun computeLineStartOffsets(text: String): IntArray {
        val starts = ArrayList<Int>()
        starts.add(0)
        for (i in text.indices) {
            if (text[i] == '\n') starts.add(i + 1)
        }
        return starts.toIntArray()
    }
}
