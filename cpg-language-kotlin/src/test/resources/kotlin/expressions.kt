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
package com.example

fun classify(x: Int): String {
    return when {
        x < 0 -> "negative"
        x == 0 -> "zero"
        else -> "positive"
    }
}

fun sumList(items: List<Int>): Int {
    var total = 0
    for (item in items) {
        total += item
    }
    return total
}

fun greet(name: String?): String {
    val effective = name ?: "stranger"
    return "Hi, $effective!"
}

fun applyTwice(value: Int, op: (Int) -> Int): Int {
    return op(op(value))
}

fun run() {
    val doubled = applyTwice(3) { it * 2 }
    val names = listOf("a", "b", "c")
    names.forEach { n -> println(n) }
    try {
        classify(doubled)
    } catch (e: Exception) {
        println(e)
    } finally {
        println("done")
    }
}
