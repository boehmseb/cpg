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

import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtModifierListOwner

/**
 * Returns the source-level modifier keywords (`private`, `open`, `data`, `sealed`, `operator`,
 * `infix`, `suspend`, `const`, ...) present on this declaration as plain strings. The set is kept
 * losslessly on `Declaration.modifiers`; [KotlinLanguage.applyModifiers] projects the relevant ones
 * onto the canonical CPG semantics.
 */
fun KtModifierListOwner.cpgModifiers(): MutableSet<String> {
    val result = linkedSetOf<String>()
    for (keyword in KtTokens.MODIFIER_KEYWORDS_ARRAY) {
        if (hasModifier(keyword)) {
            result.add(keyword.value)
        }
    }
    for (annotation in
        (this as? org.jetbrains.kotlin.psi.KtAnnotated)?.annotationEntries.orEmpty()) {
        annotation.shortName?.asString()?.let { result.add("@$it") }
    }
    return result
}
