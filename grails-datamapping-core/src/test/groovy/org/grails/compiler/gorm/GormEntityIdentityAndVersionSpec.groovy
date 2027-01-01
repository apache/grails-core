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
 * statements                              result              injected id and version before
 * def result = book.id + 1; result        5000000001 (Long)   705032705 (Integer)
 * def result = 1 + book.id; result        5000000001 (Long)   705032705 (Integer)
 * def result = book.id - 1; result        4999999999 (Long)   705032703 (Integer)
 * def result = book.id * 2; result        10000000000 (Long)  1410065408 (Integer)
 * def result = book.version + 1; result   3000000001 (Long)   -1294967295 (Integer)
 * def result = book.version * 2; result   6000000000 (Long)   1705032704 (Integer)
 * pick(book.id + 1)                       pick(Long)          pick(Number)
 * pick(book.version + 1)                  pick(Long)          pick(Number)
 * the other rows of CHART                 the same for the injected and the declared ones, before as well
 * </pre>
 *
 * <p>The compiler took the injected {@code Long} for a type it does not know as a number, so it typed the sum or product
 * with an int as an int: the variable held the value cut to an int, and an overload for {@code Number} was chosen over one
 * for {@code Long}.</p>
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
        'a subclass of an abstract class'               | 'java.lang.Long'       | 'Book'       | 'java.lang.Long'    | 'Book'            | 'abstract class Base { String name }\n@grails.gorm.annotation.Entity class Book extends Base { String title }'
        'a subclass of a class with a generic id'       | 'java.io.Serializable' | 'Keyed'      | 'java.lang.Long'    | 'Book'            | 'abstract class Keyed<K extends Serializable> { K id }\n@grails.gorm.annotation.Entity class Book extends Keyed<String> { String title }'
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
}
