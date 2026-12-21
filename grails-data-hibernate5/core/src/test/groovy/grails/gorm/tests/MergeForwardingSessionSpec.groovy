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

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

import org.hibernate.Session
import org.hibernate.SessionFactory
import org.springframework.orm.hibernate5.SessionHolder
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A session that an application hands to the transaction as a forwarding proxy of {@code Session} is not a
 * {@code SessionImplementor}, and {@code merge} writes the changes of a detached instance through it as it does through the
 * session of Hibernate.
 */
@Issue('https://github.com/apache/grails-core/issues/14511')
class MergeForwardingSessionSpec extends Specification {

    @Shared HibernateDatastore datastore

    void setupSpec() {
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver([
                'dataSource.url'     : 'jdbc:h2:mem:mergeForwardingSession;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate': 'create-drop',
        ]), ForwardedMergeItem)
    }

    void cleanupSpec() {
        datastore?.destroy()
    }

    void setup() {
        ForwardedMergeItem.withNewTransaction {
            ForwardedMergeItem.executeUpdate('delete from ForwardedMergeItem')
            new ForwardedMergeItem(name: 'a', number: 1).save(failOnError: true)
        }
    }

    void 'merge writes the changes of a detached instance through a proxy of Session alone'() {
        given:
        ForwardedMergeItem detached = ForwardedMergeItem.withNewSession { ForwardedMergeItem.findByName('a') }
        detached.name = 'changed'
        detached.number = 2
        ForwardedMergeItem merged = null

        when: 'the session bound to the transaction is not a SessionImplementor'
        ForwardedMergeItem.withTransaction {
            SessionFactory factory = datastore.sessionFactory
            SessionHolder holder = (SessionHolder) TransactionSynchronizationManager.getResource(factory)
            TransactionSynchronizationManager.unbindResource(factory)
            TransactionSynchronizationManager.bindResource(factory, new SessionHolder(forwarding(holder.session)))
            try {
                merged = detached.merge(flush: true)
            } finally {
                TransactionSynchronizationManager.unbindResource(factory)
                TransactionSynchronizationManager.bindResource(factory, holder)
            }
        }
        ForwardedMergeItem reloaded = ForwardedMergeItem.withNewSession { ForwardedMergeItem.get(detached.id) }

        then: 'the merged instance and the stored row carry the changes'
        merged.name == 'changed'
        reloaded.name == 'changed'
        reloaded.number == 2
    }

    private static Session forwarding(Session nativeSession) {
        (Session) Proxy.newProxyInstance(Session.classLoader, [Session] as Class[], { Object proxy, Method method, Object[] args ->
            try {
                return method.invoke(nativeSession, args)
            } catch (InvocationTargetException e) {
                throw e.targetException
            }
        } as InvocationHandler)
    }
}

@Entity
class ForwardedMergeItem {
    String name
    Integer number
}
