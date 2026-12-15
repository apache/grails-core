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

import spock.lang.Issue

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * A criteria query sorted by a property of an association, with the books of one author tied on that sort, orders those
 * books by the default sort of the mapping, so every page of a paged list is exact: a book is on one page and none is left out.
 * A map of sort properties is paged by the criteria builder as 7.0.x does, which is not covered here.
 */
@Issue('https://github.com/apache/grails-core/issues/17052')
class PagedSortKeepsDefaultSortHibernateSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([PsAuthor, PsBook])
    }

    private void seed() {
        PsAuthor first = new PsAuthor(name: 'amy', active: true).save(failOnError: true)
        PsAuthor second = new PsAuthor(name: 'bea', active: true).save(failOnError: true)
        new PsBook(title: 'b1', author: first).save(failOnError: true)
        new PsBook(title: 'b2', author: second).save(failOnError: true)
        new PsBook(title: 'b3', author: second).save(failOnError: true)
        new PsBook(title: 'b4', author: first).save(flush: true, failOnError: true)
        manager.session.clear()
    }

    void 'every page of a criteria list sorted by an association is exact, at offset #offset'() {
        given:
        seed()

        when:
        List<String> page = PsBook.createCriteria().list(sort: 'author.name', max: 1, offset: offset) {
            author {
                eq('active', true)
            }
        }*.title

        then:
        page == [expected]

        where:
        offset || expected
        0      || 'b1'
        1      || 'b4'
        2      || 'b2'
        3      || 'b3'
    }

    void 'a criteria list sorted by an association without a page orders the tied books by the default sort, with #form'() {
        given:
        seed()

        expect:
        PsBook.createCriteria().list(sort: sort) {
            author {
                eq('active', true)
            }
        }*.title == ['b1', 'b4', 'b2', 'b3']

        where:
        form     | sort
        'string' | 'author.name'
        'map'    | ['author.name': 'asc']
    }
}

@Entity
class PsAuthor {
    String name
    boolean active
}

@Entity
class PsBook {
    String title
    PsAuthor author

    static mapping = {
        sort 'title'
    }
}
