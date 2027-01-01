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
package org.grails.datastore.gorm.query.transform

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.Phases

import spock.lang.Specification
import spock.lang.Unroll

/**
 * A where query that a static field or static property of a domain class holds is on the class it names, and a call on
 * a class that is not a domain class, held there, is left as written.
 */
class WhereQueryHeldByStaticFieldSpec extends Specification {

    private static void compile(String source) {
        CompilationUnit unit = new CompilationUnit(new GroovyClassLoader())
        unit.addSource('Source.groovy', source)
        unit.compile(Phases.CLASS_GENERATION)
    }

    private static final String RAW_CRITERIA = 'grails.gorm.DetachedCriteria'

    private static final String ITEM_CRITERIA = 'grails.gorm.DetachedCriteria<ChainedItem>'

    private static final Map<String, Closure<String>> WHERE_QUERY_HOLDERS = [
        'a static field'                 : { String q -> "static final DetachedCriteria field = ${q}" },
        'a static field with a modifier' : { String q -> "private static DetachedCriteria field = ${q}" },
        'a static property'              : { String q -> "static field = ${q}" },
        'a field'                        : { String q -> "def field = ${q}" },
    ]

    private static final Map<String, Closure<String>> WHERE_QUERIES_ON_ANOTHER_CLASS = [
        'where'                          : { String op -> "HolderItem.where { t > 5 ${op} t < 1 }" },
        'whereLazy'                      : { String op -> "HolderItem.whereLazy { t > 5 ${op} t < 1 }" },
        'where with a subquery'          : { String op -> "HolderItem.where { t > 5 ${op} exists(HolderItem.where { id == 1 }.property('t')) }" },
        'where with a subquery on this'  : { String op -> "HolderItem.where { t > 5 ${op} exists(HolderBook.where { title == 'x' }.property('title')) }" },
    ]

    @Unroll
    void "a #query that a #holder holds is on the class it names, not on the class that holds it, with #operator"() {
        given:
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.DetachedCriteria
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@Entity
class HolderItem {
    Integer t
}

@ApplyDetachedCriteriaTransform
@Entity
class HolderBook {
    String title
    ${WHERE_QUERY_HOLDERS[holder].call(WHERE_QUERIES_ON_ANOTHER_CLASS[query].call(operator))}
}
"""

        when:
        compile(source)

        then:
        noExceptionThrown()

        where:
        [holder, query, operator] << [WHERE_QUERY_HOLDERS.keySet().toList(), WHERE_QUERIES_ON_ANOTHER_CLASS.keySet().toList(),
                                      ['||', '&&']].combinations()
    }

    @Unroll
    void "a #query that a #holder holds is a detached criteria of the class it names, with #operator"() {
        given:
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.DetachedCriteria
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@Entity
class HolderItem {
    Integer t
}

@ApplyDetachedCriteriaTransform
@Entity
class HolderBook {
    String title
    ${WHERE_QUERY_HOLDERS[holder].call(WHERE_QUERIES_ON_ANOTHER_CLASS[query].call(operator))}
}
"""

        when:
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass(source)
        Class<?> type = loader.loadClass('HolderBook')

        then: 'the field is a detached criteria of the queried class, as its generic type says'
        type.getDeclaredField('field').genericType.actualTypeArguments*.typeName == ['HolderItem']

        where:
        [holder, query, operator] << [WHERE_QUERY_HOLDERS.keySet().findAll { it != 'a field' }.toList(), ['where', 'whereLazy'],
                                      ['||', '&&']].combinations()
    }

    @Unroll
    void "a where on a static field that holds a query takes the class of that query, with #kind and #annotation"() {
        given: 'a property that only the queried class has'
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.DetachedCriteria
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@Entity
class ChainedItem {
    Integer age
}

${annotation == 'the annotation' ? '@ApplyDetachedCriteriaTransform' : ''}
@Entity
class ChainedBook {
    String title
    ${declaration} recent = ChainedItem.where { age > 1 }
    ${declaration} older = recent.where { age > 3 }
    ${declaration} oldest = older.whereLazy { age > 5 }
}
"""

        when:
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass(source)
        Class<?> type = loader.loadClass('ChainedBook')

        then: 'no field is declared as a criteria of the holding class'
        ['recent', 'older', 'oldest'].collect { type.getDeclaredField(it).genericType.typeName } == declaredTypes

        where:
        [declared, annotation] << [[
                ['a typed field', 'static final DetachedCriteria', [ITEM_CRITERIA, RAW_CRITERIA, RAW_CRITERIA]],
                ['a static property', 'static', [ITEM_CRITERIA, 'java.lang.Object', ITEM_CRITERIA]],
                ['a static final property', 'static final', [ITEM_CRITERIA, 'java.lang.Object', ITEM_CRITERIA]],
        ], ['the annotation', 'the global transform alone']].combinations()
        kind = declared[0]
        declaration = declared[1]
        declaredTypes = declared[2]
    }

    @Unroll
    void "a #method on a held query is not declared as a criteria, with #annotation"() {
        given: 'a call that returns an instance or a list, not a query'
        String source = """
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@Entity
class FoundItem {
    Integer age
}

${annotation == 'the annotation' ? '@ApplyDetachedCriteriaTransform' : ''}
@Entity
class FoundBook {
    static recent = FoundItem.where { age > 1 }
    static first = recent.${method} { age > 3 }
}
"""

        when:
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass(source)

        then:
        loader.loadClass('FoundBook').getDeclaredField('first').genericType == Object

        where:
        [method, annotation] << [['find', 'findAll'], ['the annotation', 'the global transform alone']].combinations()
    }

    void "a where on a held query of an unknown class does not declare the field on the holding class"() {
        given: 'a criteria the transform does not build, and a method that uses a property of the queried class'
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.DetachedCriteria

@Entity
class UnknownAuthor {
    Integer age
    String name
}

@Entity
class UnknownBook {
    Integer age
    static DetachedCriteria base = new DetachedCriteria(UnknownAuthor)
    static older = base.where { age > 3 }
    def named() { older.where { name == 'x' } }
}
"""

        when:
        compile(source)

        then:
        noExceptionThrown()
    }

    @Unroll
    void "a where on a held query declared with #argument is checked against the holding class"() {
        given: 'a declared type that does not say which domain class is queried'
        String source = """
import grails.gorm.annotation.Entity
import grails.gorm.DetachedCriteria

@Entity
class VagueBook {
    String title
    private static final DetachedCriteria${argument} base = new DetachedCriteria(VagueBook)
    private static final DetachedCriteria older = base.where { title == 'x' }
}
"""

        when:
        compile(source)

        then:
        noExceptionThrown()

        where:
        argument << ['<?>', '<? extends VagueBook>', '<Object>']
    }

    void "a where on an inherited held query is on the class that query names"() {
        given:
        String source = """
import grails.gorm.annotation.Entity

@Entity
class InheritedItem {
    Integer age
}

@Entity
class InheritedBase {
    static recent = InheritedItem.where { age > 1 }
}

@Entity
class InheritedBook extends InheritedBase {
    static older = recent.where { age > 3 }
    static oldest = older.where { age > 5 }
}
"""

        when:
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass(source)

        then:
        loader.loadClass('InheritedBook').getDeclaredField('oldest').genericType.typeName == 'grails.gorm.DetachedCriteria<InheritedItem>'
    }

    void "a #method of a class that is not a domain class, held by a static #kind of a domain class, is left as written"() {
        given:
        String source = """
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

class HeldCallHelper {
    static ${method}(Closure criteria) { 'own method' }
}

@ApplyDetachedCriteriaTransform
@Entity
class HeldCallBook {
    String title
    ${declaration} found = HeldCallHelper.${method} { title == 'x' }
}
"""
        GroovyClassLoader loader = new GroovyClassLoader()
        loader.parseClass(source)

        expect:
        loader.loadClass('HeldCallBook').found == 'own method'

        where:
        [method, kind] << [['find', 'findAll', 'where', 'whereLazy', 'whereAny'], ['field', 'property']].combinations()
        declaration = kind == 'field' ? 'public static Object' : 'static'
    }
}
