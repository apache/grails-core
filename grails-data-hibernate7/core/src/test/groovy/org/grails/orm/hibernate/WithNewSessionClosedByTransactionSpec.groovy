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
package org.grails.orm.hibernate

import java.sql.SQLException

import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.cfg.Settings
import org.springframework.jdbc.BadSqlGrammarException
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification

/**
 * With {@code hibernate.transaction.auto_close_session}, ending a transaction closes the session, so what runs after the
 * closure of {@code withNewSession} must not ask a closed session about its transaction.
 */
@Issue('https://github.com/apache/grails-core/issues/16783')
class WithNewSessionClosedByTransactionSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    private void start(boolean lazy, boolean autoClose) {
        datastore = new HibernateDatastore([
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': "jdbc:h2:mem:autoClose${lazy}${autoClose};LOCK_TIMEOUT=10000".toString(),
                'dataSource.lazy': lazy,
                'hibernate.transaction.auto_close_session': autoClose.toString()
        ], ClosedByTransactionBook)
    }

    void 'a JDBC failure that Hibernate wraps reaches the caller with the exception of the driver as its cause'() {
        given:
        start(true, false)

        when:
        ClosedByTransactionBook.withNewSession { session ->
            session.createNativeQuery('select count(*) from missing_table', Long).singleResult
        }

        then:
        BadSqlGrammarException translated = thrown()
        translated.cause instanceof SQLException
    }

    void 'withNewSession returns the result of a closure that closes its session, #how'() {
        given:
        start(true, autoClose)

        when:
        String result = ClosedByTransactionBook.withNewSession { session ->
            if (how == 'after a nested scope') {
                ClosedByTransactionBook.withNewSession { nested ->
                    def transaction = nested.beginTransaction()
                    nested.persist(new ClosedByTransactionBook(title: 'kept'))
                    transaction.commit()
                }
            }
            session.close()
            'completed'
        }

        then:
        result == 'completed'

        where:
        [how, autoClose] << [['itself', 'after a nested scope'], [true, false]].combinations()
    }

    void 'withNewSession returns the result of a closure that ends its own transaction: #end, lazy #lazy, auto close #autoClose'() {
        given:
        start(lazy, autoClose)

        when:
        String result = ClosedByTransactionBook.withNewSession { session ->
            def transaction = session.beginTransaction()
            session.persist(new ClosedByTransactionBook(title: 'kept'))
            session.flush()
            transaction."$end"()
            'completed'
        }

        then:
        result == 'completed'
        ClosedByTransactionBook.withNewSession { ClosedByTransactionBook.count() } == rows

        where:
        [end, lazy, autoClose] << [['commit', 'rollback'], [true, false], [true, false]].combinations()
        rows = end == 'commit' ? 1 : 0
    }
}

@Entity
class ClosedByTransactionBook {

    String title
}
