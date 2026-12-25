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
package grails.orm

import org.hibernate.Session
import org.hibernate.SessionFactory
import spock.lang.Specification

import org.springframework.transaction.support.TransactionSynchronizationManager

import org.grails.orm.hibernate.support.hibernate7.SessionHolder

class CriteriaSessionSpec extends Specification {

    SessionFactory sessionFactory = Mock()
    Session session = Mock()

    void cleanup() {
        if (TransactionSynchronizationManager.hasResource(sessionFactory)) {
            TransactionSynchronizationManager.unbindResource(sessionFactory)
        }
    }

    void "a session is opened and bound when none is bound"() {
        when:
        CriteriaSession criteriaSession = CriteriaSession.open(sessionFactory)

        then:
        1 * sessionFactory.openSession() >> session
        !criteriaSession.participating
        (TransactionSynchronizationManager.getResource(sessionFactory) as SessionHolder).session.is(session)
    }

    void "close unbinds and closes a session that was opened"() {
        given:
        sessionFactory.openSession() >> session
        CriteriaSession criteriaSession = CriteriaSession.open(sessionFactory)

        when:
        criteriaSession.close()

        then:
        1 * session.isOpen() >> true
        1 * session.close()
        !TransactionSynchronizationManager.hasResource(sessionFactory)
    }

    void "close does not close a session that is closed already"() {
        given:
        sessionFactory.openSession() >> session
        CriteriaSession criteriaSession = CriteriaSession.open(sessionFactory)

        when:
        criteriaSession.close()

        then:
        1 * session.isOpen() >> false
        0 * session.close()
        !TransactionSynchronizationManager.hasResource(sessionFactory)
    }

    void "a bound session is used and left open and bound"() {
        given:
        SessionHolder holder = new SessionHolder(session)
        TransactionSynchronizationManager.bindResource(sessionFactory, holder)

        when:
        CriteriaSession criteriaSession = CriteriaSession.open(sessionFactory)
        criteriaSession.close()

        then:
        criteriaSession.participating
        0 * sessionFactory.openSession()
        0 * session.close()
        TransactionSynchronizationManager.getResource(sessionFactory).is(holder)
    }

    void "a second close does nothing"() {
        given:
        sessionFactory.openSession() >> session
        CriteriaSession criteriaSession = CriteriaSession.open(sessionFactory)
        criteriaSession.close()

        when:
        criteriaSession.close()

        then:
        0 * session.close()
        !criteriaSession.ownsBoundSession()
    }

    void "close leaves a session that was bound later"() {
        given:
        sessionFactory.openSession() >> session
        CriteriaSession criteriaSession = CriteriaSession.open(sessionFactory)
        TransactionSynchronizationManager.unbindResource(sessionFactory)
        SessionHolder later = new SessionHolder(Mock(Session))
        TransactionSynchronizationManager.bindResource(sessionFactory, later)

        when:
        criteriaSession.close()

        then:
        0 * session.close()
        !criteriaSession.ownsBoundSession()
        TransactionSynchronizationManager.getResource(sessionFactory).is(later)
    }
}
