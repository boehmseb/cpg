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
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.expressions.BinaryOperator
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.test.BaseTest
import de.fraunhofer.aisec.cpg.test.analyze
import de.fraunhofer.aisec.cpg.test.analyzeAndGetFirstTU
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class KotlinLanguageFrontendTest : BaseTest() {

    private val topLevel = Path.of("src", "test", "resources", "kotlin")

    @Test
    fun testDeclarations() {
        val file = topLevel.resolve("declarations.kt").toFile()
        val tu =
            analyzeAndGetFirstTU(listOf(file), topLevel, true) {
                it.registerLanguage<KotlinLanguage>()
            }
        assertNotNull(tu)

        val greeter = tu.records["com.example.Greeter"]
        assertNotNull(greeter, "expected record com.example.Greeter")
        assertEquals("class", greeter.kind)

        val greet = greeter.methods["greet"]
        assertNotNull(greet, "expected method greet")

        val body = greet.body
        assertIs<Block>(body)

        val msg = greet.variables["msg"]
        assertNotNull(msg, "expected local variable msg")
        val concat = msg.initializer
        assertIs<BinaryOperator>(concat)
        assertEquals("+", concat.operatorCode)

        val main = tu.functions["main"]
        assertNotNull(main, "expected top-level function main")

        // A top-level `const val`.
        val greetingProp = tu.variables["greeting"]
        assertNotNull(greetingProp, "expected top-level property greeting")
    }

    @Test
    fun testPreciseLocations() {
        val file = topLevel.resolve("declarations.kt").toFile()
        val content = file.readText()
        val lineStarts = mutableListOf(0)
        content.forEachIndexed { i, c -> if (c == '\n') lineStarts += i + 1 }
        fun offsetOf(line: Int, column: Int) = lineStarts.getOrNull(line - 1)?.plus(column - 1)

        val result =
            analyze(listOf(file), topLevel, false) { it.registerLanguage<KotlinLanguage>() }

        // The `greeting + name` initializer of `msg` sits on the `val msg = ...` line.
        val concat =
            result.nodes.filterIsInstance<BinaryOperator>().singleOrNull { it.operatorCode == "+" }
        assertNotNull(concat)
        val region = concat.location?.region
        assertNotNull(region)
        assertEquals(
            "greeting + name",
            content.substring(
                offsetOf(region.startLine, region.startColumn)!!,
                offsetOf(region.endLine, region.endColumn)!!,
            ),
        )

        // Every node that interned its code must match an independently computed file substring.
        val interned = result.nodes.filter { it.isCodeInterned }
        assertTrue(interned.isNotEmpty(), "expected at least one interned-code node")
        for (node in interned) {
            val r = node.location?.region ?: continue
            val start = offsetOf(r.startLine, r.startColumn) ?: continue
            val end = offsetOf(r.endLine, r.endColumn) ?: continue
            assertEquals(content.substring(start, end), node.code, "mismatch for $node")
        }
    }

    @Test
    fun testControlFlowAndCall() {
        val file = topLevel.resolve("declarations.kt").toFile()
        val tu =
            analyzeAndGetFirstTU(listOf(file), topLevel, true) {
                it.registerLanguage<KotlinLanguage>()
            }
        val main = tu.functions["main"]
        assertNotNull(main)
        val call = main.calls.firstOrNull()
        assertNotNull(call, "expected a call in main")
        assertIs<Call>(call)

        val greet = (tu.records["com.example.Greeter"] as Record).methods["greet"]
        assertNotNull(greet)
        // The EOG and DFG passes ran.
        assertTrue(greet.nextEOG.isNotEmpty() || greet.prevEOG.isNotEmpty())
    }
}
