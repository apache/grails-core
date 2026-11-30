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

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A where query reads the value that a variable around it has, wherever the rewritten query puts the comparison that
 * uses it: in an or, an and, a negation, or an association block, with the variable declared in the method, passed to it,
 * or declared in the query.
 */
@Issue('https://github.com/apache/grails-core/issues/17177')
class WhereQueryCapturedVariableSpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(CapturedAuthor, CapturedBook)

    private static final Map<String, String> QUERIES = [
        'an or'                   : 'CapturedBook.where { title == wanted || pages == 3 }',
        'an and'                  : 'CapturedBook.where { title == wanted && pages == 1 }',
        'an and inside an or'     : 'CapturedBook.where { (title == wanted && pages == 1) || pages == 3 }',
        'a negation'              : 'CapturedBook.where { !(title == wanted) }',
        'a negation inside an or' : 'CapturedBook.where { pages == 3 || !(title != wanted) }',
        'an association in an or' : 'CapturedBook.where { author { name == wanted } || pages == 3 }',
    ]

    private static final Map<String, String> HOLDERS = [
        'declared in the method'       : 'static List find() { String wanted = \'a\'; QUERY.list()*.title }',
        'passed to the method'         : 'static List find(String wanted = \'a\') { QUERY.list()*.title }',
        'declared around a closure'    : 'static List find() { String wanted = \'a\'; def run = { -> QUERY.list()*.title }; run() }',
        'declared before it changes'   : 'static List find() { String wanted = \'b\'; wanted = \'a\'; QUERY.list()*.title }',
    ]

    void setup() {
        datastore.clearData()
        CapturedBook.withNewSession {
            def a = new CapturedAuthor(name: 'a').save(flush: true, failOnError: true)
            def b = new CapturedAuthor(name: 'b').save(flush: true, failOnError: true)
            new CapturedBook(title: 'a', pages: 1, author: a).save(flush: true, failOnError: true)
            new CapturedBook(title: 'b', pages: 2, author: b).save(flush: true, failOnError: true)
            new CapturedBook(title: 'c', pages: 3, author: b).save(flush: true, failOnError: true)
        }
    }

    private static Class<?> compile(String annotation, String member) {
        new GroovyClassLoader(WhereQueryCapturedVariableSpec.classLoader).parseClass("""
import grails.gorm.tests.CapturedBook
import groovy.transform.CompileStatic
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform

${annotation}
@ApplyDetachedCriteriaTransform
class CapturedHolder {
    ${member}
}
""")
    }

    @Unroll
    void 'a #compilation where query with #shape reads a variable #holder'() {
        given:
        Class<?> type = compile(compilation == 'dynamic' ? '' : '@CompileStatic', HOLDERS[holder].replace('QUERY', QUERIES[shape]))

        expect:
        CapturedBook.withNewSession { type.find().sort() } == rows

        where:
        [compilation, holder, row] << [['dynamic', 'statically compiled'], HOLDERS.keySet().toList(), [
            ['an or', ['a', 'c']],
            ['an and', ['a']],
            ['an and inside an or', ['a', 'c']],
            ['a negation', ['b', 'c']],
            ['a negation inside an or', ['a', 'c']],
            ['an association in an or', ['a', 'c']],
        ]].combinations()
        shape = row[0]
        rows = row[1]
    }

    @Unroll
    void 'a #compilation where query holding a closure that #uses keeps its rows'() {
        given:
        Class<?> type = compile(compilation == 'dynamic' ? '' : '@CompileStatic',
                "static List find() { String wanted = 'a'; ${query}.list()*.title }")

        expect:
        CapturedBook.withNewSession { type.find().sort() } == rows

        where:
        [compilation, row] << [['dynamic', 'statically compiled'], [
            ['uses its implicit parameter', "CapturedBook.where { title in ['a'].collect { it } || pages == 3 }", ['a', 'c']],
            ['uses its implicit parameter beside a variable', "CapturedBook.where { title in [wanted].collect { it.toString() } && pages == 1 }", ['a']],
            ['reads a variable in a parameter default only', "CapturedBook.where { def pick = { String x = wanted -> x }; title == pick() || pages == 3 }", ['a', 'c']],
            ['reads a variable in a nested closure', "CapturedBook.where { title in ['x'].collect { wanted } || pages == 3 }", ['a', 'c']],
            ['declares a variable in a block', "CapturedBook.where { def pick = { -> if (true) { String y = 'a'; return { -> y }.call() } }; title == pick() || pages == 3 }", ['a', 'c']],
        ]].combinations()
        uses = row[0]
        query = row[1]
        rows = row[2]
    }

    @Unroll
    void 'a #compilation where query with #shape keeps its rows'() {
        given:
        Class<?> type = compile(compilation == 'dynamic' ? '' : '@CompileStatic', "static List find() { ${query}.list()*.title }")

        expect:
        CapturedBook.withNewSession { type.find().sort() } == rows

        where:
        [compilation, row] << [['dynamic'], [
            ['an association compared with a call that uses it', "CapturedBook.where { author.name in ['a'].collect { it.toString() } }", ['a']],
            ['it inside an association block', "CapturedBook.where { author { String.valueOf(it)\n name == 'a' } }", ['a']],
            ['a closure that reads it inside an or', "CapturedBook.where { pages in [3, 4].findAll { n -> it == null } || title == 'a' }", ['a', 'c']],
            ['it in a junction inside a junction', "CapturedBook.where { title == 'a' || (pages > 1 && id == it?.id) }", ['a']],
        ]].combinations()
        shape = row[0]
        query = row[1]
        rows = row[2]
    }

    @Unroll
    void 'a where query with #shape reads a variable that it declares'() {
        given:
        Class<?> type = compile('', "static List find() { ${query}.list()*.title }")

        expect:
        CapturedBook.withNewSession { type.find().sort() } == rows

        where:
        shape      | query                                                                                  || rows
        'an or'    | "CapturedBook.where { def wanted = 'a'; title == wanted || pages == 3 }"                || ['a', 'c']
        'an and'   | "CapturedBook.where { def wanted = 'a'; title == wanted && pages == 1 }"                || ['a']
        'a negation inside an or' | "CapturedBook.where { def wanted = 'a'; pages == 3 || !(title != wanted) }" || ['a', 'c']
    }
}

@Entity
class CapturedAuthor {
    String name
}

@Entity
class CapturedBook {
    String title
    Integer pages
    CapturedAuthor author
}
