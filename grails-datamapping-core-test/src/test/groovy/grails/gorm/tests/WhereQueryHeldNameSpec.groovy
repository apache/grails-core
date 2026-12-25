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
package grails.gorm.tests

import java.lang.reflect.Modifier

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import spock.lang.AutoCleanup
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A where query may declare a variable that has the name of a call the transform writes, such as {@code eq} or
 * {@code or}, or the name {@code delegate}, and hand it to a closure in the query. The closure that the transform writes
 * for an {@code ||} or {@code &&} then holds that variable, and the class generator read the written {@code eq(...)} as a
 * call on it: the query failed with a MissingMethodException. The query is the one the source describes whatever the
 * variable is called, for every restriction the transform rewrites on either side of the operator.
 */
@Issue('https://github.com/apache/grails-core/issues/17177')
class WhereQueryHeldNameSpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(HeldNameBook, HeldNameAuthor)

    private static final String CONTROL = 'unrelated'

    private static final List<String> NAMES = [
        'eq', 'ne', 'gt', 'lt', 'ge', 'le', 'like', 'ilike', 'rlike', 'inList', 'between', 'isNull', 'isNotNull',
        'eqProperty', 'neProperty', 'gtProperty', 'ltProperty', 'geProperty', 'leProperty',
        'sizeEq', 'sizeNe', 'sizeGt', 'sizeLt', 'sizeGe', 'sizeLe', 'eqAll', 'gtAll', 'ltAll', 'geAll', 'leAll',
        'and', 'or', 'not', 'add', 'setAlias', 'createAlias', 'projections', 'avg', 'max', 'min', 'sum', 'countDistinct',
        'property', 'build', 'delegate', 'getDelegate', 'author', 'books', 'owner',
    ]

    private static final List<String> RESTRICTIONS = [
        "title == 'a'", "title != 'a'", 'pages > 1', 'pages < 9', 'pages >= 2', 'pages <= 8',
        "title ==~ 'a%'", "title =~ 'b%'", "title in ['a']", 'pages in 1..2', 'title == null', 'subtitle != null',
        'title == subtitle', 'title != subtitle', 'pages > sales', 'pages < sales', 'pages >= sales', 'pages <= sales',
        "author.name == 'a'", "!(title == 'a')", "lower(title) == 'a'", 'pages > avg(pages)',
    ]

    /** Where the variable is used: in a closure of the query, which makes the closure of the operator hold it. */
    private static final Map<String, Closure<String>> USES = [
        'the list of a restriction' : { String n -> "title in ['x'].collect { ${n} }" },
        'a closure called at once'  : { String n -> "title == { -> ${n} }()" },
        'a nested closure'          : { String n -> "title in [1].collect { [2].collect { ${n} } }.flatten()*.toString()" },
    ]

    private static Class<?> compile(String where) {
        new GroovyClassLoader(WhereQueryHeldNameSpec.classLoader).parseClass("""
import grails.gorm.tests.HeldNameBook
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
class HeldNameQueries {
    static find() { ${where} }
}
""")
    }

    private static Class<?> compileMembers(String members) {
        new GroovyClassLoader(WhereQueryHeldNameSpec.classLoader).parseClass("""
import grails.gorm.tests.HeldNameBook
import groovy.transform.CompileStatic
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
class HeldNameMembers {
    ${members}
}
""")
    }

    private static String describe(Object value) {
        if (value instanceof AbstractDetachedCriteria) {
            String path = value.hasProperty('associationPath') ? "${value.associationPath}" : ''
            return "${value.getClass().simpleName}${path}${value.criteria.collect { describe(it) }}${value.projections.collect { describe(it) }}"
        }
        if (value instanceof Query.Junction) {
            return "${value.getClass().simpleName}${value.criteria.collect { describe(it) }}"
        }
        if (value instanceof Query.Criterion || value instanceof Query.Projection) {
            List<String> fields = []
            for (Class<?> type = value.getClass(); type != Object; type = type.superclass) {
                type.declaredFields.findAll { !Modifier.isStatic(it.modifiers) && !it.synthetic && it.name != 'metaClass' }.each {
                    it.accessible = true
                    fields << "${it.name}=${describe(it.get(value))}".toString()
                }
            }
            return "${value.getClass().simpleName}${fields.sort()}"
        }
        if (value instanceof Collection) {
            return "${value.collect { describe(it) }}"
        }
        if (value instanceof Closure) {
            return 'closure'
        }
        String.valueOf(value)
    }

    private static String queryWith(String name, String body) {
        describe(compile("HeldNameBook.where { def ${name} = 'a'; ${body} }").find())
    }

    private static String outcome(String name, String body) {
        try {
            queryWith(name, body)
        }
        catch (Throwable e) {
            "${e.getClass().simpleName}: ${e.message?.readLines()?.take(2)?.join(' ')}".toString()
        }
    }

    @Unroll
    void "#restriction #operator a closure that uses a variable is unchanged by the name of the variable (#use)"() {
        given: 'the names the source of the query does not write itself'
        String body = "(${restriction}) ${operator} ${USES[use].call('NAME')}"
        List<String> names = NAMES.findAll { !(body =~ /\b${it}\b/) }
        String expected = queryWith(CONTROL, body.replace('NAME', CONTROL))

        when:
        Map<String, String> changed = names.collectEntries { String name ->
            String actual = outcome(name, body.replace('NAME', name))
            actual == expected.replace(CONTROL, name) || actual == expected ? [:] : [(name): actual]
        } as Map<String, String>

        then:
        expected.contains('[')
        !expected.startsWith('DetachedCriteria[][]')
        changed == [:]

        where:
        [restriction, operator, use] << [RESTRICTIONS, ['||', '&&'], USES.keySet().toList()].combinations()
    }

    @Unroll
    void "a restriction on an association is unchanged by a variable named #name declared in the query"() {
        given:
        String body = "author.name == 'a'; title == 'b'"

        expect:
        outcome(name, body) == outcome(CONTROL, body)

        where:
        name << ['delegate', 'eq', 'author', 'getDelegate']
    }

    @Unroll
    void "a variable of the method that the query holds is unchanged by its name, #name, beside #restriction"() {
        given:
        String body = "(${restriction}) || title in ['x'].collect { NAME }"
        String expected = describe(compileMembers("static find() { def ${CONTROL} = 'a'; HeldNameBook.where { ${body.replace('NAME', CONTROL)} } }").find())

        expect:
        expected.contains('[')
        describe(compileMembers("static find() { def ${name} = 'a'; HeldNameBook.where { ${body.replace('NAME', name)} } }").find()) == expected

        where:
        [name, restriction] << [['eq', 'ne', 'gt', 'inList', 'or', 'and', 'not', 'delegate', 'author', 'add'],
                                ["title == 'a'", "author.name == 'a'", "title != 'a'", 'pages > 1']].combinations()
    }

    void "a variable named getDelegate beside the variable a query holds is a compile error on that query only"() {
        when:
        compileMembers("""
            static fine() { HeldNameBook.where { title == 'a' || title == 'b' } }
            static clash() { HeldNameBook.where { def getDelegate = 'a'; def eq = 'a'; title == 'a' || title in ['x'].collect { [eq, getDelegate] } } }
        """)

        then:
        MultipleCompilationErrorsException e = thrown()
        e.errorCollector.errorCount == 1
        e.message.contains('getDelegate')
        e.message.contains('rename one of them')
    }

    @Unroll
    void "a #kind named #name in the query is unchanged by its name"() {
        given:
        Closure<String> body = { String n -> "HeldNameBook.where { ${kind == 'for variable' ? "for (${n} in [1]) { title == 'a' }" : kind == 'catch variable' ? "try { title == 'a' } catch (Exception ${n}) { }" : "title == 'a' || title in [1].collect { ${n} -> ${n} }"} }" }
        String expected = describe(compileMembers("static find() { ${body.call(CONTROL)} }").find())

        expect:
        expected.contains('[')
        describe(compileMembers("static find() { ${body.call(name)} }").find()) == expected

        where:
        [kind, name] << [['for variable', 'catch variable', 'closure parameter'], ['eq', 'ne', 'inList', 'or', 'delegate', 'author']].combinations()
    }

    void "the compile error of a clash names the line of the call"() {
        when:
        compileMembers("""
            static fine() { HeldNameBook.where { title == 'a' } }
            static clash() {
                HeldNameBook.where { def getDelegate = 'a'; def eq = 'a'; title == 'a' || title in ['x'].collect { [eq, getDelegate] } }
            }
        """)

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message =~ /\.groovy: [1-9]\d*: A where query cannot use a variable named eq/
    }

    void "a statically compiled query is unchanged by a variable named eq that it holds"() {
        given:
        String body = "(title == 'a') || title in ['x'].collect { NAME }"
        String expected = describe(compileMembers("@CompileStatic static find() { def ${CONTROL} = 'a'; HeldNameBook.where { ${body.replace('NAME', CONTROL)} } }").find())

        expect:
        describe(compileMembers("@CompileStatic static find() { def eq = 'a'; HeldNameBook.where { ${body.replace('NAME', 'eq')} } }").find()) == expected
    }
}

@Entity
class HeldNameAuthor {
    String name
}

@Entity
class HeldNameBook {
    String title
    String subtitle
    Integer pages
    Integer sales
    HeldNameAuthor author
}
