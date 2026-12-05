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

package org.grails.datastore.mapping.reflect

import java.lang.reflect.Modifier

import groovy.transform.Trait
import groovyjarjarasm.asm.Opcodes
import org.codehaus.groovy.ast.AnnotationNode
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.InnerClassNode
import org.codehaus.groovy.ast.MethodNode
import org.codehaus.groovy.ast.ModuleNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.ast.builder.AstBuilder
import org.codehaus.groovy.control.CompilePhase
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.ErrorCollector
import org.codehaus.groovy.control.SourceUnit
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Created by graemerocher on 19/04/2017.
 */
class AstUtilsSpec extends Specification {

    private static final String GORM_ENTITY = 'org.grails.datastore.gorm.GormEntity'

    void 'domain parent selection skips plain superclasses'() {
        given:
        def plain = new ClassNode('SharedDetails', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE)
        def root = new ClassNode('RootEntity', Modifier.PUBLIC, plain)
        root.addAnnotation(new AnnotationNode(ClassHelper.make(annotationName)))
        def intermediate = new ClassNode('PlainIntermediate', Modifier.PUBLIC, root)
        def child = new ClassNode('ChildEntity', Modifier.PUBLIC, intermediate)

        expect:
        AstUtils.getFurthestUnresolvedDomainParent(child).is(root)
        AstUtils.getFurthestUnresolvedDomainParent(root).is(root)
        AstUtils.getFurthestUnresolvedParent(child).is(plain)

        where:
        annotationName << [
            'grails.persistence.Entity',
            'grails.gorm.annotation.Entity',
            'jakarta.persistence.Entity'
        ]
    }

    void 'domain parent selection crosses a plain intermediate in either declaration order'() {
        given:
        def nodes = new AstBuilder().buildFromString(CompilePhase.CONVERSION, false, declarations)
        def root = nodes.find { it instanceof ClassNode && it.name == 'Animal' }
        def intermediate = nodes.find { it instanceof ClassNode && it.name == 'Mammal' }
        def child = nodes.find { it instanceof ClassNode && it.name == 'Dog' }
        intermediate.superClass = root
        child.superClass = intermediate

        expect:
        AstUtils.getFurthestUnresolvedDomainParent(child).is(root)
        AstUtils.getFurthestUnresolvedDomainParent(root).is(root)

        where:
        declarations << [
            '@grails.persistence.Entity abstract class Animal { }; abstract class Mammal extends Animal { }; @grails.persistence.Entity class Dog extends Mammal { }',
            '@grails.persistence.Entity class Dog extends Mammal { }; abstract class Mammal extends Animal { }; @grails.persistence.Entity abstract class Animal { }'
        ]
    }

    void 'domain parent selection does not reuse classification of same-named classes'() {
        given:
        def firstParent = new ClassNode('RecompiledParent', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE)
        def secondParent = new ClassNode('RecompiledParent', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE)
        def domainParent = domainFirst ? firstParent : secondParent
        domainParent.addAnnotation(new AnnotationNode(ClassHelper.make('grails.persistence.Entity')))
        def firstChild = new ClassNode('FirstChild', Modifier.PUBLIC, firstParent)
        def secondChild = new ClassNode('SecondChild', Modifier.PUBLIC, secondParent)

        expect:
        AstUtils.getFurthestUnresolvedDomainParent(firstChild).is(domainFirst ? firstParent : firstChild)
        AstUtils.getFurthestUnresolvedDomainParent(secondChild).is(domainFirst ? secondChild : secondParent)

        where:
        domainFirst << [false, true]
    }

    void 'domain parent selection does not modify a resolved superclass'() {
        given:
        def child = new ClassNode('ChildEntity', Modifier.PUBLIC, ClassHelper.make(Object))

        expect:
        AstUtils.getFurthestUnresolvedDomainParent(child).is(child)
    }

    void 'the domain class verdict belongs to the node, so same-named nodes of different compilations do not share it'() {
        given: 'two classes of one name, as two tests that compile a fixture from a string produce, one a domain class'
        ClassNode domain = new ClassNode('Book', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE)
        domain.addInterface(ClassHelper.make('org.grails.datastore.gorm.GormEntity'))
        ClassNode plain = new ClassNode('Book', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE)

        expect:
        domain == plain
        AstUtils.isDomainClass(domain)
        !AstUtils.isDomainClass(plain)
        AstUtils.isDomainClass(domain)
        !AstUtils.isDomainClass(plain)
        !AstUtils.isDomainClass(null)
    }

    void "test implements interface"() {
        given:
        ClassNode node = ClassHelper.make("Test")
        def itfc = ClassHelper.make("ITest")
        node.addInterface(itfc)

        expect:
        AstUtils.implementsInterface(node, itfc)
        AstUtils.implementsInterface(node, itfc.name)
        !AstUtils.implementsInterface(node, "Another")
    }

    void "findInterface finds an interface listed after one with super-interfaces of its own"() {
        given:
        ClassNode base = anInterface('Base')
        ClassNode target = anInterface('grails.gorm.rx.RxEntity')
        ClassNode entity = new ClassNode('Book', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE,
                [anInterface('WithSuper', base), target] as ClassNode[], null)
        ClassNode mixed = new ClassNode('Author', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE,
                [anInterface('Mixed', anInterface('Deep', base), target)] as ClassNode[], null)

        expect:
        AstUtils.findInterface(entity, target.name).is(target)
        AstUtils.findInterface(mixed, target.name).is(target)
        AstUtils.findInterface(entity, 'Another') == null
    }

    private static ClassNode anInterface(String name, ClassNode... superInterfaces) {
        new ClassNode(name, Modifier.PUBLIC | Modifier.INTERFACE | Modifier.ABSTRACT, ClassHelper.OBJECT_TYPE,
                superInterfaces, null)
    }

    void "copyAnnotations copies an annotation the target doesn't already carry"() {
        given:
        def from = newMethodNode()
        def to = newMethodNode()
        def annotationType = ClassHelper.make("grails.gorm.transactions.NotTransactional")
        from.addAnnotation(new AnnotationNode(annotationType))

        when:
        AstUtils.copyAnnotations(from, to)

        then:
        to.getAnnotations(annotationType).size() == 1
    }

    void "copyAnnotations copies repeatable annotations by default"() {
        given: "a source carrying the same annotation type twice, as a repeatable annotation legitimately does"
        def from = newMethodNode()
        def to = newMethodNode()
        def annotationType = ClassHelper.make("jakarta.validation.constraints.Pattern")
        from.addAnnotation(new AnnotationNode(annotationType))
        from.addAnnotation(new AnnotationNode(annotationType))

        when:
        AstUtils.copyAnnotations(from, to)

        then: "both are copied - the default must not silently drop all but the first"
        to.getAnnotations(annotationType).size() == 2
    }

    void "copyAnnotations with skipExisting does not add a type the target already carries"() {
        given: "a target that a caller has already annotated directly, e.g. to avoid double-adding @NotTransactional/@ReadOnly"
        def from = newMethodNode()
        def to = newMethodNode()
        def annotationType = ClassHelper.make("grails.gorm.transactions.NotTransactional")
        from.addAnnotation(new AnnotationNode(annotationType))
        to.addAnnotation(new AnnotationNode(annotationType))

        when:
        AstUtils.copyAnnotations(from, to, null, null, true)

        then: "the target keeps its own single instance rather than gaining a duplicate, which Groovy's compiler rejects"
        to.getAnnotations(annotationType).size() == 1
    }

    void "copyAnnotations without skipExisting keeps the pre-existing annotation and the copy"() {
        given:
        def from = newMethodNode()
        def to = newMethodNode()
        def annotationType = ClassHelper.make("grails.gorm.transactions.NotTransactional")
        from.addAnnotation(new AnnotationNode(annotationType))
        to.addAnnotation(new AnnotationNode(annotationType))

        when:
        AstUtils.copyAnnotations(from, to)

        then: "the default is unchanged from the general-purpose contract - callers opt in to deduplication"
        to.getAnnotations(annotationType).size() == 2
    }

    private static MethodNode newMethodNode() {
        new MethodNode("test", 0, ClassHelper.VOID_TYPE, Parameter.EMPTY_ARRAY, ClassNode.EMPTY_ARRAY, null)
    }

    @Unroll
    void '#kind declared under grails-app/domain that #declaration is a domain class: #domainClass'() {
        given: 'a class node whose source is under grails-app/domain'
        ClassNode classNode = declaredUnderDomainDirectory(kind)

        and: 'what the class itself declares'
        if (marker == GORM_ENTITY) {
            classNode.addInterface(ClassHelper.make(GORM_ENTITY))
        } else if (marker != null) {
            classNode.addAnnotation(new AnnotationNode(ClassHelper.make(marker)))
        }

        expect: 'only a class the entity transformation turns into an entity is one by its location alone'
        AstUtils.isDomainClassUncached(classNode) == domainClass

        and: 'a property type that refers to the class gets the same verdict'
        AstUtils.isDomainClassUncached(referenceTo(classNode)) == domainClass

        where:
        kind             | marker                          || domainClass
        'a class'        | null                            || true
        'an enum'        | null                            || false
        'an interface'   | null                            || false
        'a trait'        | null                            || false
        'a nested class' | null                            || false
        'a nested class' | GORM_ENTITY                     || true
        'a nested class' | 'jakarta.persistence.Entity'    || true
        'a nested class' | 'grails.gorm.annotation.Entity' || true
        'an interface'   | GORM_ENTITY                     || true
        'a trait'        | GORM_ENTITY                     || true

        declaration = marker == null ? 'declares nothing else' : marker == GORM_ENTITY ? 'implements GormEntity' : "is annotated with @${marker}"
    }

    private static ClassNode declaredUnderDomainDirectory(String kind) {
        CompilerConfiguration configuration = new CompilerConfiguration()
        SourceUnit sourceUnit = new SourceUnit('/app/grails-app/domain/Book.groovy', '', configuration, null, new ErrorCollector(configuration))
        ClassNode book = new ClassNode('Book', Modifier.PUBLIC, ClassHelper.OBJECT_TYPE)
        ClassNode classNode = book
        switch (kind) {
            case 'an enum':
                classNode = new ClassNode('Status', Modifier.PUBLIC | Opcodes.ACC_ENUM, ClassHelper.make(Enum))
                break
            case 'an interface':
                classNode = new ClassNode('Named', Modifier.PUBLIC | Modifier.ABSTRACT | Opcodes.ACC_INTERFACE, ClassHelper.OBJECT_TYPE)
                break
            case 'a trait':
                classNode = new ClassNode('Titled', Modifier.PUBLIC | Modifier.ABSTRACT | Opcodes.ACC_INTERFACE, ClassHelper.OBJECT_TYPE)
                classNode.addAnnotation(new AnnotationNode(ClassHelper.make(Trait)))
                break
            case 'a nested class':
                classNode = new InnerClassNode(book, 'Book$Detail', Modifier.PUBLIC | Modifier.STATIC, ClassHelper.OBJECT_TYPE)
                break
        }
        classNode.module = new ModuleNode(sourceUnit)
        classNode
    }

    private static ClassNode referenceTo(ClassNode classNode) {
        ClassNode reference = ClassHelper.makeWithoutCaching(classNode.name)
        reference.redirect = classNode
        reference
    }
}
