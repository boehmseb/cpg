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
@file:OptIn(
    org.jetbrains.kotlin.config.CompilerConfiguration.Internals::class,
    org.jetbrains.kotlin.config.MessageCollectorAccess::class,
    org.jetbrains.kotlin.CoreEnvironmentDeprecation::class,
    org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi::class,
)

package de.fraunhofer.aisec.cpg.frontends.kotlin

import org.jetbrains.kotlin.cli.common.environment.setIdeaIoUseFallback
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.extensionsStorage
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.com.intellij.openapi.Disposable
import org.jetbrains.kotlin.com.intellij.openapi.project.Project
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.slf4j.LoggerFactory

/**
 * A process-wide, lazily initialized environment that turns Kotlin source text into a [KtFile] PSI
 * tree using `kotlin-compiler-embeddable`. Only the parser (lexer + PSI builder) is used; no
 * semantic analysis / resolution is performed. All type, symbol and call resolution is left to the
 * regular CPG passes.
 *
 * ## Why a singleton
 *
 * [KotlinCoreEnvironment.createForProduction] registers application-level IntelliJ extension points
 * under a global lock and must be called at most once per class loader; a second call throws.
 * Therefore the environment (and its root [Disposable]) lives for the whole JVM and is never
 * disposed explicitly (mirroring `JepSingleton` in the Python frontend).
 *
 * ## Import hazard
 *
 * `kotlin-compiler-embeddable` shades the whole IntelliJ platform: `com.intellij.*` becomes
 * `org.jetbrains.kotlin.com.intellij.*`. The `org.jetbrains.kotlin.psi.*` classes ([KtFile] etc.)
 * are *not* shaded, but [Project], [Disposer], `PsiFileFactory`, `LightVirtualFile`, ... are.
 * Always import those from the `org.jetbrains.kotlin.com.intellij` package, never the plain
 * `com.intellij` one (an IDE may offer the latter from another module's classpath and it will fail
 * at runtime).
 */
object KotlinParserEnvironment {
    private val log = LoggerFactory.getLogger(KotlinParserEnvironment::class.java)

    /** Kept for the lifetime of the JVM; the environment is never disposed explicitly. */
    private val rootDisposable: Disposable = Disposer.newDisposable("cpg-kotlin-frontend")

    private val environment: KotlinCoreEnvironment by lazy {
        // Avoids IntelliJ VFS issues on some platforms (notably Windows) during PSI construction.
        setIdeaIoUseFallback()

        val configuration =
            CompilerConfiguration().apply {
                put(CommonConfigurationKeys.MODULE_NAME, "cpg-kotlin")
                put(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.NONE)
                // Required since Kotlin 2.4: the PSI setup queries compiler extensions from here.
                extensionsStorage = CompilerPluginRegistrar.ExtensionStorage()
            }

        KotlinCoreEnvironment.createForProduction(
            rootDisposable,
            configuration,
            EnvironmentConfigFiles.JVM_CONFIG_FILES,
        )
    }

    /** The shared IntelliJ [Project] backing all PSI trees produced by this environment. */
    val project: Project
        get() = environment.project

    /**
     * Parses [code] into a [KtFile]. [fileName] is only used as the PSI file's name (it should end
     * in `.kt`). Parsing is forgiving: syntactically broken input still yields a (partial) tree
     * with `PsiErrorElement`s rather than throwing.
     *
     * Synchronized because the underlying [Project] / `PsiManager` is shared and PSI construction
     * on it is not guaranteed to be thread-safe (see `@SupportsParallelParsing(false)` on the
     * frontend).
     */
    @Synchronized
    fun parse(fileName: String, code: String): KtFile {
        return KtPsiFactory(project, markGenerated = false).createFile(fileName, code)
    }
}
