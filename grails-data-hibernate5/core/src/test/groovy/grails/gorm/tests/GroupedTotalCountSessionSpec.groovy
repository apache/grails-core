/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package grails.gorm.tests

import grails.gorm.annotation.Entity
import grails.orm.PagedResultList
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.GrailsHibernateTemplate
import org.grails.orm.hibernate.HibernateDatastore
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.criterion.Projections
import org.hibernate.engine.spi.SessionDelegatorBaseImpl
import org.hibernate.engine.spi.SessionImplementor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import org.grails.orm.hibernate.support.hibernate5.SessionHolder
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

/**
 * The total of a grouped page goes through the session that the application's session is: a session that a decorator wraps, and a
 * connection handling mode that releases the connection after each operation outside a transaction, both give the total the page has.
 */
@Issue('https://github.com/apache/grails-core/issues/14431')
class GroupedTotalCountSessionSpec extends Specification {

    @Shared HibernateDatastore datastore

    void setupSpec() {
        Map config = [
                'dataSource.url'                     : 'jdbc:h2:mem:groupedTotalCountSession;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'                : 'create-drop',
                'hibernate.hbm2ddl.auto'             : 'create-drop',
                'hibernate.connection.handling_mode' : 'DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION',
        ]
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), SessionItem, SessionImplA, SessionImplB)
        SessionItem.withNewTransaction {
            ['a', 'a', 'b'].each { new SessionItem(city: it).save(failOnError: true) }
            new SessionImplA(city: 'x').save(failOnError: true)
            new SessionImplB(city: 'y').save(failOnError: true)
            new SessionImplB(city: 'z').save(failOnError: true)
        }
    }

    void cleanupSpec() {
        datastore?.destroy()
    }

    void 'the total of a grouped page in a transaction whose session a decorator wraps is the number of groups'() {
        given:
        String total

        when: 'the session bound to the transaction is wrapped, as a Spring SessionHolder can hold it'
        try {
            SessionItem.withTransaction {
                SessionFactory factory = datastore.sessionFactory
                SessionHolder holder = (SessionHolder) TransactionSynchronizationManager.getResource(factory)
                TransactionSynchronizationManager.unbindResource(factory)
                TransactionSynchronizationManager.bindResource(factory, new SessionHolder(new SessionDelegatorBaseImpl((SessionImplementor) holder.session)))
                try {
                    def page = SessionItem.createCriteria().list(max: 1) { projections { groupProperty('city') } }
                    total = "${page.totalCount}"
                } catch (Throwable t) {
                    total = t.class.simpleName
                } finally {
                    TransactionSynchronizationManager.unbindResource(factory)
                    TransactionSynchronizationManager.bindResource(factory, holder)
                }
            }
        } catch (StackOverflowError ignored) {
            // the decorator also breaks the commit of the transaction manager, on 7.0.x too; the total was read before it
        }

        then: 'a, a, b are two groups; the cast of the decorator to the session that flushes used to throw'
        total == '2'
    }

    void 'the total of a grouped page in a transaction whose session is a proxy of Session alone is the number of groups'() {
        given:
        String total

        when: 'the session bound to the transaction forwards Session and is not a SessionImplementor'
        try {
            SessionItem.withTransaction {
                SessionFactory factory = datastore.sessionFactory
                SessionHolder holder = (SessionHolder) TransactionSynchronizationManager.getResource(factory)
                Session nativeSession = holder.session
                Session forwarding = (Session) Proxy.newProxyInstance(Session.classLoader, [Session] as Class[], { Object proxy, java.lang.reflect.Method method, Object[] args ->
                    try {
                        return method.invoke(nativeSession, args)
                    } catch (InvocationTargetException e) {
                        throw e.targetException
                    }
                } as java.lang.reflect.InvocationHandler)
                TransactionSynchronizationManager.unbindResource(factory)
                TransactionSynchronizationManager.bindResource(factory, new SessionHolder(forwarding))
                try {
                    def page = SessionItem.createCriteria().list(max: 1) { projections { groupProperty('city') } }
                    total = "${page.totalCount}"
                } catch (Throwable t) {
                    total = t.class.simpleName
                } finally {
                    TransactionSynchronizationManager.unbindResource(factory)
                    TransactionSynchronizationManager.bindResource(factory, holder)
                }
            }
        } catch (StackOverflowError ignored) {
            // as with the decorator: the commit of the transaction manager may fail on 7.0.x too; the total was read before it
        }

        then: 'a, a, b are two groups; the cast of the proxy to SessionImplementor used to throw'
        total == '2'
    }

    void 'the total of a grouped page outside a transaction gives the connection back'() {
        given:
        int total = -1
        boolean connected = true

        when:
        SessionItem.withNewSession { Session session ->
            def page = SessionItem.createCriteria().list(max: 1) { projections { groupProperty('city') } }
            total = page.totalCount
            connected = ((SessionImplementor) session).jdbcCoordinator.logicalConnection.physicallyConnected
        }

        then: 'a pool of one connection would time out the next session if the count held it'
        total == 2
        !connected
    }

    void 'the total of a grouped page whose root is an interface of two mapped classes is the failure that 7.0.x gave'() {
        when:
        Throwable failure = null
        try {
            SessionItem.withNewSession { Session session ->
                    def criteria = session.createCriteria(SessionLocated).setProjection(Projections.groupProperty('city')).setMaxResults(1)
                new PagedResultList(new GrailsHibernateTemplate(datastore.sessionFactory, datastore, 0), criteria).totalCount
            }
        } catch (Throwable t) {
            failure = t
            while (failure.cause) {
                failure = failure.cause
            }
        }

        then: 'the count of rows runs one loader for each class, which a single result cannot hold'
        failure instanceof org.hibernate.NonUniqueResultException
    }
}

interface SessionLocated {
    String getCity()
}

@Entity
class SessionItem {
    String city
}

@Entity
class SessionImplA implements SessionLocated {
    String city
}

@Entity
class SessionImplB implements SessionLocated {
    String city
}
