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
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.Phases

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A compilation keeps the trees of all the classes it compiles until it ends, so what the entity transformations give each
 * entity adds up over the entities of a project. The injected id and version refer to the node the compiler has for
 * {@code Long}. A node of their own for each entity held the members of {@code Long} once more for every entity.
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

    private ClassNode classNode(String name) {
        ClassNode classNode = unit.AST.getClass(name)
        assert classNode != null: "${name} was not compiled"
        classNode
    }
}
