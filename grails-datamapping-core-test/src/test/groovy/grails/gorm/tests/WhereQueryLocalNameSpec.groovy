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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A method that holds a where query may name a variable or a parameter as the transform names a call it writes, such as
 * {@code eq}, {@code or} or {@code delegate}. The query is still the one the source describes: the name of a variable
 * around a where query does not change its restrictions.
 */
@Issue('https://github.com/apache/grails-core/issues/17177')
class WhereQueryLocalNameSpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(LocalNameBook, LocalNameAuthor)

    private static final List<String> CONTROL = ['unrelated']

    /** Every name the transform writes into a where query as a call or as a variable. */
    private static final List<String> NAMES = [
        'eq', 'ne', 'gt', 'lt', 'ge', 'le', 'like', 'ilike', 'rlike', 'inList', 'between', 'isNull', 'isNotNull',
        'eqProperty', 'neProperty', 'gtProperty', 'ltProperty', 'geProperty', 'leProperty',
        'sizeEq', 'sizeNe', 'sizeGt', 'sizeLt', 'sizeGe', 'sizeLe', 'eqAll', 'gtAll', 'ltAll', 'geAll', 'leAll',
        'and', 'or', 'not', 'add', 'setAlias', 'createAlias', 'projections', 'avg', 'max', 'min', 'sum', 'countDistinct',
        'property', 'build', 'delegate', 'author', 'books',
    ]

    private static final Map<String, List<String>> QUERIES = [
        'an equality'                  : ['LocalNameBook', "title == 'a'"],
        'an inequality'                : ['LocalNameBook', "title != 'a'"],
        'greater and less'             : ['LocalNameBook', 'pages > 1; pages < 9; pages >= 2; pages <= 8'],
        'like and ilike'               : ['LocalNameBook', "title ==~ 'a%'; title =~ 'b%'"],
        'rlike'                        : ['LocalNameBook', 'title ==~ ~/a.*/'],
        'in a list and in a range'     : ['LocalNameBook', "title in ['a']; pages in 1..2"],
        'null and not null'            : ['LocalNameBook', 'title == null; subtitle != null'],
        'two properties'               : ['LocalNameBook', 'title == subtitle; title != subtitle; pages > sales; pages < sales; pages >= sales; pages <= sales'],
        'the size of a collection'     : ['LocalNameAuthor', 'books.size() == 1; books.size() != 2; books.size() > 3; books.size() < 4; books.size() >= 5; books.size() <= 6'],
        'a negation'                   : ['LocalNameBook', "!(title == 'a')"],
        'either of two'                : ['LocalNameBook', "title == 'a' || pages > 1"],
        'both of two'                  : ['LocalNameBook', "title == 'a' && pages > 1"],
        'a function'                   : ['LocalNameBook', "lower(title) == 'a'"],
        'a property of an association' : ['LocalNameBook', "author.name == 'a'"],
        'an association block'         : ['LocalNameBook', "author { name == 'a' }"],
        'an aggregate'                 : ['LocalNameBook', 'pages > avg(pages)'],
        'every value of a property'    : ['LocalNameBook', 'pages >= property(sales)'],
        'a restricted aggregate'       : ['LocalNameBook', "pages > max(pages).of { title == 'a' }"],
        'an alias of the class'        : ['LocalNameBook', "def b = LocalNameBook; title == 'a' || exists(LocalNameAuthor.where { name == b.title }.property('name'))"],
        'an alias of an association'   : ['LocalNameBook', "def w = author; w.name == 'a'"],
    ]

    private static final Map<String, Closure<String>> HOLDERS = [
        'a variable of the method'       : { String name, String q -> "static find() { String ${name} = 'unused'; ${q} }" },
        'a parameter of the method'      : { String name, String q -> "static find() { search('unused') }\n    static search(String ${name}) { ${q} }" },
        'a parameter of a closure'       : { String name, String q -> "static find() { def run = { String ${name} -> ${q} }; run('unused') }" },
        'a variable, statically compiled': { String name, String q -> "@CompileStatic\n    static find() { String ${name} = 'unused'; ${q} }" },
        'a variable of a constructor'    : { String name, String q -> "def found\n    LocalNameQueries() { String ${name} = 'unused'; found = ${q} }\n    static find() { new LocalNameQueries().found }" },
        'a variable of an initializer block': { String name, String q -> "def found\n    { String ${name} = 'unused'; found = ${q} }\n    static find() { new LocalNameQueries().found }" },
        'a variable of a closure field'  : { String name, String q -> "private Closure run = { -> String ${name} = 'unused'; ${q} }\n    static find() { new LocalNameQueries().run.call() }" },
        'a variable of a method, beside a where query in an initializer block': { String name, String q -> "{ def other = ${q} }\n    static find() { String ${name} = 'unused'; ${q} }" },
        'a parameter of a method of an anonymous class': { String name, String q -> "static find() { new Object() { def search(String ${name}) { ${q} } }.search('unused') }" },
        'a variable of an initializer block of an anonymous class': { String name, String q -> "static find() { new Object() { def found\n { String ${name} = 'unused'; found = ${q} } }.found }" },
        'a variable of a method of a nested class': { String name, String q -> "static class Helper { static search() { String ${name} = 'unused'; ${q} } }\n    static find() { Helper.search() }" },
        'a variable of a transactional method': { String name, String q -> "@Transactional\n    def search() { String ${name} = 'unused'; ${q} }\n    static find() { new LocalNameQueries().search() }" },
        'a parameter of a read only method': { String name, String q -> "@ReadOnly\n    def search(String ${name}) { ${q} }\n    static find() { new LocalNameQueries().search('unused') }" },
    ]

    /** Queries that static compilation rejects with any variable name, as it did before the transform scoped them again. */
    private static final List<String> NOT_STATICALLY_COMPILED = ['a restricted aggregate', 'an alias of the class', 'an alias of an association']

    /** Queries that use the value of a variable that is named like a call or a variable the transform writes for them. */
    private static final Map<String, List<String>> QUERIES_USING_A_VARIABLE = [
        'an equality'                  : ['LocalNameBook', 'eq', 'title == VALUE'],
        'an inequality'                : ['LocalNameBook', 'ne', 'title != VALUE'],
        'greater than'                 : ['LocalNameBook', 'gt', 'title > VALUE'],
        'less than'                    : ['LocalNameBook', 'lt', 'title < VALUE'],
        'greater or equal'             : ['LocalNameBook', 'ge', 'title >= VALUE'],
        'less or equal'                : ['LocalNameBook', 'le', 'title <= VALUE'],
        'like'                         : ['LocalNameBook', 'like', 'title ==~ VALUE'],
        'ilike'                        : ['LocalNameBook', 'ilike', 'title =~ VALUE'],
        'a list'                       : ['LocalNameBook', 'inList', 'title in [VALUE]'],
        'a range'                      : ['LocalNameBook', 'between', 'title in VALUE..VALUE'],
        'either of two'                : ['LocalNameBook', 'or', "title == VALUE || title == 'b'"],
        'either of two, compared'      : ['LocalNameBook', 'eq', "title == VALUE || title == 'b'"],
        'both of two'                  : ['LocalNameBook', 'and', "title == VALUE && title == 'b'"],
        'a negation'                   : ['LocalNameBook', 'not', '!(title == VALUE)'],
        'a negated comparison'         : ['LocalNameBook', 'eq', '!(title == VALUE)'],
        'a function'                   : ['LocalNameBook', 'add', 'lower(title) == VALUE'],
        'a property of an association' : ['LocalNameBook', 'eq', 'author.name == VALUE'],
        'a value named delegate, compared' : ['LocalNameBook', 'delegate', 'title == VALUE'],
        'a value named delegate, of an association' : ['LocalNameBook', 'delegate', 'author.name == VALUE'],
        'a value named delegate, in an association block' : ['LocalNameBook', 'delegate', 'author { name == VALUE }'],
        'an association block'         : ['LocalNameBook', 'eq', 'author { name == VALUE }'],
        'the size of a collection'     : ['LocalNameAuthor', 'sizeEq', 'books.size() == VALUE.size()'],
    ]

    @Unroll
    void '#query that uses a variable named like a call it writes is unchanged, in #holder'() {
        given:
        def (String domain, String name, String body) = QUERIES_USING_A_VARIABLE[query]
        Closure<String> source = { String variable -> HOLDERS[holder].call(variable, "${domain}.where { ${body.replace('VALUE', variable)} }".toString()) }

        expect:
        describe(compile(source('unrelated')).find()) == describe(compile(source('unrelated2')).find())
        describe(compile(source(name)).find()) == describe(compile(source('unrelated')).find())

        where:
        [query, holder] << [QUERIES_USING_A_VARIABLE.keySet().toList(), HOLDERS.keySet().toList()].combinations()
    }

    private static Class<?> compile(String holder) {
        new GroovyClassLoader(WhereQueryLocalNameSpec.classLoader).parseClass("""
import grails.gorm.tests.LocalNameAuthor
import grails.gorm.tests.LocalNameBook
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional
import groovy.transform.CompileStatic
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

@ApplyDetachedCriteriaTransform
class LocalNameQueries {
    ${holder}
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

    private String queryWith(String name, String holder, String query) {
        List<String> parts = QUERIES[query]
        String where = "${parts[0]}.where { ${parts[1]} }"
        def criteria = compile(HOLDERS[holder].call(name, where)).find()
        describe(criteria)
    }

    @Unroll
    void "#query is unchanged by the name of #holder"() {
        given: 'the names that the source of the query does not write itself'
        List<String> names = NAMES.findAll { !(QUERIES[query][1] =~ /\b${it}\b/) }
        String expected = queryWith(CONTROL[0], holder, query)

        when:
        Map<String, String> changed = names.collectEntries { String name ->
            String actual
            try {
                actual = queryWith(name, holder, query)
            }
            catch (Throwable e) {
                actual = "${e.getClass().simpleName}: ${e.message?.readLines()?.take(2)?.join(' ')}".toString()
            }
            actual == expected ? [:] : [(name): actual]
        } as Map<String, String>

        then:
        expected.contains('[')
        !expected.startsWith('DetachedCriteria[][]')
        changed == [:]

        where:
        [query, holder] << [QUERIES.keySet().toList(), HOLDERS.keySet().toList()].combinations().findAll { String q, String h ->
            !(h.endsWith('statically compiled') && q in NOT_STATICALLY_COMPILED)
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/17209')
    @Unroll
    void "a data service @Where method with a parameter named #name finds the same rows, with #query"() {
        given:
        datastore.clearData()
        LocalNameBook.withNewSession {
            def author = new LocalNameAuthor(name: 'a').save(flush: true, failOnError: true)
            new LocalNameBook(title: 'a', subtitle: 'x', pages: 1, sales: 1, author: author).save(flush: true, failOnError: true)
            new LocalNameBook(title: 'b', subtitle: 'x', pages: 5, sales: 1, author: author).save(flush: true, failOnError: true)
        }

        expect:
        findThroughService(name, query) == findThroughService('wanted', query)
        findThroughService('wanted', query)

        where:
        [name, query] << [['eq', 'ne', 'or', 'and', 'not', 'add', 'build', 'inList', 'find'],
                          ['title == VALUE', 'title != VALUE', "title == VALUE || title == 'b'", "title == VALUE && pages == 1",
                           "!(title == VALUE)", 'title in [VALUE]', 'author.name == VALUE', 'author { name == VALUE }']].combinations()
    }

    void "a data service @Where method calls a closure parameter that its query calls"() {
        given:
        datastore.clearData()
        LocalNameBook.withNewSession {
            def author = new LocalNameAuthor(name: 'a').save(flush: true, failOnError: true)
            new LocalNameBook(title: 'a', subtitle: 'x', pages: 1, sales: 1, author: author).save(flush: true, failOnError: true)
        }
        def service = service('title == wanted()', 'Closure wanted')

        expect:
        service.find({ -> 'a' })*.title == ['a']
    }

    private List<String> findThroughService(String name, String query) {
        service(query.replace('VALUE', name), "String ${name}").find('a')*.title.sort()
    }

    private Object service(String query, String parameter) {
        GroovyClassLoader loader = new GroovyClassLoader(WhereQueryLocalNameSpec.classLoader)
        loader.parseClass("""
import grails.gorm.services.Service
import grails.gorm.services.Where
import grails.gorm.tests.LocalNameBook

@Service(LocalNameBook)
interface LocalNameFinder {
    @Where({ ${query} })
    List<LocalNameBook> find(${parameter})
}
""")
        def service = loader.loadClass('$LocalNameFinderImplementation').getDeclaredConstructor().newInstance()
        service.datastore = datastore
        service
    }

    @Unroll
    void "a where query finds its rows in a method with a variable named #name"() {
        given:
        datastore.clearData()
        LocalNameBook.withNewSession {
            def author = new LocalNameAuthor(name: 'a').save(flush: true, failOnError: true)
            new LocalNameBook(title: 'a', subtitle: 'x', pages: 1, sales: 1, author: author).save(flush: true, failOnError: true)
            new LocalNameBook(title: 'b', subtitle: 'x', pages: 5, sales: 1, author: author).save(flush: true, failOnError: true)
        }
        Class<?> type = compile("static find() { String ${name} = 'unused'; LocalNameBook.where { title == 'a' }.list()*.title }")

        expect:
        type.find() == ['a']

        where:
        name << ['eq', 'delegate', 'add']
    }
}

@Entity
class LocalNameAuthor {
    String name
    static hasMany = [books: LocalNameBook]
}

@Entity
class LocalNameBook {
    String title
    String subtitle
    Integer pages
    Integer sales
    LocalNameAuthor author
}
