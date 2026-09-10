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
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.types.FunctionType.Companion.computeType
import org.jetbrains.kotlin.psi.KtAnonymousInitializer
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyAccessor
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeParameter

class DeclarationHandler(frontend: KotlinLanguageFrontend) :
    KotlinHandler<Declaration, KtDeclaration>(::ProblemDeclaration, frontend) {

    override fun handleNode(node: KtDeclaration): Declaration {
        return when (node) {
            is KtEnumEntry -> handleEnumEntry(node)
            is KtClass -> handleClass(node)
            is KtObjectDeclaration -> handleObject(node)
            is KtNamedFunction -> handleFunction(node)
            is KtSecondaryConstructor -> handleSecondaryConstructor(node)
            is KtProperty -> handleProperty(node)
            is KtParameter -> handleParameter(node)
            is KtTypeAlias -> handleTypeAlias(node)
            is KtTypeParameter -> newTypeParameter(node.name ?: "", rawNode = node)
            else -> handleNotSupported(node, node::class.simpleName ?: "KtDeclaration")
        }
    }

    private fun handleClass(ktClass: KtClass): Declaration {
        if (ktClass.isEnum()) {
            return handleEnum(ktClass)
        }
        val kind = if (ktClass.isInterface()) "interface" else "class"
        val record = newRecord(ktClass.fqNameOrLocalName(), kind, rawNode = ktClass)
        record.modifiers += ktClass.cpgModifiers()
        language.applyModifiers(record, frontend.scopeManager.currentScope)

        frontend.scopeManager.enterScope(record)
        handleSuperTypes(ktClass, record)
        ktClass.primaryConstructor?.let { handlePrimaryConstructor(it, record) }
            ?: run {
                // A class without an explicit primary constructor still has primary-constructor
                // parameters iff it declares none; nothing to do here.
            }
        handleClassBody(ktClass, record)
        frontend.scopeManager.leaveScope(record)
        return record
    }

    private fun handleObject(ktObject: KtObjectDeclaration): Declaration {
        val name =
            ktObject.fqName?.asString()
                ?: ktObject.name
                ?: if (ktObject.isCompanion()) "Companion" else "<anonymous>"
        val record = newRecord(name, "class", rawNode = ktObject)
        record.modifiers += ktObject.cpgModifiers()
        if (ktObject.isCompanion()) record.modifiers += "companion"
        language.applyModifiers(record, frontend.scopeManager.currentScope)

        frontend.scopeManager.enterScope(record)
        handleSuperTypes(ktObject, record)
        handleClassBody(ktObject, record)
        frontend.scopeManager.leaveScope(record)
        return record
    }

    private fun handleEnum(ktClass: KtClass): Declaration {
        val enum = newEnumeration(ktClass.fqNameOrLocalName(), rawNode = ktClass)
        enum.modifiers += ktClass.cpgModifiers()
        language.applyModifiers(enum, frontend.scopeManager.currentScope)

        frontend.scopeManager.enterScope(enum)
        for (entry in ktClass.declarations.filterIsInstance<KtEnumEntry>()) {
            val constant = handleEnumEntry(entry)
            frontend.scopeManager.addDeclaration(constant)
            enum.entries += constant as EnumConstant
        }
        for (member in ktClass.declarations.filterNot { it is KtEnumEntry }) {
            handleClassMember(member, enum)
        }
        frontend.scopeManager.leaveScope(enum)
        return enum
    }

    private fun handleEnumEntry(entry: KtEnumEntry): Declaration {
        return newEnumConstant(entry.name ?: "<unnamed>", rawNode = entry)
    }

    private fun handleSuperTypes(ktClass: KtClassOrObject, record: Record) {
        for (superTypeEntry in ktClass.superTypeListEntries) {
            val typeRef = superTypeEntry.typeReference ?: continue
            record.superClasses += frontend.typeOf(typeRef)
        }
    }

    private fun handleClassBody(ktClass: KtClassOrObject, record: Record) {
        for (member in ktClass.declarations) {
            handleClassMember(member, record)
        }
    }

    private fun handleClassMember(member: KtDeclaration, record: Record) {
        when (member) {
            is KtAnonymousInitializer -> {
                // `init { ... }` — model its body as static statements on the record.
                val block = frontend.statementHandler.handle(member.body ?: return)
                if (block is Block) record.statements += block.statements
                else record.statements += block
            }
            is KtEnumEntry -> {
                /* handled in handleEnum */
            }
            else -> {
                val decl = handle(member)
                frontend.scopeManager.addDeclaration(decl)
                record.addDeclaration(decl)
            }
        }
    }

    private fun handlePrimaryConstructor(
        ktConstructor: org.jetbrains.kotlin.psi.KtPrimaryConstructor,
        record: Record,
    ) {
        val ctor = newConstructor(record.name, record, rawNode = ktConstructor)
        frontend.scopeManager.enterScope(ctor)
        for (parameter in ktConstructor.valueParameters) {
            val param = handleParameter(parameter) as Parameter
            frontend.scopeManager.addDeclaration(param)
            ctor.parameters += param

            // A `val`/`var` parameter also declares a property on the record.
            if (parameter.hasValOrVar()) {
                val field =
                    newField(
                        parameter.name ?: "<unnamed>",
                        frontend.typeOf(parameter.typeReference),
                        rawNode = parameter,
                    )
                frontend.scopeManager.addDeclaration(field)
                record.addDeclaration(field)
            }
        }
        ctor.type = record.toType()
        frontend.scopeManager.leaveScope(ctor)
        frontend.scopeManager.addDeclaration(ctor)
        record.addDeclaration(ctor)
    }

    private fun handleSecondaryConstructor(ktConstructor: KtSecondaryConstructor): Declaration {
        val record = frontend.scopeManager.currentRecord
        val ctor = newConstructor(record?.name, record, rawNode = ktConstructor)
        ctor.modifiers += ktConstructor.cpgModifiers()
        language.applyModifiers(ctor, frontend.scopeManager.currentScope)
        frontend.scopeManager.enterScope(ctor)
        for (parameter in ktConstructor.valueParameters) {
            val param = handleParameter(parameter) as Parameter
            frontend.scopeManager.addDeclaration(param)
            ctor.parameters += param
        }
        ktConstructor.bodyExpression?.let { ctor.body = frontend.statementHandler.handle(it) }
        frontend.scopeManager.leaveScope(ctor)
        return ctor
    }

    private fun handleFunction(ktFunction: KtNamedFunction): Declaration {
        val record = frontend.scopeManager.currentRecord
        val isMember = record != null && ktFunction.receiverTypeReference == null
        val func: Function =
            if (isMember) {
                newMethod(
                    ktFunction.name ?: "<anonymous>",
                    recordDeclaration = record,
                    rawNode = ktFunction,
                )
            } else {
                newFunction(ktFunction.name ?: "<anonymous>", rawNode = ktFunction)
            }
        func.modifiers += ktFunction.cpgModifiers()
        if (ktFunction.receiverTypeReference != null) func.modifiers += "extension"
        language.applyModifiers(func, frontend.scopeManager.currentScope)

        frontend.scopeManager.enterScope(func)

        // An extension function gets an explicit receiver variable typed as the receiver type.
        ktFunction.receiverTypeReference?.let { receiverRef ->
            val receiver = newVariable("this", frontend.typeOf(receiverRef), rawNode = receiverRef)
            frontend.scopeManager.addDeclaration(receiver)
            (func as? de.fraunhofer.aisec.cpg.graph.declarations.Method)?.receiver = receiver
        }

        for (parameter in ktFunction.valueParameters) {
            val param = handleParameter(parameter) as Parameter
            frontend.scopeManager.addDeclaration(param)
            func.parameters += param
        }

        func.returnTypes = listOf(frontend.typeOf(ktFunction.typeReference))
        func.type = computeType(func)

        val bodyBlock = ktFunction.bodyBlockExpression
        val bodyExpr = ktFunction.bodyExpression
        if (bodyBlock != null) {
            func.body = frontend.statementHandler.handle(bodyBlock)
        } else if (bodyExpr != null) {
            // Single-expression function `fun f() = expr` — wrap in a block with an implicit
            // return.
            val block = newBlock(rawNode = ktFunction)
            val ret = newReturn(rawNode = bodyExpr)
            ret.returnValue = frontend.expressionHandler.handle(bodyExpr)
            ret.isImplicit = true
            block.statements += ret
            block.isImplicit = true
            func.body = block
        }

        frontend.scopeManager.leaveScope(func)
        return func
    }

    private fun handleProperty(ktProperty: KtProperty): Declaration {
        val record = frontend.scopeManager.currentRecord
        return if (record != null && !ktProperty.isLocal) {
            val field =
                newField(
                    ktProperty.name ?: "<unnamed>",
                    frontend.typeOf(ktProperty.typeReference),
                    modifiers = ktProperty.cpgModifiers(),
                    rawNode = ktProperty,
                )
            language.applyModifiers(field, frontend.scopeManager.currentScope)
            ktProperty.initializer?.let {
                field.initializer = frontend.expressionHandler.handle(it)
            }
            handleAccessors(ktProperty, field)
            field
        } else {
            val variable =
                newVariable(
                    ktProperty.name ?: "<unnamed>",
                    frontend.typeOf(ktProperty.typeReference),
                    rawNode = ktProperty,
                )
            ktProperty.initializer?.let {
                variable.initializer = frontend.expressionHandler.handle(it)
            }
            variable
        }
    }

    private fun handleAccessors(ktProperty: KtProperty, field: Field) {
        val record = frontend.scopeManager.currentRecord ?: return
        for (accessor in listOfNotNull(ktProperty.getter, ktProperty.setter)) {
            val body = accessor.bodyBlockExpression ?: accessor.bodyExpression ?: continue
            val name =
                if (accessor.isGetter)
                    "get${field.name.localName.replaceFirstChar { it.uppercase() }}"
                else "set${field.name.localName.replaceFirstChar { it.uppercase() }}"
            val method = newMethod(name, recordDeclaration = record, rawNode = accessor)
            frontend.scopeManager.enterScope(method)
            if (accessor.isSetter) {
                accessor.parameter?.let {
                    val param = handleParameter(it) as Parameter
                    frontend.scopeManager.addDeclaration(param)
                    method.parameters += param
                }
            }
            method.body =
                if (accessor.hasBlockBody()) frontend.statementHandler.handle(body)
                else {
                    val block = newBlock(rawNode = accessor).apply { isImplicit = true }
                    val ret = newReturn(rawNode = body)
                    ret.returnValue = frontend.expressionHandler.handle(body)
                    ret.isImplicit = true
                    block.statements += ret
                    block
                }
            method.type = computeType(method)
            frontend.scopeManager.leaveScope(method)
            frontend.scopeManager.addDeclaration(method)
            record.addDeclaration(method)
        }
    }

    private fun handleParameter(ktParameter: KtParameter): Declaration {
        val param =
            newParameter(
                ktParameter.name ?: "<unnamed>",
                frontend.typeOf(ktParameter.typeReference),
                ktParameter.isVarArg,
                rawNode = ktParameter,
            )
        ktParameter.defaultValue?.let { param.default = frontend.expressionHandler.handle(it) }
        return param
    }

    private fun handleTypeAlias(ktTypeAlias: KtTypeAlias): Declaration {
        val target = frontend.typeOf(ktTypeAlias.getTypeReference())
        val alias = objectType(ktTypeAlias.name ?: "<unnamed>")
        return newTypedef(target, alias, rawNode = ktTypeAlias)
    }

    private fun KtClassOrObject.fqNameOrLocalName(): String =
        fqName?.asString() ?: name ?: "<anonymous>"

    private val KtPropertyAccessor.isSetter: Boolean
        get() = !isGetter
}
