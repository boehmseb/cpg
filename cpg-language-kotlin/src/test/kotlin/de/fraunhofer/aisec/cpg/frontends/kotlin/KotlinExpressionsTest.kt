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
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class KotlinExpressionsTest : de.fraunhofer.aisec.cpg.test.BaseTest() {

    private val topLevel = Path.of("src", "test", "resources", "kotlin")

    private fun analyzeExpressions() =
        de.fraunhofer.aisec.cpg.test.analyzeAndGetFirstTU(
            listOf(topLevel.resolve("expressions.kt").toFile()),
            topLevel,
            true,
        ) {
            it.registerLanguage<KotlinLanguage>()
        }

    @Test
    fun testWhenIsDesugaredToIfElse() {
        val tu = analyzeExpressions()
        val classify = tu.functions["classify"]
        assertNotNull(classify)
        val ifElse = classify.allChildren<IfElse>()
        assertTrue(ifElse.isNotEmpty(), "when should be desugared to at least one IfElse")
    }

    @Test
    fun testForEachAndCompoundAssign() {
        val tu = analyzeExpressions()
        val sumList = tu.functions["sumList"]
        assertNotNull(sumList)
        val forEach = sumList.allChildren<ForEach>().singleOrNull()
        assertNotNull(forEach)
        val compound = sumList.allChildren<Assign>().singleOrNull { it.operatorCode == "+=" }
        assertNotNull(compound, "expected a `+=` compound assignment")
    }

    @Test
    fun testElvisAndStringTemplate() {
        val tu = analyzeExpressions()
        val greet = tu.functions["greet"]
        assertNotNull(greet)
        val elvis = greet.allChildren<BinaryOperator>().singleOrNull { it.operatorCode == "?:" }
        assertNotNull(elvis, "expected an elvis `?:` operator")
        // The string template `"Hi, $effective!"` folds into a `+` chain.
        val plus = greet.allChildren<BinaryOperator>().filter { it.operatorCode == "+" }
        assertTrue(plus.isNotEmpty(), "string template should fold into `+`")
    }

    @Test
    fun testLambdaWithImplicitIt() {
        val tu = analyzeExpressions()
        val applyTwice = tu.functions["applyTwice"]
        assertNotNull(applyTwice)
        assertEquals(2, applyTwice.parameters.size)

        val run = tu.functions["run"]
        assertNotNull(run)
        val lambdas = run.allChildren<Lambda>()
        assertTrue(lambdas.isNotEmpty(), "expected lambdas in run()")
        val implicitIt =
            lambdas.any { l -> l.function?.parameters?.any { it.name.localName == "it" } == true }
        assertTrue(implicitIt, "expected a lambda with the implicit `it` parameter")
    }

    @Test
    fun testTryCatchFinally() {
        val tu = analyzeExpressions()
        val run = tu.functions["run"]
        assertNotNull(run)
        val tryStmt = run.allChildren<Try>().singleOrNull()
        assertNotNull(tryStmt)
        assertEquals(1, tryStmt.catchClauses.size)
        assertNotNull(tryStmt.finallyBlock)
    }

    @Test
    fun testMemberCall() {
        val tu = analyzeExpressions()
        val run = tu.functions["run"]
        assertNotNull(run)
        val memberCall =
            run.allChildren<MemberCall>().singleOrNull { it.name.localName == "forEach" }
        assertNotNull(memberCall, "expected `names.forEach { ... }` member call")
        assertIs<Reference>(memberCall.base)
    }
}
