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
package grails.gorm

import spock.lang.AutoCleanup
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * Exercises {@code list}, {@code get}, {@code count} and the boolean value of a {@link DetachedCriteria} against a
 * real {@link SimpleMapDatastore}.
 */
class DetachedCriteriaQueryExecutionSpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(DetachedCriteriaExecutionBook)

    void setup() {
        ['Alpha', 'Beta', 'Gamma'].each {
            DetachedCriteriaExecutionBook.newInstance(title: it, genre: 'novel').save(flush: true)
        }
        DetachedCriteriaExecutionBook.newInstance(title: 'Delta', genre: 'essay').save(flush: true)
    }

    private static DetachedCriteria<DetachedCriteriaExecutionBook> books() {
        new DetachedCriteria(DetachedCriteriaExecutionBook)
    }

    void 'list returns the matching instances, also with additional criteria'() {
        given:
        final novels = books().eq('genre', 'novel')

        expect:
        novels.list().collect { it.title }.sort() == ['Alpha', 'Beta', 'Gamma']
        novels.list { eq('title', 'Beta') }*.title == ['Beta']
        novels.list(sort: 'title', order: 'desc')*.title == ['Gamma', 'Beta', 'Alpha']

        and: 'the additional criteria do not change the criteria they were added to'
        novels.list().size() == 3
    }

    void 'list with max returns a paged result list with the total count'() {
        when:
        final page = books().eq('genre', 'novel').list(max: 2, sort: 'title')

        then:
        page instanceof PagedResultList
        page*.title == ['Alpha', 'Beta']
        page.totalCount == 3
    }

    void 'the default max and offset of the criteria apply to the list'() {
        expect:
        books().sort('title').max(2).list()*.title == ['Alpha', 'Beta']
        books().sort('title').offset(2).list()*.title == ['Delta', 'Gamma']
    }

    void 'get and find return a single instance, also with additional criteria'() {
        expect:
        books().eq('title', 'Delta').get().genre == 'essay'
        books().eq('genre', 'novel').get { eq('title', 'Beta') }.title == 'Beta'
        books().find { eq('title', 'Gamma') }.title == 'Gamma'
        books().eq('title', 'Missing').get() == null
    }

    void 'count and size count the matching instances, also with additional criteria'() {
        given:
        final novels = books().eq('genre', 'novel')

        expect:
        novels.count() == 3
        novels.size() == 3
        novels.count { eq('title', 'Alpha') } == 1
        books().eq('genre', 'poetry').count() == 0
    }

    void 'the boolean value of the criteria says whether an instance matches'() {
        expect:
        books().eq('genre', 'essay').asBoolean()
        !books().eq('genre', 'poetry').asBoolean()
        books().asBoolean { eq('title', 'Alpha') }
        !books().asBoolean { eq('title', 'Missing') }
    }

    void 'a lazy query is applied once, when the criteria are first executed'() {
        given:
        int applied = 0
        final lazy = books().buildLazy {
            applied++
            eq('genre', 'novel')
        }

        expect:
        applied == 0

        when:
        final counted = lazy.count()
        final listed = lazy.list()

        then:
        counted == 3
        listed.size() == 3
        applied == 1
    }

    void 'criteria with a root alias are executed on a datastore that has no aliases'() {
        expect:
        new DetachedCriteria(DetachedCriteriaExecutionBook, 'b').eq('title', 'Alpha').list()*.title == ['Alpha']
    }

    void 'a subclass of the criteria is executed with its own lazy criteria'() {
        given:
        final criteria = new DetachedCriteriaExecutionSubclass(DetachedCriteriaExecutionBook)

        expect:
        criteria.list()*.title == ['Delta']
        criteria.count() == 1
        criteria.get().title == 'Delta'
    }
}

@Entity
class DetachedCriteriaExecutionBook {
    String title
    String genre
}

class DetachedCriteriaExecutionSubclass<T> extends DetachedCriteria<T> {

    int applications

    DetachedCriteriaExecutionSubclass(Class<T> targetClass) {
        super(targetClass)
    }

    @Override
    protected void applyLazyCriteria() {
        if (applications++ == 0) {
            eq('genre', 'essay')
        }
    }
}
