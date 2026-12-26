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

import java.util.UUID

import jakarta.persistence.criteria.JoinType

import org.hibernate.FlushMode
import org.hibernate.Session
import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore

/**
 * The total of a page of a static list, read after the list, counts with the flush mode of the datastore, ALWAYS
 * here, with and without a requested join type: a delete that the session queued after the list, under MANUAL, is
 * flushed before the count, and the session keeps its own flush mode.
 *
 * <p>The same rows with Hibernate 5, each of which observes the value of the Hibernate 7 specification.
 */
class RequestedJoinPageTotalFlushSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore

    void setupSpec() {
        final String database = 'requested_join_page_total_flush_' + UUID.randomUUID().toString().replace('-', '')
        datastore = new HibernateDatastore([
                'hibernate.flush.mode': 'ALWAYS',
                'dataSource.url': "jdbc:h2:mem:${database};DB_CLOSE_DELAY=-1".toString(),
                'dataSource.dbCreate': 'create-drop',
                'dataSource.dialect': H2Dialect.name
        ], RequestedJoinPageTotalFlushBook, RequestedJoinPageTotalFlushAuthor)

        RequestedJoinPageTotalFlushBook.withNewTransaction {
            final author = new RequestedJoinPageTotalFlushAuthor(name: 'Author').save(failOnError: true)
            new RequestedJoinPageTotalFlushBook(title: 'Book', author: author).save(failOnError: true, flush: true)
        }
    }

    @Unroll
    void 'the total read after the page flushes a queued delete with the flush mode of the datastore with requestedLeft=#requestedLeft'() {
        when:
        final observation = RequestedJoinPageTotalFlushBook.withNewTransaction { status ->
            RequestedJoinPageTotalFlushBook.withSession { Session session ->
                final FlushMode previous = session.hibernateFlushMode
                try {
                    assert session.transaction.active
                    assert previous == FlushMode.ALWAYS
                    final Map arguments = [max: 1]
                    if (requestedLeft) {
                        arguments.fetch = [author: JoinType.LEFT]
                    }
                    final page = RequestedJoinPageTotalFlushBook.list(arguments)
                    assert page*.title == ['Book']

                    session.hibernateFlushMode = FlushMode.MANUAL
                    page[0].delete(flush: false)

                    // no other query between the queued delete and the first read of the total
                    final int total = page.totalCount
                    [total: total, mode: session.hibernateFlushMode]
                }
                finally {
                    // each row starts from the committed book
                    status.setRollbackOnly()
                    session.hibernateFlushMode = previous
                }
            }
        }

        then:
        observation == [total: 0, mode: FlushMode.MANUAL]

        where:
        requestedLeft << [false, true]
    }
}

@Entity
class RequestedJoinPageTotalFlushBook {
    String title
    RequestedJoinPageTotalFlushAuthor author

    static constraints = { author nullable: true }
}

@Entity
class RequestedJoinPageTotalFlushAuthor {
    String name
}
