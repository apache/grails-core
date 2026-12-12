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

import java.util.concurrent.atomic.AtomicInteger

import org.codehaus.groovy.control.MultipleCompilationErrorsException

import spock.lang.Specification

/**
 * The calls of an aggregate function name, and the names a query declares, are generated as tables, because each form is one
 * sample of a class:
 * <ul>
 * <li>Inside the block of an embedded property the aggregates of the query DSL are refused: a call with no receiver of its
 * own, or on {@code this}, that takes one argument, as it does outside the block. A call of the same name with no argument or
 * with several is a value the application computes, as it was before the refusal, and so is a call on another receiver.</li>
 * <li>The closure generated for an aggregate takes a parameter of its own, whose name is not one the query declares or reads:
 * a local variable, a parameter of a closure, the variable of a loop or of a catch clause, or a variable of the method, and
 * not one that is declared before the aggregate or after it.</li>
 * </ul>
 */
class WhereAggregateCallFormsSpec extends Specification {

    private static final AtomicInteger COUNTER = new AtomicInteger()

    private static final List<String> FUNCTIONS = ['avg', 'max', 'min', 'sum', 'count', 'property']

    // The class name is unique across the test JVM because AstPropertyResolveUtils caches resolved properties by class name
    private static String nextName() {
        'AggForms' + COUNTER.incrementAndGet()
    }

    private static Class<?> compileEmbedded(String body) {
        String name = nextName()
        new GroovyClassLoader().parseClass("""
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

class ${name}Inner {
    Integer qty
}

class ${name}Middle {
    Integer qty
    ${name}Inner inner
    static embedded = ['inner']
}

@ApplyDetachedCriteriaTransform
@Entity
class ${name} {
    Integer qty
    ${name}Middle stats
    static embedded = ['stats']

    static query() {
        def helpers = [1, 2]
        ${name}.where {
            ${body}
        }
    }
}
""")
    }

    void "the call #receiver#function(#arguments) at depth #depth inside the block of an embedded property is #outcome"() {
        given:
        String call = "${receiver}${function}(${arguments})"
        String body = depth == 1 ? "stats { qty > ${call} }" : "stats { inner { qty > ${call} } }"

        when:
        MultipleCompilationErrorsException error = null
        try {
            compileEmbedded(body)
        } catch (MultipleCompilationErrorsException e) {
            error = e
        }

        then:
        (error != null) == refused
        !refused || error.message.contains('Cannot use aggregate function')
        !refused || error.message.contains('inside the block of the embedded property')

        where:
        [function, receiver, arguments, depth] << [FUNCTIONS, ['this.', '', 'helpers.'], ['', 'qty', 'qty, 1', '1'], [1, 2]].combinations()
        refused = receiver != 'helpers.' && arguments in ['qty', '1']
        outcome = refused ? 'refused' : 'a value'
    }

    private static Class<?> compileEntityInEmbedded(String body) {
        String name = nextName()
        new GroovyClassLoader().parseClass("""
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

class ${name}Inner {
    Integer qty
}

@Entity
class ${name}Category {
    Integer qty
    ${name}Inner inner
    ${name}Category other
    static embedded = ['inner']
}

class ${name}Tag {
    Long id
    Long version
    Integer qty
}

class ${name}Middle {
    Integer qty
    ${name}Category category
    List<${name}Tag> tags
    ${name}Tag plain
    List<${name}Category> categories
    static embedded = ['tags']
}

@ApplyDetachedCriteriaTransform
@Entity
class ${name} {
    Integer qty
    ${name}Middle stats
    ${name}Category direct
    static embedded = ['stats']

    static query() {
        def helpers = [1, 2]
        ${name}.where {
            ${body}
        }
    }
}
""")
    }

    // the innermost block decides: the block of an embedded value refuses the aggregate, the block of an entity, also when it is
    // inside the block of an embedded value, takes it as it does anywhere else
    private static final Map<String, String> BLOCK_PATHS = [
            'an embedded value'                              : 'stats { QUERY }',
            'an entity in an embedded value'                 : 'stats { category { QUERY } }',
            'an embedded value in an entity in one'          : 'stats { category { inner { QUERY } } }',
            'an entity outside any embedded value'           : 'direct { QUERY }',
            'an embedded value in an entity'                 : 'direct { inner { QUERY } }',
            'a collection that the class declares embedded, in an embedded value': 'stats { tags { QUERY } }',
            'a class that is no entity at compile time and is not declared embedded, in an embedded value': 'stats { plain { QUERY } }',
            'a collection of entities in an embedded value'  : 'stats { categories { QUERY } }',
    ].asImmutable()

    // the property that the comparison is on decides, however the query gets to it: a block, a dotted path of one step or of several.
    // A dotted path to a property of an entity inside the block of an embedded value is built over the entity, as its block is
    private static final Map<String, List> DOTTED_PATHS = [
            'an entity in an embedded value'                              : ['stats { category.qty > QUERY }', false],
            'an entity of an entity in an embedded value'                 : ['stats { category.other.qty > QUERY }', false],
            'a collection of entities in an embedded value'               : ['stats { categories.qty > QUERY }', false],
            'an entity outside any embedded value'                        : ['direct.qty > QUERY', false],
            'an entity of an entity outside any embedded value'           : ['direct.other.qty > QUERY', false],
            'an embedded value of an entity in an embedded value'         : ['stats { category.inner.qty > QUERY }', true],
            'a collection that the class declares embedded, in an embedded value': ['stats { tags.qty > QUERY }', true],
            'a class that is no entity at compile time and is not declared embedded, in an embedded value': ['stats { plain.qty > QUERY }', false],
    ].asImmutable()

    void "the call #receiver#function(#arguments) compared with the property of #path as a dotted path is #outcome"() {
        given:
        String body = DOTTED_PATHS[path][0].replace('QUERY', "${receiver}${function}(${arguments})")

        when:
        MultipleCompilationErrorsException error = null
        try {
            compileEntityInEmbedded(body)
        } catch (MultipleCompilationErrorsException e) {
            error = e
        }

        then:
        (error != null) == refused
        !refused || error.message.contains('inside the block of the embedded property')

        where:
        [path, function, receiver, arguments] << [DOTTED_PATHS.keySet().toList(), ['avg', 'max', 'sum', 'count'], ['', 'helpers.'], ['qty', '']].combinations()
        refused = DOTTED_PATHS[path][1] && receiver == '' && arguments == 'qty'
        outcome = refused ? 'refused' : 'compiled'
    }

    void "the call #receiver#function(#arguments) inside the block of #path is #outcome"() {
        given:
        String body = BLOCK_PATHS[path].replace('QUERY', "qty > ${receiver}${function}(${arguments})")

        when:
        MultipleCompilationErrorsException error = null
        try {
            compileEntityInEmbedded(body)
        } catch (MultipleCompilationErrorsException e) {
            error = e
        }

        then:
        (error != null) == refused
        !refused || error.message.contains('inside the block of the embedded property')
        !refused || error.message.contains("\"${innermostEmbedded}\"")

        where:
        [path, function, receiver, arguments] << [BLOCK_PATHS.keySet().toList(), ['avg', 'max', 'sum', 'count'], ['', 'helpers.'], ['qty', '']].combinations()
        refused = path in ['an embedded value', 'an embedded value in an entity in one', 'an embedded value in an entity',
                           'a collection that the class declares embedded, in an embedded value'] && receiver == '' && arguments == 'qty'
        innermostEmbedded = path in ['an embedded value', 'a collection that the class declares embedded, in an embedded value'] ? 'stats' : 'inner'
        outcome = refused ? 'refused' : 'compiled'
    }

    void "a class that is no entity at compile time and has no static embedded takes the aggregate in its block, as it is registered as an entity when the application runs"() {
        given:
        String name = nextName()

        when:
        new GroovyClassLoader().parseClass("""
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

class ${name}Category {
    Long id
    Long version
    Integer qty
}

@ApplyDetachedCriteriaTransform
@Entity
class ${name} {
    Integer qty
    ${name}Category category

    static query() {
        ${name}.where {
            category { ${query} }
        }
    }
}
""")

        then:
        noExceptionThrown()

        where:
        query << ['qty > avg(qty)', 'qty > max(qty)', 'qty > sum(qty)', 'qty > count(qty)']
    }

    void "a name the query declares or reads is not taken for the parameter of the generated closure: #kind #variable #position #function"() {
        given:
        String name = nextName()
        String aggregate = "qty > ${function}(qty)"
        String declare = declaration.declare.replace("N", variable)
        String use = "qty > ${variable}"
        String body = position == 'before' ? "${declare}\n${aggregate}\n${use}" : "${aggregate}\n${declare}\n${use}"
        String prefix = declaration.enclosing ? "def ${variable} = 4" : ''

        when:
        Class<?> compiled = new GroovyClassLoader().parseClass("""
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
@Entity
class ${name} {
    Integer qty

    static query() {
        ${prefix}
        ${name}.where {
            ${declaration.enclosing ? aggregate + '\n' + use : body}
        }
    }
}
""")

        then: 'the query compiles: the generated parameter has a name of its own'
        compiled != null

        where:
        [declaration, variable, position, function] << [
                [
                        [declare: 'def N = 4', enclosing: false],
                        [declare: 'def f = { N -> N }', enclosing: false],
                        [declare: 'def f = { x -> def N = 1 }', enclosing: false],
                        [declare: 'for (N in [1]) { }', enclosing: false],
                        [declare: 'try { } catch (Exception N) { }', enclosing: false],
                        [declare: "def b = 'x' instanceof String N", enclosing: false],
                        [declare: '', enclosing: true],
                ],
                ['$subquery', '$subquery$', 'subquery'],
                ['before', 'after'],
                ['avg', 'max', 'min', 'sum', 'count']
        ].combinations()
        kind = declaration.enclosing ? 'enclosing' : declaration.declare.startsWith('def N') ? 'local' : declaration.declare.take(8)
    }

    void "a name the @Where of a data service declares or reads is not taken for the generated parameter: #kind #variable #position #function"() {
        given:
        String name = nextName()
        String declare = declaration.declare.replace('N', variable)
        String aggregate = "qty > ${function}(qty)"
        String use = "qty > ${variable}"
        String body = declaration.parameter ? "${aggregate} && ${use}" : (position == 'before' ? "${declare}\n${aggregate}\n${use}" : "${aggregate}\n${declare}\n${use}")
        String parameter = declaration.parameter ? "Integer ${variable}" : ''
        when:
        Class<?> service = new GroovyClassLoader().parseClass("""
import grails.gorm.services.Service
import grails.gorm.services.Where
import grails.gorm.annotation.Entity

@Service(${name})
interface ${name}Service {

    @Where({
        ${body}
    })
    List<${name}> find(${parameter})
}

@Entity
class ${name} {
    Integer qty
}
""")

        then: 'the service compiles: the generated parameter has a name of its own'
        service.isInterface()

        where:
        [declaration, variable, position, function] << [
                [
                        [declare: 'def N = 4', parameter: false],
                        [declare: 'def f = { N -> N }', parameter: false],
                        [declare: 'def f = { x -> def N = 1 }', parameter: false],
                        [declare: 'for (N in [1]) { }', parameter: false],
                        [declare: 'try { } catch (Exception N) { }', parameter: false],
                        [declare: "def b = 'x' instanceof String N", parameter: false],
                        [declare: '', parameter: true],
                ],
                ['$subquery', '$subquery$', 'subquery'],
                ['before', 'after'],
                ['avg', 'max', 'min', 'sum', 'count']
        ].combinations()
        kind = declaration.parameter ? 'parameter' : declaration.declare.startsWith('def N') ? 'local' : declaration.declare.take(8)
    }
}
