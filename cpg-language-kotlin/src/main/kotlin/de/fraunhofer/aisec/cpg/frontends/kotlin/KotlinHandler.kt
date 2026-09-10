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

import de.fraunhofer.aisec.cpg.frontends.Handler
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.ProblemNode
import de.fraunhofer.aisec.cpg.helpers.Util
import java.util.function.Supplier
import org.jetbrains.kotlin.com.intellij.psi.PsiElement

/**
 * Common base for the Kotlin frontend's handlers ([DeclarationHandler], [StatementHandler],
 * [ExpressionHandler]). Unlike the reflection-map dispatch of the core [Handler], the concrete
 * handlers dispatch via a Kotlin `when` over PSI element types in [handleNode] (same approach as
 * the Go and Rust frontends).
 */
abstract class KotlinHandler<ResultNode : Node, HandlerNode : PsiElement>(
    configConstructor: Supplier<ResultNode>,
    frontend: KotlinLanguageFrontend,
) : Handler<ResultNode, HandlerNode, KotlinLanguageFrontend>(configConstructor, frontend) {

    override fun handle(ctx: HandlerNode): ResultNode {
        val node = handleNode(ctx)
        frontend.setComment(node, ctx)
        frontend.process(ctx, node)
        lastNode = node
        return node
    }

    abstract fun handleNode(node: HandlerNode): ResultNode

    /** Produces a [ProblemNode] for an unsupported PSI element and logs it with a file location. */
    protected fun handleNotSupported(node: HandlerNode, name: String): ResultNode {
        Util.errorWithFileLocation(
            frontend,
            node,
            log,
            "Parsing of type $name is not supported (yet)",
        )
        val cpgNode = configConstructor.get()
        if (cpgNode is ProblemNode) {
            cpgNode.problem = "Parsing of type $name is not supported (yet)"
        }
        return cpgNode
    }
}
