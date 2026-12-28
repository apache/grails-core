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
import grails.gorm.hibernate.HibernateEntity

class HqlSelectResultTypeSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(HqlResultTypeAuthor, HqlResultTypeBook)
    }

    void setup() {
        HqlResultTypeAuthor austen = new HqlResultTypeAuthor(name: 'Austen').save(failOnError: true)
        HqlResultTypeAuthor tolkien = new HqlResultTypeAuthor(name: 'Tolkien').save(failOnError: true)
        new HqlResultTypeBook(title: 'Emma', author: austen).save(failOnError: true)
        new HqlResultTypeBook(title: 'Persuasion', author: austen).save(failOnError: true)
        new HqlResultTypeBook(title: 'The Hobbit', author: tolkien).save(failOnError: true, flush: true)
    }

    void 'executeQuery returns the entities of a joined alias in the select clause'() {
        when:
        List authors = HqlResultTypeBook.executeQuery(
                'select distinct a from HqlResultTypeBook b join b.author a order by a.name')

        then:
        authors*.name == ['Austen', 'Tolkien']
        authors.every { it instanceof HqlResultTypeAuthor }
    }

    void 'executeQuery with parameters returns the entity of a joined alias in the select clause'() {
        when:
        List authors = HqlResultTypeBook.executeQuery(
                'select a from HqlResultTypeBook b join b.author a where b.title = :title', [title: 'The Hobbit'])

        then:
        authors.size() == 1
        authors[0] instanceof HqlResultTypeAuthor
        authors[0].name == 'Tolkien'
    }

    void 'a select of the root alias or a property still returns entities or values'() {
        expect:
        HqlResultTypeBook.executeQuery('select b from HqlResultTypeBook b order by b.title')*.title == ['Emma', 'Persuasion', 'The Hobbit']
        HqlResultTypeBook.executeQuery('select b.title from HqlResultTypeBook b order by b.title') == ['Emma', 'Persuasion', 'The Hobbit']
        HqlResultTypeBook.executeQuery('select distinct b.author from HqlResultTypeBook b')*.name.sort() == ['Austen', 'Tolkien']
    }

    void 'a native query selecting all columns still returns entities'() {
        when:
        List books = HqlResultTypeBook.findAllWithSql('select * from hql_result_type_book order by title')

        then:
        books*.title == ['Emma', 'Persuasion', 'The Hobbit']
        books.every { it instanceof HqlResultTypeBook }
    }

    void 'executeQuery infers scalar results from a parenthesized root query: #hql'() {
        expect:
        List results = HqlResultTypeBook.executeQuery(hql)
        results.sort() == expected
        results.every { resultType.isInstance(it) }

        where:
        hql                                                                                                                   | expected                                                | resultType
        '(select b.title from HqlResultTypeBook b)'                                                                            | ['Emma', 'Persuasion', 'The Hobbit']                      | String
        '((select b.title from HqlResultTypeBook b))'                                                                          | ['Emma', 'Persuasion', 'The Hobbit']                      | String
        '( select b.title from HqlResultTypeBook b )'                                                                          | ['Emma', 'Persuasion', 'The Hobbit']                      | String
        "(select b.title from HqlResultTypeBook b where b.title <> ')')"                                                       | ['Emma', 'Persuasion', 'The Hobbit']                      | String
        '(/* ignore ) and ( */ select b.title from HqlResultTypeBook b)'                                                       | ['Emma', 'Persuasion', 'The Hobbit']                      | String
        '(select b.title from HqlResultTypeBook b where b.author.id in (select a.id from HqlResultTypeAuthor a))'               | ['Emma', 'Persuasion', 'The Hobbit']                      | String
        '(select b.title from HqlResultTypeBook b) union (select a.name from HqlResultTypeAuthor a)'                             | ['Austen', 'Emma', 'Persuasion', 'The Hobbit', 'Tolkien']  | String
        "(select b.title from HqlResultTypeBook b) union select 'extra' from HqlResultTypeBook"                                   | ['Emma', 'Persuasion', 'The Hobbit', 'extra']              | String
    }

    void 'executeQuery reads the result type past comments and common table expressions'() {
        expect:
        HqlResultTypeBook.executeQuery(hql).sort() == ['Emma', 'Persuasion', 'The Hobbit']

        where:
        hql << [
            '/* titles */ (select b.title from HqlResultTypeBook b)',
            '(/* titles */ (select b.title from HqlResultTypeBook b))',
            'with recent as (select b.title as title from HqlResultTypeBook b) (select r.title from recent r)',
            'WITH recent AS (select b.title as title from HqlResultTypeBook b), ' +
                'titles AS (select r.title as title from recent r) /* ( */ (select t.title from titles t)'
        ]
    }

    void 'a parenthesized union can select a different root entity from the calling domain'() {
        when:
        List authors = HqlResultTypeBook.executeQuery(
                '(select a from HqlResultTypeAuthor a) union select a from HqlResultTypeBook b join b.author a')

        then:
        authors.every { it instanceof HqlResultTypeAuthor }
        authors*.name.sort() == ['Austen', 'Tolkien']
    }

    void 'a scalar select without a space before its expression retains its type across a union'() {
        when:
        List results = HqlResultTypeBook.executeQuery(
                "(select(b.title) from HqlResultTypeBook b) union select 'Green' from HqlResultTypeBook b"
        )

        then:
        results.sort() == ['Emma', 'Green', 'Persuasion', 'The Hobbit']
        results.every { it instanceof String }
    }

    void 'executeQuery retains both scalar union operands after SELECT separators'() {
        given:
        String hql = '(select' + separator +
                "b.title from HqlResultTypeBook b) union select 'Green' from HqlResultTypeBook b"

        when:
        List results = HqlResultTypeBook.executeQuery(hql)

        then:
        results.sort() == ['Emma', 'Green', 'Persuasion', 'The Hobbit']
        results.every { it instanceof String }

        where:
        separator << [
            '/*titles*/ ',
            '/*titles*/',
            '\t',
            '\r\n',
            '\n',
            '\r',
            '/*first*//*second*/',
            '/*first*/\t/*second*/\r\n',
            '/* ), from ignored, select x */ ',
            ' /*titles*/ '
        ]
    }

    void 'executeQuery retains both scalar union operands after trailing SELECT separators'() {
        given:
        String hql = '(from HqlResultTypeBook b select' + separator +
                "b.title) union select 'Green' from HqlResultTypeBook b"

        when:
        List results = HqlResultTypeBook.executeQuery(hql)

        then:
        results.sort() == ['Emma', 'Green', 'Persuasion', 'The Hobbit']
        results.every { it instanceof String }

        where:
        separator << [
            '/*titles*/ ',
            '/*titles*/',
            '\t',
            '\r\n',
            ' /*titles*/ '
        ]
    }

    void 'executeQuery infers mixed-case and CTE parenthesized SELECT after comments'() {
        when:
        List results = HqlResultTypeBook.executeQuery(hql)

        then:
        results.sort() == ['Emma', 'Green', 'Persuasion', 'The Hobbit']
        results.every { it instanceof String }

        where:
        hql << [
            "(SeLeCt/*titles*/ b.title from HqlResultTypeBook b) union select 'Green' from HqlResultTypeBook b",
            "with recent as (select b.title as title from HqlResultTypeBook b) " +
                "(select/*titles*/ r.title from recent r) union select 'Green' from HqlResultTypeBook b"
        ]
    }

    void 'parenthesized root queries retain entity aggregate and tuple results'() {
        expect:
        HqlResultTypeBook.executeQuery('(select b from HqlResultTypeBook b order by b.title)')*.title == ['Emma', 'Persuasion', 'The Hobbit']
        HqlResultTypeBook.executeQuery('(select count(b) from HqlResultTypeBook b)') == [3L]
        HqlResultTypeBook.executeQuery('(select b.title, b.author.name from HqlResultTypeBook b order by b.title)')
                .collect { it as List } == [['Emma', 'Austen'], ['Persuasion', 'Austen'], ['The Hobbit', 'Tolkien']]
    }

    void 'executeQuery infers a scalar from a parenthesized query followed by limit'() {
        when:
        List results = HqlResultTypeBook.executeQuery('(select b.title from HqlResultTypeBook b) limit 1')

        then:
        results.size() == 1
        results[0] instanceof String
        ['Emma', 'Persuasion', 'The Hobbit'].contains(results[0])
    }
}

@Entity
class HqlResultTypeAuthor {

    String name
}

@Entity
class HqlResultTypeBook implements HibernateEntity<HqlResultTypeBook> {

    String title
    HqlResultTypeAuthor author
}
