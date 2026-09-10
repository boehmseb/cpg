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

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.psi.*

/**
 * Handles Kotlin value [KtExpression]s. Statement-like forms are delegated to [StatementHandler].
 */
class ExpressionHandler(frontend: KotlinLanguageFrontend) :
    KotlinHandler<Expression, KtElement>(::ProblemExpression, frontend) {

    override fun handleNode(node: KtElement): Expression {
        return when (node) {
            is KtConstantExpression -> handleConstant(node)
            is KtStringTemplateExpression -> handleStringTemplate(node)
            is KtNameReferenceExpression -> newReference(node.getReferencedName(), rawNode = node)
            is KtCallExpression -> handleCall(node)
            is KtDotQualifiedExpression -> handleQualified(node, safe = false)
            is KtSafeQualifiedExpression -> handleQualified(node, safe = true)
            is KtBinaryExpression -> handleBinary(node)
            is KtBinaryExpressionWithTypeRHS -> handleBinaryWithType(node)
            is KtIsExpression -> handleIs(node)
            is KtPrefixExpression -> handleUnary(node, prefix = true)
            is KtPostfixExpression -> handleUnary(node, prefix = false)
            is KtParenthesizedExpression ->
                node.expression?.let { handle(it) } ?: problem(node, "empty parentheses")
            is KtAnnotatedExpression ->
                node.baseExpression?.let { handle(it) } ?: problem(node, "empty annotated expr")
            is KtLambdaExpression -> handleLambda(node)
            is KtThisExpression -> newReference("this", rawNode = node)
            is KtSuperExpression -> newReference("super", rawNode = node)
            is KtArrayAccessExpression -> handleArrayAccess(node)
            is KtCollectionLiteralExpression -> handleCollectionLiteral(node)
            is KtObjectLiteralExpression -> problem(node, "object literal")
            is KtCallableReferenceExpression -> problem(node, "callable reference")
            is KtClassLiteralExpression -> problem(node, "class literal (::class)")
            // These are expressions in Kotlin but modelled as statements in the CPG.
            is KtBlockExpression,
            is KtIfExpression,
            is KtWhenExpression,
            is KtForExpression,
            is KtWhileExpression,
            is KtDoWhileExpression,
            is KtTryExpression,
            is KtReturnExpression,
            is KtThrowExpression,
            is KtBreakExpression,
            is KtContinueExpression,
            is KtLabeledExpression,
            is KtProperty,
            is KtDestructuringDeclaration -> frontend.statementHandler.handle(node)
            is KtExpression -> problem(node, node::class.simpleName ?: "KtExpression")
            else -> handleNotSupported(node, node::class.simpleName ?: "KtElement")
        }
    }

    private fun problem(node: KtElement, what: String) =
        newProblemExpression("Cannot handle $what yet", rawNode = node)

    private fun handleConstant(node: KtConstantExpression): Expression {
        val text = node.text
        return when (node.node.elementType) {
            KtNodeTypes.BOOLEAN_CONSTANT ->
                newLiteral(text == "true", primitiveType("Boolean"), rawNode = node)
            KtNodeTypes.NULL -> newLiteral(null, unknownType(), rawNode = node)
            KtNodeTypes.CHARACTER_CONSTANT ->
                newLiteral(
                    text.trim('\'').let {
                        if (it.startsWith("\\")) it else it.firstOrNull() ?: ' '
                    },
                    primitiveType("Char"),
                    rawNode = node,
                )
            KtNodeTypes.INTEGER_CONSTANT -> {
                val cleaned =
                    text.replace("_", "").removeSuffix("L").removeSuffix("u").removeSuffix("U")
                val value =
                    when {
                        cleaned.startsWith("0x") || cleaned.startsWith("0X") ->
                            cleaned.substring(2).toLongOrNull(16)
                        cleaned.startsWith("0b") || cleaned.startsWith("0B") ->
                            cleaned.substring(2).toLongOrNull(2)
                        else -> cleaned.toLongOrNull()
                    }
                val isLong = text.endsWith("L")
                if (value == null) newLiteral(text, unknownType(), rawNode = node)
                else if (isLong || value !in Int.MIN_VALUE..Int.MAX_VALUE)
                    newLiteral(value, primitiveType("Long"), rawNode = node)
                else newLiteral(value.toInt(), primitiveType("Int"), rawNode = node)
            }
            KtNodeTypes.FLOAT_CONSTANT -> {
                val cleaned = text.replace("_", "")
                if (cleaned.endsWith("f") || cleaned.endsWith("F"))
                    newLiteral(
                        cleaned.dropLast(1).toFloatOrNull(),
                        primitiveType("Float"),
                        rawNode = node,
                    )
                else newLiteral(cleaned.toDoubleOrNull(), primitiveType("Double"), rawNode = node)
            }
            else -> newLiteral(text, unknownType(), rawNode = node)
        }
    }

    private fun handleStringTemplate(node: KtStringTemplateExpression): Expression {
        val entries = node.entries
        val allLiteral =
            entries.all { it is KtLiteralStringTemplateEntry || it is KtEscapeStringTemplateEntry }
        if (allLiteral) {
            val text =
                entries.joinToString("") {
                    when (it) {
                        is KtEscapeStringTemplateEntry -> it.unescapedValue
                        else -> it.text
                    }
                }
            return newLiteral(text, primitiveType("String"), rawNode = node)
        }

        // Fold into a chain of `+` binary operators.
        var result: Expression? = null
        for (entry in entries) {
            val part: Expression =
                when (entry) {
                    is KtLiteralStringTemplateEntry ->
                        newLiteral(entry.text, primitiveType("String"), rawNode = entry)
                    is KtEscapeStringTemplateEntry ->
                        newLiteral(entry.unescapedValue, primitiveType("String"), rawNode = entry)
                    is KtSimpleNameStringTemplateEntry ->
                        entry.expression?.let { handle(it) }
                            ?: problem(entry, "empty template entry")
                    is KtBlockStringTemplateEntry ->
                        entry.expression?.let { handle(it) }
                            ?: problem(entry, "empty template entry")
                    else -> problem(entry, "string template entry")
                }
            result =
                if (result == null) part
                else
                    newBinaryOperator("+", rawNode = node).apply {
                        lhs = result!!
                        rhs = part
                    }
        }
        return result ?: newLiteral("", primitiveType("String"), rawNode = node)
    }

    private fun handleCall(node: KtCallExpression): Expression {
        val calleeExpr = node.calleeExpression
        val callee =
            when (calleeExpr) {
                is KtNameReferenceExpression ->
                    newReference(calleeExpr.getReferencedName(), rawNode = calleeExpr)
                null -> newReference("<anonymous>", rawNode = node)
                else -> handle(calleeExpr)
            }
        val call = newCall(callee, rawNode = node)
        addArguments(call, node)
        return call
    }

    private fun addArguments(call: Call, node: KtCallExpression) {
        for (argument in node.valueArguments) {
            if (argument is KtLambdaArgument) continue
            val expr = argument.getArgumentExpression() ?: continue
            call.addArgument(handle(expr), argument.getArgumentName()?.asName?.asString())
        }
        for (lambdaArg in node.lambdaArguments) {
            lambdaArg.getLambdaExpression()?.let { call.addArgument(handleLambda(it)) }
        }
    }

    private fun handleQualified(node: KtQualifiedExpression, safe: Boolean): Expression {
        val base = handle(node.receiverExpression)
        val selector = node.selectorExpression
        return when (selector) {
            is KtCallExpression -> {
                val name =
                    (selector.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
                        ?: "<anonymous>"
                val memberAccess =
                    newMemberAccess(
                        name,
                        base,
                        operatorCode = if (safe) "?." else ".",
                        rawNode = selector.calleeExpression ?: selector,
                    )
                newMemberCall(memberAccess, rawNode = node).also { addArguments(it, selector) }
            }
            is KtNameReferenceExpression ->
                newMemberAccess(
                    selector.getReferencedName(),
                    base,
                    operatorCode = if (safe) "?." else ".",
                    rawNode = node,
                )
            else ->
                selector?.let { handle(it) }
                    ?: problem(node, "qualified expression without selector")
        }
    }

    private fun handleBinary(node: KtBinaryExpression): Expression {
        val opText = node.operationReference.text
        val lhsExpr = node.left?.let { handle(it) } ?: problem(node, "missing lhs")
        val rhsExpr = node.right?.let { handle(it) } ?: problem(node, "missing rhs")
        return when (opText) {
            "=" -> newAssign("=", listOf(lhsExpr), listOf(rhsExpr), rawNode = node)
            in language.compoundAssignmentOperators ->
                newAssign(opText, listOf(lhsExpr), listOf(rhsExpr), rawNode = node)
            else ->
                newBinaryOperator(opText, rawNode = node).apply {
                    lhs = lhsExpr
                    rhs = rhsExpr
                }
        }
    }

    private fun handleBinaryWithType(node: KtBinaryExpressionWithTypeRHS): Expression {
        val op = node.operationReference.text // `as` or `as?`
        return newCast(rawNode = node).apply {
            expression = handle(node.left)
            castType = frontend.typeOf(node.right)
            if (op == "as?") additionalProblems += problem(node, "safe cast 'as?'")
        }
    }

    private fun handleIs(node: KtIsExpression): Expression {
        val op = if (node.isNegated) "!is" else "is"
        return newBinaryOperator(op, rawNode = node).apply {
            lhs = handle(node.leftHandSide)
            rhs =
                newTypeExpression(
                    frontend.typeOf(node.typeReference).name,
                    frontend.typeOf(node.typeReference),
                )
        }
    }

    private fun handleUnary(node: KtUnaryExpression, prefix: Boolean): Expression {
        val op = node.operationReference.text
        // `!!` is a Kotlin-only null assertion; keep it as a postfix unary operator (passthrough).
        val operatorCode = if (op == "!!") "!!" else op
        return newUnaryOperator(operatorCode, postfix = !prefix, prefix = prefix, rawNode = node)
            .apply {
                input = node.baseExpression?.let { handle(it) } ?: problem(node, "missing operand")
            }
    }

    private fun handleLambda(node: KtLambdaExpression): Expression {
        val lambda = newLambda(rawNode = node)
        val anonymousFunction = newFunction("", rawNode = node)
        frontend.scopeManager.enterScope(anonymousFunction)

        val functionLiteral = node.functionLiteral
        val declaredParams = functionLiteral.valueParameters
        if (declaredParams.isEmpty()) {
            // Kotlin's implicit single lambda parameter.
            val it = newParameter("it", rawNode = functionLiteral)
            it.isImplicit = true
            frontend.scopeManager.addDeclaration(it)
            anonymousFunction.parameters += it
        } else {
            for (param in declaredParams) {
                val cpgParam =
                    newParameter(
                        param.name ?: "_",
                        frontend.typeOf(param.typeReference),
                        rawNode = param,
                    )
                frontend.scopeManager.addDeclaration(cpgParam)
                anonymousFunction.parameters += cpgParam
            }
        }

        functionLiteral.bodyExpression?.let {
            anonymousFunction.body = frontend.statementHandler.handleBlock(it)
        }
        frontend.scopeManager.leaveScope(anonymousFunction)
        lambda.function = anonymousFunction
        return lambda
    }

    private fun handleArrayAccess(node: KtArrayAccessExpression): Expression {
        return newSubscription(rawNode = node).apply {
            arrayExpression =
                node.arrayExpression?.let { handle(it) }
                    ?: problem(node, "missing array expression")
            val indices = node.indexExpressions
            subscriptExpression =
                when {
                    indices.size == 1 -> handle(indices[0])
                    indices.isEmpty() -> problem(node, "empty subscript")
                    else ->
                        newInitializerList(rawNode = node).apply {
                            initializers = indices.map { handle(it) }.toMutableList()
                        }
                }
        }
    }

    private fun handleCollectionLiteral(node: KtCollectionLiteralExpression): Expression {
        return newInitializerList(rawNode = node).apply {
            initializers = node.getInnerExpressions().map { handle(it) }.toMutableList()
        }
    }
}
