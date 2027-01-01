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
package org.grails.datastore.gorm.neo4j

import grails.gorm.annotation.Entity
import org.apache.grails.data.neo4j.core.Neo4jGormDatastoreSpec
import spock.lang.Unroll

/**
 * Each job that a query hands to a class of its own, asked for through GORM queries only.
 */
class Neo4jQueryPublicApiSpec extends Neo4jGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(WiredAuthor, WiredBook)
    }

    void setup() {
        WiredAuthor austen = new WiredAuthor(name: 'Austen')
        austen.addToBooks(new WiredBook(title: 'Emma', pages: 400))
        austen.addToBooks(new WiredBook(title: 'Persuasion', pages: 200))
        austen.save(failOnError: true)
        WiredAuthor poe = new WiredAuthor(name: 'Poe')
        poe.addToBooks(new WiredBook(title: 'Ligeia', pages: 20))
        poe.save(flush: true, failOnError: true)
        manager.session.clear()
    }

    @Unroll
    void 'a criteria query with #name finds #titles'() {
        expect:
        WiredBook.createCriteria().list(criteria)*.title.sort() == titles

        where:
        name       | criteria                                                  || titles
        'eq'       | { eq('title', 'Emma') }                                   || ['Emma']
        'in'       | { 'in'('title', ['Emma', 'Ligeia']) }                     || ['Emma', 'Ligeia']
        'between'  | { between('pages', 100, 300) }                            || ['Persuasion']
        'like'     | { like('title', 'Per%') }                                 || ['Persuasion']
        'ilike'    | { ilike('title', 'em%') }                                 || ['Emma']
        'like with a wildcard inside'               | { like('title', 'P%sion') }  || ['Persuasion']
        'like in another case'                      | { like('title', 'p%sion') }  || []
        'ilike with a wildcard inside'              | { ilike('title', 'p%SION') } || ['Persuasion']
        'rlike'    | { rlike('title', 'Li.*') }                                || ['Ligeia']
        'or'       | { or { eq('title', 'Emma'); eq('title', 'Ligeia') } }     || ['Emma', 'Ligeia']
        'and'      | { and { gt('pages', 100); lt('pages', 300) } }            || ['Persuasion']
        'not'      | { not { eq('title', 'Emma') } }                           || ['Ligeia', 'Persuasion']
    }

    void 'a list is sorted, then skipped and limited'() {
        expect:
        WiredBook.list(sort: 'pages', order: 'desc', offset: 1, max: 1)*.title == ['Persuasion']
    }

    void 'each projection reads its own column, one row per result'() {
        expect:
        WiredBook.createCriteria().get { projections { count() } } == 3
        WiredBook.createCriteria().get { projections { max('pages') } } == 400
        WiredBook.createCriteria().list { projections { property('title'); property('pages') }; order('pages') } ==
                [['Ligeia', 20], ['Persuasion', 200], ['Emma', 400]]
    }

    void 'an association fetched with the query is loaded with it, and one that is not stays unloaded'() {
        when:
        WiredBook lazy = WiredBook.findByTitle('Emma')

        then:
        !manager.session.mappingContext.proxyHandler.isInitialized(lazy.author)

        when:
        manager.session.clear()
        WiredBook eager = WiredBook.createCriteria().get {
            eq('title', 'Emma')
            join('author')
        }

        then:
        manager.session.mappingContext.proxyHandler.isInitialized(eager.author)
        eager.author.name == 'Austen'
    }
}

@Entity
class WiredAuthor {

    String name

    static hasMany = [books: WiredBook]
}

@Entity
class WiredBook {

    String title
    Integer pages

    static belongsTo = [author: WiredAuthor]
}
