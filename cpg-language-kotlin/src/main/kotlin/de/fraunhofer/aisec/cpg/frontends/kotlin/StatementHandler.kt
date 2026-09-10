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
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.*
import org.jetbrains.kotlin.psi.*

/**
 * Handles Kotlin statement-like [KtExpression]s (blocks, control flow, local declarations). Value
 * expressions are delegated to [ExpressionHandler]. Since Kotlin has no dedicated statement
 * grammar, ownership of each PSI type is partitioned between the two handlers so there is no
 * infinite delegation.
 */
class StatementHandler(frontend: KotlinLanguageFrontend) :
    KotlinHandler<Expression, KtElement>(::ProblemExpression, frontend) {

    override fun handleNode(node: KtElement): Expression {
        return when (node) {
            is KtBlockExpression -> handleBlock(node)
            is KtIfExpression -> handleIf(node)
            is KtWhenExpression -> handleWhen(node)
            is KtForExpression -> handleFor(node)
            is KtWhileExpression -> handleWhile(node)
            is KtDoWhileExpression -> handleDoWhile(node)
            is KtTryExpression -> handleTry(node)
            is KtReturnExpression -> handleReturn(node)
            is KtBreakExpression -> newBreak(rawNode = node).apply { label = node.getLabelName() }
            is KtContinueExpression ->
                newContinue(rawNode = node).apply { label = node.getLabelName() }
            is KtThrowExpression -> handleThrow(node)
            is KtLabeledExpression -> handleLabeled(node)
            is KtProperty -> handleLocalProperty(node)
            is KtDestructuringDeclaration -> handleDestructuring(node)
            is KtExpression -> frontend.expressionHandler.handle(node)
            else -> handleNotSupported(node, node::class.simpleName ?: "KtElement")
        }
    }

    fun handleBlock(block: KtBlockExpression): Block {
        val cpgBlock = newBlock(rawNode = block)
        frontend.scopeManager.enterScope(cpgBlock)
        for (statement in block.statements) {
            cpgBlock.statements += handle(statement)
        }
        frontend.scopeManager.leaveScope(cpgBlock)
        return cpgBlock
    }

    private fun handleIf(ktIf: KtIfExpression): IfElse {
        return newIfElse(rawNode = ktIf).apply {
            ktIf.condition?.let { condition = frontend.expressionHandler.handle(it) }
            ktIf.then?.let { thenStatement = handle(it) }
            ktIf.`else`?.let { elseStatement = handle(it) }
        }
    }

    /**
     * Kotlin's `when` is desugared into a chain of [IfElse] nodes — always semantically correct,
     * regardless of whether the `when` has a subject. A later optimisation pass may narrow the
     * simple `when (x) { a -> ...; b -> ... }` form to a [Switch].
     */
    private fun handleWhen(ktWhen: KtWhenExpression): Expression {
        val subject = ktWhen.subjectExpression
        val entries = ktWhen.entries

        fun conditionFor(entry: KtWhenEntry): Expression? {
            if (entry.isElse) return null
            val parts =
                entry.conditions.map { cond ->
                    when (cond) {
                        is KtWhenConditionWithExpression -> {
                            val value =
                                frontend.expressionHandler.handle(
                                    cond.expression ?: return@map problem(cond)
                                )
                            if (subject != null)
                                newBinaryOperator("==", rawNode = cond).apply {
                                    lhs = frontend.expressionHandler.handle(subject)
                                    rhs = value
                                }
                            else value
                        }
                        is KtWhenConditionInRange -> {
                            newBinaryOperator(if (cond.isNegated) "!in" else "in", rawNode = cond)
                                .apply {
                                    lhs =
                                        if (subject != null)
                                            frontend.expressionHandler.handle(subject)
                                        else newProblemExpression("when-in without subject")
                                    rhs =
                                        cond.rangeExpression?.let {
                                            frontend.expressionHandler.handle(it)
                                        } ?: newProblemExpression("missing range")
                                }
                        }
                        is KtWhenConditionIsPattern -> {
                            newBinaryOperator(if (cond.isNegated) "!is" else "is", rawNode = cond)
                                .apply {
                                    lhs =
                                        if (subject != null)
                                            frontend.expressionHandler.handle(subject)
                                        else newProblemExpression("when-is without subject")
                                    rhs =
                                        newTypeExpression(
                                            frontend.typeOf(cond.typeReference).name,
                                            frontend.typeOf(cond.typeReference),
                                        )
                                }
                        }
                        else -> problem(cond)
                    }
                }
            return parts.reduceOrNull { acc, next ->
                newBinaryOperator("||", rawNode = entry).apply {
                    lhs = acc
                    rhs = next
                }
            }
        }

        var result: Expression? = null
        for (entry in entries.asReversed()) {
            val body = entry.expression?.let { handle(it) } ?: newBlock(rawNode = entry)
            val cond = conditionFor(entry)
            result =
                if (cond == null) {
                    body
                } else {
                    newIfElse(rawNode = entry).apply {
                        condition = cond
                        thenStatement = body
                        elseStatement = result
                    }
                }
        }
        return result ?: newBlock(rawNode = ktWhen)
    }

    private fun problem(node: KtElement) =
        newProblemExpression("Cannot handle ${node::class.simpleName}", rawNode = node)

    private fun handleFor(ktFor: KtForExpression): ForEach {
        return newForEach(rawNode = ktFor, enterScope = true) { forEach ->
            ktFor.loopParameter?.let { param ->
                val variable =
                    newVariable(
                        param.name ?: "<unnamed>",
                        frontend.typeOf(param.typeReference),
                        rawNode = param,
                    )
                frontend.scopeManager.addDeclaration(variable)
                forEach.variable =
                    newDeclarationStatement(rawNode = param).apply { singleDeclaration = variable }
            }
            ktFor.loopRange?.let { forEach.iterable = frontend.expressionHandler.handle(it) }
            ktFor.body?.let { forEach.statement = handle(it) }
        }
    }

    private fun handleWhile(ktWhile: KtWhileExpression): While {
        return newWhile(rawNode = ktWhile).apply {
            ktWhile.condition?.let { condition = frontend.expressionHandler.handle(it) }
            ktWhile.body?.let { statement = handle(it) }
        }
    }

    private fun handleDoWhile(ktDoWhile: KtDoWhileExpression): DoWhile {
        return newDoWhile(rawNode = ktDoWhile).apply {
            ktDoWhile.condition?.let { condition = frontend.expressionHandler.handle(it) }
            ktDoWhile.body?.let { statement = handle(it) }
        }
    }

    private fun handleTry(ktTry: KtTryExpression): Try {
        return newTry(rawNode = ktTry) { cpgTry ->
            cpgTry.tryBlock = handleBlock(ktTry.tryBlock)
            cpgTry.catchClauses =
                ktTry.catchClauses
                    .map { catchClause ->
                        newCatchClause(rawNode = catchClause, enterScope = true) { cc ->
                            catchClause.catchParameter?.let { p ->
                                val variable =
                                    newVariable(
                                        p.name ?: "e",
                                        frontend.typeOf(p.typeReference),
                                        rawNode = p,
                                    )
                                frontend.scopeManager.addDeclaration(variable)
                                cc.parameter = variable
                            }
                            catchClause.catchBody?.let { cc.body = handle(it) as? Block }
                        }
                    }
                    .toMutableList()
            ktTry.finallyBlock?.finalExpression?.let { cpgTry.finallyBlock = handleBlock(it) }
        }
    }

    private fun handleReturn(ktReturn: KtReturnExpression): Return {
        // Kotlin's `return@label` target is not modelled on the Return node itself.
        return newReturn(rawNode = ktReturn).apply {
            ktReturn.returnedExpression?.let { returnValue = frontend.expressionHandler.handle(it) }
        }
    }

    private fun handleThrow(ktThrow: KtThrowExpression): Throw {
        return newThrow(rawNode = ktThrow).apply {
            ktThrow.thrownExpression?.let { exception = frontend.expressionHandler.handle(it) }
        }
    }

    private fun handleLabeled(ktLabeled: KtLabeledExpression): Label {
        return newLabel(rawNode = ktLabeled).apply {
            label = ktLabeled.getLabelName()
            ktLabeled.baseExpression?.let { subStatement = handle(it) }
        }
    }

    private fun handleLocalProperty(ktProperty: KtProperty): DeclarationStatement {
        return newDeclarationStatement(rawNode = ktProperty).apply {
            val variable: Variable =
                newVariable(
                    ktProperty.name ?: "<unnamed>",
                    frontend.typeOf(ktProperty.typeReference),
                    rawNode = ktProperty,
                )
            ktProperty.initializer?.let {
                variable.initializer = frontend.expressionHandler.handle(it)
            }
            frontend.scopeManager.addDeclaration(variable)
            singleDeclaration = variable
        }
    }

    private fun handleDestructuring(node: KtDestructuringDeclaration): DeclarationStatement {
        // TODO(M4): model `componentN()` initializers. For now each name becomes a plain variable.
        return newDeclarationStatement(rawNode = node).apply {
            for (entry in node.entries) {
                val variable =
                    newVariable(
                        entry.name ?: "_",
                        frontend.typeOf(entry.typeReference),
                        rawNode = entry,
                    )
                frontend.scopeManager.addDeclaration(variable)
                declarations += variable
            }
        }
    }
}
