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

import de.fraunhofer.aisec.cpg.frontends.*
import de.fraunhofer.aisec.cpg.graph.HasOverloadedOperation
import de.fraunhofer.aisec.cpg.graph.Visibility
import de.fraunhofer.aisec.cpg.graph.declarations.Declaration
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.ValueDeclaration
import de.fraunhofer.aisec.cpg.graph.expressions.BinaryOperator
import de.fraunhofer.aisec.cpg.graph.expressions.MemberAccess
import de.fraunhofer.aisec.cpg.graph.expressions.UnaryOperator
import de.fraunhofer.aisec.cpg.graph.scopes.RecordScope
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.graph.scopes.Symbol
import de.fraunhofer.aisec.cpg.graph.types.*
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.persistence.DoNotPersist
import kotlin.reflect.KClass

/** The Kotlin visibility modifier keywords. */
const val PRIVATE = "private"

const val PROTECTED = "protected"
const val INTERNAL = "internal"
const val PUBLIC = "public"

/** Marks a class-level (rather than per-instance) member when it appears on a record member. */
const val CONST = "const"

const val JVM_STATIC = "@JvmStatic"

/**
 * The Kotlin (source) language. Backed by [KotlinLanguageFrontend], which parses `.kt` files using
 * the embeddable Kotlin compiler's PSI parser without semantic analysis.
 */
open class KotlinLanguage :
    Language<KotlinLanguageFrontend>(),
    HasClasses,
    HasSuperClasses,
    HasGenerics,
    HasImplicitReceiver,
    HasFirstClassFunctions,
    HasAnonymousIdentifier,
    HasShortCircuitOperators,
    HasFunctionOverloading,
    HasOperatorOverloading,
    HasFunctionStyleConstruction,
    HasVisibilityModifiers,
    HasDefaultArguments,
    HasGlobalVariables,
    HasGlobalFunctions {
    override val fileExtensions = listOf("kt")
    override val namespaceDelimiter = "."

    @DoNotPersist
    override val frontend: KClass<out KotlinLanguageFrontend> = KotlinLanguageFrontend::class

    override val superClassKeyword = "super"
    override val receiverName = "this"

    override val conjunctiveOperators = listOf("&&")
    override val disjunctiveOperators = listOf("||")

    override val startCharacter = '<'
    override val endCharacter = '>'

    /** See https://kotlinlang.org/docs/operator-overloading.html. */
    override val compoundAssignmentOperators = setOf("+=", "-=", "*=", "/=", "%=")

    @DoNotPersist
    override val builtInTypes: Map<String, Type> =
        buildMap {
                fun reg(short: String, type: Type) {
                    put(short, type)
                    put("kotlin.$short", type)
                }

                reg("Boolean", BooleanType("kotlin.Boolean", language = this@KotlinLanguage))
                reg(
                    "Byte",
                    IntegerType("kotlin.Byte", 8, this@KotlinLanguage, NumericType.Modifier.SIGNED),
                )
                reg(
                    "Short",
                    IntegerType(
                        "kotlin.Short",
                        16,
                        this@KotlinLanguage,
                        NumericType.Modifier.SIGNED,
                    ),
                )
                reg(
                    "Int",
                    IntegerType("kotlin.Int", 32, this@KotlinLanguage, NumericType.Modifier.SIGNED),
                )
                reg(
                    "Long",
                    IntegerType("kotlin.Long", 64, this@KotlinLanguage, NumericType.Modifier.SIGNED),
                )
                reg(
                    "UByte",
                    IntegerType(
                        "kotlin.UByte",
                        8,
                        this@KotlinLanguage,
                        NumericType.Modifier.UNSIGNED,
                    ),
                )
                reg(
                    "UShort",
                    IntegerType(
                        "kotlin.UShort",
                        16,
                        this@KotlinLanguage,
                        NumericType.Modifier.UNSIGNED,
                    ),
                )
                reg(
                    "UInt",
                    IntegerType(
                        "kotlin.UInt",
                        32,
                        this@KotlinLanguage,
                        NumericType.Modifier.UNSIGNED,
                    ),
                )
                reg(
                    "ULong",
                    IntegerType(
                        "kotlin.ULong",
                        64,
                        this@KotlinLanguage,
                        NumericType.Modifier.UNSIGNED,
                    ),
                )
                reg(
                    "Char",
                    IntegerType(
                        "kotlin.Char",
                        16,
                        this@KotlinLanguage,
                        NumericType.Modifier.UNSIGNED,
                    ),
                )
                reg(
                    "Float",
                    FloatingPointType(
                        "kotlin.Float",
                        32,
                        this@KotlinLanguage,
                        NumericType.Modifier.SIGNED,
                    ),
                )
                reg(
                    "Double",
                    FloatingPointType(
                        "kotlin.Double",
                        64,
                        this@KotlinLanguage,
                        NumericType.Modifier.SIGNED,
                    ),
                )
                reg("String", StringType("kotlin.String", this@KotlinLanguage))
                // Unit is void-like; Nothing is the bottom type (kept as a plain object type so it
                // does not compare equal to Unit).
                reg("Unit", IncompleteType(this@KotlinLanguage))
                reg(
                    "Nothing",
                    ObjectType("kotlin.Nothing", listOf(), false, true, this@KotlinLanguage),
                )
            }
            .toMap()

    /**
     * Maps Kotlin's declaration modifiers onto the canonical [Declaration.visibility] (and
     * `isStatic`). Kotlin's default visibility is `public` (unlike Java's package-private default).
     * Kotlin's `internal` means "visible within the same module", which is closest to
     * [Visibility.PACKAGE] (module visibility) rather than [Visibility.INTERNAL] (which denotes
     * single-translation-unit linkage, e.g. C's file-scope `static`).
     */
    override fun applyModifiers(declaration: Declaration, scope: Scope?) {
        when {
            PRIVATE in declaration.modifiers -> declaration.visibility = Visibility.PRIVATE
            PROTECTED in declaration.modifiers -> declaration.visibility = Visibility.PROTECTED
            INTERNAL in declaration.modifiers -> declaration.visibility = Visibility.PACKAGE
            PUBLIC in declaration.modifiers -> declaration.visibility = Visibility.PUBLIC
        }

        if (declaration.visibility == Visibility.UNKNOWN) {
            declaration.visibility = Visibility.PUBLIC
        }

        if (
            scope is RecordScope &&
                (CONST in declaration.modifiers || JVM_STATIC in declaration.modifiers)
        ) {
            (declaration as? ValueDeclaration)?.isStatic = true
        }
    }

    /**
     * Kotlin-specific `super` resolution is not yet implemented; the [SymbolResolver] falls back to
     * its default handling.
     */
    override fun SymbolResolver.handleSuperExpression(
        memberExpression: MemberAccess,
        curClass: Record,
    ): Boolean = false

    /** See https://kotlinlang.org/docs/operator-overloading.html. */
    override val overloadedOperatorNames:
        Map<Pair<KClass<out HasOverloadedOperation>, String>, Symbol> =
        mapOf(
            BinaryOperator::class of "+" to "plus",
            BinaryOperator::class of "-" to "minus",
            BinaryOperator::class of "*" to "times",
            BinaryOperator::class of "/" to "div",
            BinaryOperator::class of "%" to "rem",
            BinaryOperator::class of ".." to "rangeTo",
            BinaryOperator::class of "..<" to "rangeUntil",
            BinaryOperator::class of "in" to "contains",
            BinaryOperator::class of "+=" to "plusAssign",
            BinaryOperator::class of "-=" to "minusAssign",
            BinaryOperator::class of "*=" to "timesAssign",
            BinaryOperator::class of "/=" to "divAssign",
            BinaryOperator::class of "%=" to "remAssign",
            BinaryOperator::class of "==" to "equals",
            BinaryOperator::class of "<" to "compareTo",
            BinaryOperator::class of "<=" to "compareTo",
            BinaryOperator::class of ">" to "compareTo",
            BinaryOperator::class of ">=" to "compareTo",
            UnaryOperator::class of "+" to "unaryPlus",
            UnaryOperator::class of "-" to "unaryMinus",
            UnaryOperator::class of "!" to "not",
            UnaryOperator::class of "++" to "inc",
            UnaryOperator::class of "--" to "dec",
        )
}
