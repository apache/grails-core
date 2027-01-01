/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.compiler.gorm

import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.Phases

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.GormEntityDirtyCheckable
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable

/**
 * A compilation keeps the trees of all the classes it compiles until it ends, so what the entity transformations give each
 * entity adds up over the entities of a project. The injected id and version, the injected toString, and the dirty checking
 * of an entity refer to the nodes the compiler has for {@code Long}, {@code String} and {@code DirtyCheckable}. A node of
 * their own for each entity held the members of these types once more for every entity: for the toString, once statically
 * compiled code calls a method of {@code String} on it.
 */
class GormEntitySharedClassNodesSpec extends Specification {

    private static final List<String> ENTITIES = ['Author', 'Book', 'Publisher', 'Shelf']

    @Shared
    CompilationUnit unit

    void setupSpec() {
        unit = new CompilationUnit(new CompilerConfiguration(), null, new GroovyClassLoader(getClass().classLoader))
        for (String entity in ENTITIES) {
            unit.addSource("${entity}.groovy", """
                @grails.gorm.annotation.Entity
                class ${entity} {
                    String name
                    String code

                    String getCode() { code }

                    void setCode(String code) { this.code = code }
                }
            """)
        }
        unit.addSource('Caller.groovy', """
            @groovy.transform.CompileStatic
            class Caller {
                ${ENTITIES.collect { String entity -> "static int length(${entity} entity) { entity.toString().length() }" }.join('\n')}
            }
        """)
        unit.addSource('Tracked.groovy', '''
            @grails.gorm.dirty.checking.DirtyCheck
            class Tracked {
                String name
                String code

                String getCode() { code }

                void setCode(String code) { this.code = code }
            }
        ''')
        unit.compile(Phases.CLASS_GENERATION)
    }

    @Unroll
    void 'the injected #property of #entity is a reference to the node of Long'() {
        when:
        ClassNode type = classNode(entity).getProperty(property).type

        then: 'it refers to the one node the compiler has for Long'
        type.redirect().is(ClassHelper.make(Long))

        and: 'it is a reference, so what is set on the type of the property is not set on that node'
        !type.is(ClassHelper.make(Long))

        where:
        [entity, property] << [ENTITIES, ['id', 'version']].combinations()
    }

    void 'the compilation leaves the node of Long as it was'() {
        when:
        ClassNode longNode = ClassHelper.make(Long)

        then:
        longNode.name == Long.name
        longNode.modifiers == Long.modifiers
        longNode.superClass.name == Number.name
        longNode.genericsTypes == null
        longNode.properties.empty
        !longNode.fields.any { it.name in ['id', 'version'] }
    }

    @Unroll
    void 'the toString added to #entity returns a reference to the node of String'() {
        when:
        MethodNode toString = classNode(entity).getDeclaredMethod('toString', Parameter.EMPTY_ARRAY)

        then: 'it refers to the one node the compiler has for String, also where statically compiled code calls a method of String on it'
        toString != null
        toString.returnType.redirect().is(ClassHelper.make(String))
        !toString.returnType.is(ClassHelper.make(String))

        where:
        entity << ENTITIES
    }

    @Unroll
    void 'the setters of #entity mark a property dirty with the method of the node of DirtyCheckable'() {
        when:
        List<MethodNode> written = markDirtyTargets(classNode(entity), 'setCode')
        List<MethodNode> generated = markDirtyTargets(classNode(entity), 'setName')

        then: 'the setter written in the class calls the method of the one node the compiler has for DirtyCheckable'
        written.size() == 1
        written[0].declaringClass.is(ClassHelper.make(DirtyCheckable))

        and: 'the generated setter calls the same method, or the one the trait gave the class'
        generated.size() == 1
        generated[0].declaringClass.is(ClassHelper.make(DirtyCheckable)) || generated[0].declaringClass.is(classNode(entity))

        where:
        entity << ENTITIES + ['Tracked']
    }

    @Unroll
    void 'the dirty checking trait of #entity refers to no node of DirtyCheckable of its own'() {
        when:
        ClassNode trait = classNode(entity).interfaces.find { it.name == GormEntityDirtyCheckable.name }

        then:
        trait != null
        sharedOrNone(trait.superClass)
        sharedOrNone(trait.getUnresolvedSuperClass(false))

        where:
        entity << ENTITIES
    }

    private ClassNode classNode(String name) {
        ClassNode classNode = unit.AST.getClass(name)
        assert classNode != null: "${name} was not compiled"
        classNode
    }

    private static boolean sharedOrNone(ClassNode superClass) {
        superClass == null || superClass.redirect().is(ClassHelper.make(DirtyCheckable))
    }

    private static List<MethodNode> markDirtyTargets(ClassNode classNode, String setter) {
        List<MethodNode> targets = []
        CodeVisitorSupport visitor = new CodeVisitorSupport() {
            @Override
            void visitMethodCallExpression(MethodCallExpression call) {
                if (call.methodAsString == 'markDirty' && call.methodTarget != null) {
                    targets << call.methodTarget
                }
                super.visitMethodCallExpression(call)
            }
        }
        for (MethodNode method in classNode.getMethods(setter)) {
            method.code?.visit(visitor)
        }
        targets
    }
}
