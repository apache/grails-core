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

import java.lang.reflect.Method

import org.codehaus.groovy.control.MultipleCompilationErrorsException

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The id and version an entity gets when it declares none, and the ones it declares.
 *
 * <p>Statically compiled code treats an injected id and version as it treats a declared {@code Long} id and version.
 * With an id of 5000000000 and a version of 3000000000, above the range of an int:</p>
 *
 * <pre>
 * statements                                    result              injected id and version before
 * def result = book.id + 1; result              5000000001 (Long)   705032705 (Integer)
 * def result = 1 + book.id; result              5000000001 (Long)   705032705 (Integer)
 * def result = book.id - 1; result              4999999999 (Long)   705032703 (Integer)
 * def result = book.id * 2; result              10000000000 (Long)  1410065408 (Integer)
 * def result = book.version + 1; result         3000000001 (Long)   -1294967295 (Integer)
 * def result = book.version * 2; result         6000000000 (Long)   1705032704 (Integer)
 * Object result = book.id + 1; result           5000000001 (Long)   705032705 (Integer)
 * Number result = book.id + 1; result           5000000001 (Long)   705032705 (Integer)
 * def result = book.id + 1; result instanceof Integer
 *                                               false               true
 * pick(book.id + 1)                             pick(Long)          pick(Number)
 * pick(book.version + 1)                        pick(Long)          pick(Number)
 * width(book.id + 1)                            width(long)         width(int)
 * String.valueOf(book.id + 1)                   '5000000001'        '705032705'
 * new StringBuilder().append(book.id + 1).toString()
 *                                               '5000000001'        '705032705'
 * Math.abs(book.id + 1)                         5000000001 (Long)   705032705 (Integer)
 * Math.max(book.id + 1, 0)                      5000000001 (Long)   705032705 (Integer)
 * def sum = 0; sum += book.id; sum              5000000000 (Long)   705032704 (Integer)
 * the other rows of CHART                       the same for the injected and the declared ones, before as well
 * </pre>
 *
 * <p>A method declared to return an int that returns {@code book.id + 1} gives for the injected id and version what it
 * gives for a declared {@code Long} id and version, as before. Whether it compiles, or returns the value cut to an int,
 * depends on the Groovy version, so the feature only requires the two to agree.</p>
 *
 * <p>The statements of COMPILED_NOW compile for an injected id and version, as for a declared {@code Long} id and
 * version. Before, they did not compile for the injected id and version: the compiler found {@code add(Long)} or
 * {@code put(Long, String)} called with an int.</p>
 *
 * <p>The statements of COMPILE_ERRORS do not compile for an injected id and version, as they do not for a declared
 * {@code Long} id and version. Before, the statements below compiled for the injected id and version, and gave:</p>
 *
 * <pre>
 * int result = book.id + 1; result                                 705032705
 * int result = 1 + book.id; result                                 705032705
 * int result = book.id - 1; result                                 705032703
 * int result = book.id * 2; result                                 1410065408
 * int result = book.version + 1; result                            -1294967295
 * Integer result = book.id + 1; result                             705032705
 * int result = 0; result = book.id + 1; result                     705032705
 * Holder holder = new Holder(); holder.count = book.id + 1; ...    705032705
 * int[] results = new int[1]; results[0] = book.id + 1; ...        705032705
 * def sum = book.id + 1; int result = sum; result                  705032705
 * def sum = book.id + 1; Integer result = sum; result              705032705
 * takesInt(book.id + 1)                                            takesInt(705032705)
 * takesInteger(book.id + 1)                                        takesInteger(705032705)
 * int sum = 0; sum += book.id; sum                                 705032704
 * int sum = 0; sum += book.id + 1; sum                             705032705
 * List&lt;Integer&gt; results = []; results.add(book.id + 1); ...       [5000000001], a Long in a List of Integer
 * Map&lt;Integer, String&gt; results = [:]; results.put(book.id + 1, 'a')  [5000000001: a], a Long key
 * the other rows of COMPILE_ERRORS                                 did not compile before either
 * </pre>
 *
 * <p>The compiler took the injected {@code Long} for a type it does not know as a number, so it typed the sum, difference
 * or product with an int as an int: a variable held the value cut to an int, an overload for {@code Number} was chosen over
 * one for {@code Long} and an overload for {@code int} over one for {@code long}, and an int or Integer variable, property,
 * parameter or element could be given the sum without a cast.</p>
 */
class GormEntityIdentityAndVersionSpec extends Specification {

    private static final List<List<Object>> CHART = [
            ['def result = book.id + 1; result', 5000000001L],
            ['def result = 1 + book.id; result', 5000000001L],
            ['def result = book.id - 1; result', 4999999999L],
            ['def result = book.id * 2; result', 10000000000L],
            ['def result = book.version + 1; result', 3000000001L],
            ['def result = book.version * 2; result', 6000000000L],
            ['pick(book.id + 1)', 'pick(Long)'],
            ['pick(book.version + 1)', 'pick(Long)'],
            ['book.id + 1', 5000000001L],
            ['def result = book.id + 1L; result', 5000000001L],
            ['def result = book.id / 2; result', new BigDecimal('2500000000')],
            ['def result = book.id % 7; result', 2L],
            ['def result = -book.id; result', -5000000000L],
            ['book.id == 5000000000L', true],
            ['book.id > 4000000000L', true],
            ['book.id <=> 4000000000L', 1],
            ['book.id.longValue()', 5000000000L],
            ['pick(book.id)', 'pick(Long)'],
            ['pick(book.version)', 'pick(Long)'],
            ['long copy = book.id; copy', 5000000000L],
            ['Long sum = book.id + 1; sum', 5000000001L],
            ['def copy = book.version; copy++; copy', 3000000001L],
            ['book.version++; book.version', 3000000001L],
            ['book.id += 1; book.id', 5000000001L],
            ['book.version = book.version + 1; book.version', 3000000001L],
            ['Object result = book.id + 1; result', 5000000001L],
            ['Number result = book.id + 1; result', 5000000001L],
            ['def result = book.id + 1; result instanceof Integer', false],
            ['int result = (int) (book.id + 1); result', 705032705],
            ['int result = (book.id + 1) as int; result', 705032705],
            ['book.id.intValue() + 1', 705032705],
            ['width(book.id + 1)', 'width(long)'],
            ['width(book.id)', 'width(long)'],
            ['String.valueOf(book.id + 1)', '5000000001'],
            ['new StringBuilder().append(book.id + 1).toString()', '5000000001'],
            ['Math.abs(book.id + 1)', 5000000001L],
            ['Math.max(book.id + 1, 0)', 5000000001L],
            ['def sum = 0; sum += book.id; sum', 5000000000L],
            ['long sum = 0; sum += book.id + 1; sum', 5000000001L],
            ["'next ' + (book.id + 1)", 'next 5000000001'],
            ['"next ${book.id + 1}".toString()', 'next 5000000001'],
            ['takesInt((int) (book.id + 1))', 'takesInt(705032705)'],
            ['takesInteger((book.id + 1) as Integer)', 'takesInteger(705032705)'],
            ['Integer result = (book.id + 1) as Integer; result', 705032705],
            ['List<Number> results = []; results.add(book.id + 1); results[0]', 5000000001L],
    ]

    private static final List<List<Object>> COMPILED_NOW = [
            ['List<Long> results = []; results.add(book.id + 1); results[0]', 5000000001L],
            ["Map<Long, String> results = [:]; results.put(book.id + 1, 'a'); results.keySet().first()", 5000000001L],
    ]

    private static final List<List<String>> COMPILE_ERRORS = [
            ['int result = book.id + 1; result', 'Possible loss of precision from long to int'],
            ['int result = 1 + book.id; result', 'Possible loss of precision from long to int'],
            ['int result = book.id - 1; result', 'Possible loss of precision from long to int'],
            ['int result = book.id * 2; result', 'Possible loss of precision from long to int'],
            ['int result = book.version + 1; result', 'Possible loss of precision from long to int'],
            ['Integer result = book.id + 1; result', 'Possible loss of precision from java.lang.Long to java.lang.Integer'],
            ['int result = 0; result = book.id + 1; result', 'Possible loss of precision from long to int'],
            ['Holder holder = new Holder(); holder.count = book.id + 1; holder.count', 'Possible loss of precision from java.lang.Long to int'],
            ['int[] results = new int[1]; results[0] = book.id + 1; results[0]', 'Possible loss of precision from java.lang.Long to int'],
            ['def sum = book.id + 1; int result = sum; result', 'Possible loss of precision from long to int'],
            ['def sum = book.id + 1; Integer result = sum; result', 'Possible loss of precision from java.lang.Long to java.lang.Integer'],
            ['takesInt(book.id + 1)', '#takesInt(java.lang.Long)'],
            ['takesInteger(book.id + 1)', '#takesInteger(java.lang.Long)'],
            ['List<Integer> results = []; results.add(book.id + 1); results', 'java.util.ArrayList#add('],
            ["Map<Integer, String> results = [:]; results.put(book.id + 1, 'a'); results", 'java.util.LinkedHashMap#put('],
            ['int sum = 0; sum += book.id; sum', 'Possible loss of precision from java.lang.Long to int'],
            ['int sum = 0; sum += book.id + 1; sum', 'Possible loss of precision from java.lang.Long to int'],
            ['int result = book.id; result', 'Possible loss of precision from long to int'],
            ['Integer result = book.id; result', 'java.lang.Long'],
            ['int result = book.version; result', 'Possible loss of precision from long to int'],
            ['int result = book.id % 10; result', 'Possible loss of precision from long to int'],
            ['int result = -book.id; result', 'Possible loss of precision from long to int'],
            ['int result = book.id + 1L; result', 'Possible loss of precision from long to int'],
            ['int result = book.id / 2; result', 'java.math.BigDecimal'],
            ['short result = book.id + 1; result', 'Possible loss of precision from long to short'],
            ['takesInt(book.id)', '#takesInt(java.lang.Long)'],
    ]

    @Shared
    Class chartClass

    void setupSpec() {
        StringBuilder source = new StringBuilder('''
            import grails.gorm.annotation.Entity

            @Entity
            class InjectedBook {
                String title
            }

            @Entity
            class DeclaredBook {
                Long id
                Long version
                String title
            }

            @groovy.transform.CompileStatic
            class Chart {
                static String pick(Long value) { 'pick(Long)' }
                static String pick(Number value) { 'pick(Number)' }
                static String pick(Object value) { 'pick(Object)' }
                static String width(int value) { 'width(int)' }
                static String width(long value) { 'width(long)' }
                static String takesInt(int value) { 'takesInt(' + value + ')' }
                static String takesInteger(Integer value) { 'takesInteger(' + value + ')' }
        ''')
        CHART.eachWithIndex { List<Object> row, int i ->
            for (String entity in ['InjectedBook', 'DeclaredBook']) {
                source << """
                static Object row${i}${entity}() {
                    ${entity} book = new ${entity}(id: 5000000000L, version: 3000000000L)
                    ${row[0]}
                }
                """
            }
        }
        source << '}'
        GroovyClassLoader classLoader = new GroovyClassLoader(getClass().classLoader)
        classLoader.parseClass(source.toString())
        chartClass = classLoader.loadClass('Chart')
    }

    @Unroll
    void 'the id of #description is declared as #idType in #idDeclaredIn and the version as #versionType in #versionDeclaredIn'() {
        given: 'the entity compiled'
        GroovyClassLoader classLoader = new GroovyClassLoader(getClass().classLoader)
        classLoader.parseClass(source)
        Class book = classLoader.loadClass('Book')

        when: 'its id and version accessors are read'
        Method getId = book.getMethod('getId')
        Method getVersion = book.getMethod('getVersion')

        then: 'they have the type and the class of the id and the version'
        getId.returnType.name == idType
        getId.declaringClass.name == idDeclaredIn
        book.getMethod('setId', getId.returnType).declaringClass.name == idDeclaredIn
        getVersion.returnType.name == versionType
        getVersion.declaringClass.name == versionDeclaredIn
        book.getMethod('setVersion', getVersion.returnType).declaringClass.name == versionDeclaredIn

        where:
        description                                     | idType                 | idDeclaredIn | versionType         | versionDeclaredIn | source
        'an entity that declares neither'               | 'java.lang.Long'       | 'Book'       | 'java.lang.Long'    | 'Book'            | '@grails.gorm.annotation.Entity class Book { String title }'
        'an entity that declares a Long id and version' | 'java.lang.Long'       | 'Book'       | 'java.lang.Long'    | 'Book'            | '@grails.gorm.annotation.Entity class Book { Long id; Long version; String title }'
        'an entity that declares a long id and version' | 'long'                 | 'Book'       | 'long'              | 'Book'            | '@grails.gorm.annotation.Entity class Book { long id; long version; String title }'
        'an entity that declares a String id'           | 'java.lang.String'     | 'Book'       | 'java.lang.Long'    | 'Book'            | '@grails.gorm.annotation.Entity class Book { String id; String title }'
        'an entity that declares a UUID id'             | 'java.util.UUID'       | 'Book'       | 'java.lang.Long'    | 'Book'            | '@grails.gorm.annotation.Entity class Book { UUID id; String title }'
        'an entity that declares a Serializable id'     | 'java.io.Serializable' | 'Book'       | 'java.lang.Long'    | 'Book'            | '@grails.gorm.annotation.Entity class Book { Serializable id; String title }'
        'an entity that declares an id of its own type' | 'BookCode'             | 'Book'       | 'java.lang.Long'    | 'Book'            | 'class BookCode implements Serializable { String code }\n@grails.gorm.annotation.Entity class Book { BookCode id; String title }'
        'an entity that declares an Integer version'    | 'java.lang.Long'       | 'Book'       | 'java.lang.Integer' | 'Book'            | '@grails.gorm.annotation.Entity class Book { Integer version; String title }'
        'an entity with a composite id'                 | 'java.lang.Long'       | 'Book'       | 'java.lang.Long'    | 'Book'            | '@grails.gorm.annotation.Entity class Book implements Serializable { String isbn; Integer edition; static mapping = { id composite: [\'isbn\', \'edition\'] } }'
        'a subclass of an entity'                       | 'java.lang.Long'       | 'Base'       | 'java.lang.Long'    | 'Base'            | '@grails.gorm.annotation.Entity class Base { String name }\n@grails.gorm.annotation.Entity class Book extends Base { String title }'
        'a subclass of an abstract class'               | 'java.lang.Long'       | 'Base'       | 'java.lang.Long'    | 'Base'            | 'abstract class Base { String name }\n@grails.gorm.annotation.Entity class Book extends Base { String title }'
        'a subclass of a class with a generic id'       | 'java.io.Serializable' | 'Keyed'      | 'java.lang.Long'    | 'Keyed'           | 'abstract class Keyed<K extends Serializable> { K id }\n@grails.gorm.annotation.Entity class Book extends Keyed<String> { String title }'
    }

    @Unroll
    void 'statically compiled #statements gives #expected for the injected id and version as for a declared Long id and version'() {
        when: 'the statements are run on an entity that declares no id and version and on one that declares them as Long'
        Object injected = chartClass."row${index}InjectedBook"()
        Object declared = chartClass."row${index}DeclaredBook"()

        then: 'both give the value and the type of the declared Long id and version'
        declared == expected
        declared.getClass() == expected.getClass()
        injected == expected
        injected.getClass() == expected.getClass()

        where:
        [statements, expected, index] << CHART.withIndex().collect { List<Object> row, int i -> [row[0], row[1], i] }
    }

    void 'a method declared to return an int gives for the injected id and version what it gives for a declared Long id and version'() {
        when: 'a statically compiled method declared to return an int returns the sum of the id and an int'
        Object injected = run('InjectedBook', 'sumAsInt(book)', 'static int sumAsInt(InjectedBook book) { book.id + 1 }')
        Object declared = run('DeclaredBook', 'sumAsInt(book)', 'static int sumAsInt(DeclaredBook book) { book.id + 1 }')

        then: 'both give the same value, or fail to compile with the same error'
        outcome(injected) == outcome(declared)
    }

    @Unroll
    void 'statically compiled #statements compiles for neither the injected id and version nor a declared Long id and version'() {
        when: 'the statements are compiled for an entity that declares no id and version and for one that declares them as Long'
        Object injected = run('InjectedBook', statements)
        Object declared = run('DeclaredBook', statements)

        then: 'both fail with the error of the declared Long id and version'
        declared instanceof MultipleCompilationErrorsException
        declared.message.contains(error)
        injected instanceof MultipleCompilationErrorsException
        injected.message.contains(error)

        where:
        [statements, error] << COMPILE_ERRORS
    }

    @Unroll
    void 'statically compiled #statements compiles and gives #expected for the injected id and version as for a declared Long id and version'() {
        when: 'the statements are compiled and run for an entity that declares no id and version and for one that declares them as Long'
        Object injected = run('InjectedBook', statements)
        Object declared = run('DeclaredBook', statements)

        then: 'both give the value and the type of the declared Long id and version'
        declared == expected
        declared.getClass() == expected.getClass()
        injected == expected
        injected.getClass() == expected.getClass()

        where:
        [statements, expected] << COMPILED_NOW
    }

    /**
     * Compiles the statements in a statically compiled method of their own and runs it.
     *
     * @return the value of the statements, or the exception that the compilation failed with
     */
    private Object run(String entity, String statements, String members = '') {
        String source = """
            import grails.gorm.annotation.Entity

            @Entity
            class InjectedBook {
                String title
            }

            @Entity
            class DeclaredBook {
                Long id
                Long version
                String title
            }

            @groovy.transform.CompileStatic
            class Statements {
                static class Holder {
                    int count
                }

                static String takesInt(int value) { 'takesInt(' + value + ')' }
                static String takesInteger(Integer value) { 'takesInteger(' + value + ')' }

                ${members}

                static Object run() {
                    ${entity} book = new ${entity}(id: 5000000000L, version: 3000000000L)
                    ${statements}
                }
            }
        """
        GroovyClassLoader classLoader = new GroovyClassLoader(getClass().classLoader)
        try {
            classLoader.parseClass(source)
        } catch (MultipleCompilationErrorsException e) {
            return e
        }
        classLoader.loadClass('Statements').run()
    }

    /**
     * The value a {@link #run} gave, or the static type checking errors its compilation failed with, without the source
     * positions.
     */
    private static Object outcome(Object result) {
        if (result instanceof MultipleCompilationErrorsException) {
            return result.message.findAll(/\[Static type checking\] - [^\n@]+/)*.trim()
        }
        result
    }
}
