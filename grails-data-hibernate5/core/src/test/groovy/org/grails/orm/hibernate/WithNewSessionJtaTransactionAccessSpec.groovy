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

import jakarta.transaction.Status
import jakarta.transaction.TransactionManager

import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.cfg.Settings
import org.grails.orm.hibernate.support.hibernate5.SessionHolder
import org.hibernate.engine.transaction.jta.platform.spi.JtaPlatform
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification

/**
 * With JTA and the JPA-compliant transaction access, a session refuses to hand out its transaction object. Leaving a
 * {@code withNewSession} scope puts the outer session back, and that must not ask the outer session for it.
 */
@Issue('https://github.com/apache/grails-core/issues/16571')
class WithNewSessionJtaTransactionAccessSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    org.hibernate.Session requestSession

    void setup() {
        TransactionManager transactionManager = Stub(TransactionManager) {
            getStatus() >> Status.STATUS_NO_TRANSACTION
            getTransaction() >> null
        }
        JtaPlatform jtaPlatform = Stub(JtaPlatform) {
            retrieveTransactionManager() >> transactionManager
            getCurrentStatus() >> Status.STATUS_NO_TRANSACTION
            canRegisterSynchronization() >> false
        }
        Map config = [
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': 'jdbc:h2:mem:jtaAccessDB;LOCK_TIMEOUT=10000',
            'hibernate.transaction.coordinator_class': 'jta',
            'hibernate.transaction.jta.platform': jtaPlatform,
            'hibernate.jpa.compliance.transaction': true,
            // the setting that makes the session refuse getTransaction() with JTA and the JPA-compliant access
            'hibernate.jta.allowTransactionAccess': false
        ]
        datastore = new HibernateDatastore(config, JtaAccessAuthor)
        requestSession = datastore.sessionFactory.openSession()
        TransactionSynchronizationManager.bindResource(datastore.sessionFactory, new SessionHolder(requestSession))
    }

    void cleanup() {
        if (TransactionSynchronizationManager.hasResource(datastore.sessionFactory)) {
            TransactionSynchronizationManager.unbindResource(datastore.sessionFactory)
        }
        requestSession?.close()
        datastore?.close()
    }

    void "an empty withNewSession with a bound outer session returns when the session cannot hand out its transaction"() {
        when:
        JtaAccessAuthor.withNewSession { }

        then:
        noExceptionThrown()
        TransactionSynchronizationManager.getResource(datastore.sessionFactory) instanceof SessionHolder
    }

    void "a withNewSession that reads returns when the session cannot hand out its transaction"() {
        when:
        long count = JtaAccessAuthor.withNewSession { JtaAccessAuthor.count() }

        then:
        noExceptionThrown()
        count == 0
    }
}

@Entity
class JtaAccessAuthor {
    String name
}
