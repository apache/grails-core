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
package org.grails.compiler.injection

import grails.persistence.Entity
import groovy.transform.CompileStatic
import groovy.transform.Generated
import groovy.transform.ToString
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.ast.Parameter
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.codehaus.groovy.control.Phases
import spock.lang.Specification
import spock.lang.Unroll

/**
 * @author James Kleeh
 */
class DefaultDomainClassInjectorSpec extends Specification {

    @Unroll
    void 'statically compiled #statements gives #expected for the injected id and version as for a declared Long id and version'() {
        when: 'the statements are run on a domain class that declares no id and version and on one that declares them as Long'
        Object injected = IdAndVersionChart.results(new InjectedIdAndVersion(id: 5000000000L, version: 3000000000L))[statements]
        Object declared = IdAndVersionChart.results(new DeclaredIdAndVersion(id: 5000000000L, version: 3000000000L))[statements]

        then: 'both give the value and the type of the declared Long id and version'
        declared == expected
        declared.getClass() == expected.getClass()
        injected == expected
        injected.getClass() == expected.getClass()

        where: 'the injected id and version gave an int cut from the value for the first five rows, and chose pick(Number) for the sixth'
        statements                              | expected
        'def result = book.id + 1; result'      | 5000000001L
        'def result = 1 + book.id; result'      | 5000000001L
        'def result = book.id * 2; result'      | 10000000000L
        'def result = book.version + 1; result' | 3000000001L
        'def result = book.version * 2; result' | 6000000000L
        'pick(book.id + 1)'                     | 'pick(Long)'
        'book.id + 1'                           | 5000000001L
        'def result = book.id + 1L; result'     | 5000000001L
        'book.id > 4000000000L'                 | true
        'pick(book.id)'                         | 'pick(Long)'
    }

    @Unroll
    void 'statically compiled #statements compiles for neither the injected id and version nor a declared Long id and version'() {
        given: 'no trait injectors: the ones the test classes of this module register need an instance of their spec'
        TraitInjectionUtils.@traitInjectors = []

        when: 'the statements are compiled for a domain class that declares no id and version and for one that declares them as Long'
        String injected = compileError('CompileErrorInjectedBook', statements)
        String declared = compileError('CompileErrorDeclaredBook', statements)

        then: 'both fail with the error of the declared Long id and version'
        declared?.contains(error)
        injected?.contains(error)

        cleanup:
        TraitInjectionUtils.@traitInjectors = null

        where: 'the injected id and version compiled for these statements before, and gave the value cut to an int'
        statements                                  | error
        'int result = book.id + 1; result'          | 'Possible loss of precision from long to int'
        'Integer result = book.version + 1; result' | 'Possible loss of precision from java.lang.Long to java.lang.Integer'
        'takesInt(book.id * 2)'                     | '#takesInt(java.lang.Long)'
    }

    void 'the injected id and version are declared as Long'() {
        expect:
        InjectedIdAndVersion.getMethod('getId').returnType == Long
        InjectedIdAndVersion.getMethod('setId', Long)
        InjectedIdAndVersion.getMethod('getVersion').returnType == Long
        InjectedIdAndVersion.getMethod('setVersion', Long)
    }

    @Unroll
    void 'the #member added to a domain class refers to the node the compiler has for #type.simpleName'() {
        given: 'no trait injectors: the ones the test classes of this module register need an instance of their spec'
        TraitInjectionUtils.@traitInjectors = []

        and: 'a domain class that declares no id, version or toString, and statically compiled code that uses them'
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration(), null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource('SharedNodesBook.groovy', '''
            @grails.persistence.Entity
            class SharedNodesBook {
                String title
            }

            @groovy.transform.CompileStatic
            class SharedNodesBookUser {
                static List<Object> use(SharedNodesBook book) {
                    [book.toString().length(), book.id + 1, book.version + 1]
                }
            }
        ''')

        when: 'it is compiled'
        unit.compile(Phases.CLASS_GENERATION)
        ClassNode domainClass = unit.AST.getClass('SharedNodesBook')
        ClassNode memberType = member == 'toString' ?
                domainClass.getDeclaredMethod('toString', Parameter.EMPTY_ARRAY).returnType :
                domainClass.getProperty(member).type

        then: 'the type of the member is a reference to that node, so the members of the type are not loaded once more for the class'
        memberType.redirect().is(ClassHelper.make(type))
        !memberType.is(ClassHelper.make(type))

        cleanup:
        TraitInjectionUtils.@traitInjectors = null

        where:
        member     | type
        'id'       | Long
        'version'  | Long
        'toString' | String
    }

    void "test default toString"() {
        when:
        Test test = new Test()
        test.id = 1

        then:
        test.toString().endsWith("Test : 1")

        and: 'toString is marked as Generated'
        test.class.getMethod('toString').isAnnotationPresent(Generated)
    }

    void "test domain with groovy.transform.ToString"() {
        when:
        TestWithGroovy test = new TestWithGroovy()
        test.id = 1

        then:
        test.toString().endsWith("TestWithGroovy(1)")

        and: 'toString is marked as Generated'
        test.class.getMethod('toString').isAnnotationPresent(Generated)
    }

    private String compileError(String domainClass, String statements) {
        String source = """
            @grails.persistence.Entity
            class CompileErrorInjectedBook {
                String name
            }

            @grails.persistence.Entity
            class CompileErrorDeclaredBook {
                Long id
                Long version
                String name
            }

            @groovy.transform.CompileStatic
            class CompileErrorStatements {
                static Object takesInt(int value) { value }

                static Object run() {
                    ${domainClass} book = new ${domainClass}(id: 5000000000L, version: 3000000000L)
                    ${statements}
                }
            }
        """
        try {
            new GroovyClassLoader(getClass().classLoader).parseClass(source)
            null
        } catch (MultipleCompilationErrorsException e) {
            e.message
        }
    }

    @Entity
    class Test {
    }

    @Entity
    @ToString(includes = ["id"])
    class TestWithGroovy {
    }

    @Entity
    static class InjectedIdAndVersion {
        String name
    }

    @Entity
    static class DeclaredIdAndVersion {
        Long id
        Long version
        String name
    }

    @CompileStatic
    static class IdAndVersionChart {

        static String pick(Long value) { 'pick(Long)' }

        static String pick(Number value) { 'pick(Number)' }

        static String pick(Object value) { 'pick(Object)' }

        static Map<String, Object> results(InjectedIdAndVersion book) {
            def idPlusOne = book.id + 1
            def onePlusId = 1 + book.id
            def idTimesTwo = book.id * 2
            def versionPlusOne = book.version + 1
            def versionTimesTwo = book.version * 2
            def idPlusOneLong = book.id + 1L
            [
                    'def result = book.id + 1; result'     : idPlusOne,
                    'def result = 1 + book.id; result'     : onePlusId,
                    'def result = book.id * 2; result'     : idTimesTwo,
                    'def result = book.version + 1; result': versionPlusOne,
                    'def result = book.version * 2; result': versionTimesTwo,
                    'pick(book.id + 1)'                    : pick(book.id + 1),
                    'book.id + 1'                          : book.id + 1,
                    'def result = book.id + 1L; result'    : idPlusOneLong,
                    'book.id > 4000000000L'                : book.id > 4000000000L,
                    'pick(book.id)'                        : pick(book.id),
            ] as Map<String, Object>
        }

        static Map<String, Object> results(DeclaredIdAndVersion book) {
            def idPlusOne = book.id + 1
            def onePlusId = 1 + book.id
            def idTimesTwo = book.id * 2
            def versionPlusOne = book.version + 1
            def versionTimesTwo = book.version * 2
            def idPlusOneLong = book.id + 1L
            [
                    'def result = book.id + 1; result'     : idPlusOne,
                    'def result = 1 + book.id; result'     : onePlusId,
                    'def result = book.id * 2; result'     : idTimesTwo,
                    'def result = book.version + 1; result': versionPlusOne,
                    'def result = book.version * 2; result': versionTimesTwo,
                    'pick(book.id + 1)'                    : pick(book.id + 1),
                    'book.id + 1'                          : book.id + 1,
                    'def result = book.id + 1L; result'    : idPlusOneLong,
                    'book.id > 4000000000L'                : book.id > 4000000000L,
                    'pick(book.id)'                        : pick(book.id),
            ] as Map<String, Object>
        }
    }
}
