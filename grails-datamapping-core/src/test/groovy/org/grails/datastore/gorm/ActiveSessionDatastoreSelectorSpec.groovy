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
package org.grails.datastore.gorm

import groovy.transform.AutoImplement
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.Specification

class ActiveSessionDatastoreSelectorSpec extends Specification {

    void setup() {
        GormRegistry.reset()
    }

    void cleanup() {
        GormRegistry.reset()
    }

    void 'select returns active datastore when it matches the registered class datastore'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        Datastore activeDatastore = Mock(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerDatastore(ConnectionSource.DEFAULT, activeDatastore)

        expect:
        selector.select(registry, TestEntity.name).is(activeDatastore)
    }

    void 'select returns the only active datastore when no class name is supplied'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        Datastore activeDatastore = Mock(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerDatastoreByType(activeDatastore)

        expect:
        selector.select(registry, null).is(activeDatastore)
    }

    void 'select returns null when no active datastore matches'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        registry.registerDatastore(ConnectionSource.DEFAULT, Mock(Datastore))

        expect:
        selector.select(registry, TestEntity.name) == null
    }

    void 'beyond ten datastores only a datastore bound to the thread is active, #description'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        Datastore entityDatastore = Mock(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerDatastore(ConnectionSource.DEFAULT, entityDatastore)
        if (secondConnection) {
            registry.registerEntityDatastore(TestEntity.name, ConnectionSource.DEFAULT, entityDatastore)
            registry.registerEntityDatastore(TestEntity.name, 'second', Mock(Datastore))
        }
        10.times { registry.registerDatastore("other$it", Mock(Datastore)) }

        expect:
        selector.select(registry, TestEntity.name) == null

        when:
        TransactionSynchronizationManager.bindResource(entityDatastore, new Object())

        then:
        selector.select(registry, TestEntity.name).is(entityDatastore)

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(entityDatastore)

        where:
        description                       | secondConnection
        'for an entity with one'          | false
        'for an entity mapped to several' | true
    }

    void 'select returns the bound datastore of an entity mapped to several and ignores an unrelated one'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        Datastore defaultDatastore = Mock(Datastore)
        Datastore secondDatastore = Mock(Datastore) {
            hasCurrentSession() >> true
        }
        Datastore unrelatedDatastore = Mock(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerEntityDatastore(TestEntity.name, ConnectionSource.DEFAULT, defaultDatastore)
        registry.registerEntityDatastore(TestEntity.name, 'second', secondDatastore)

        when:
        TransactionSynchronizationManager.bindResource(unrelatedDatastore, new Object())

        then:
        selector.select(registry, TestEntity.name) == null

        when:
        TransactionSynchronizationManager.bindResource(secondDatastore, new Object())

        then:
        selector.select(registry, TestEntity.name).is(secondDatastore)

        cleanup:
        TransactionSynchronizationManager.unbindResourceIfPossible(unrelatedDatastore)
        TransactionSynchronizationManager.unbindResourceIfPossible(secondDatastore)
    }

    void 'select returns no datastore for a lookup without a class name when several are registered and none is bound'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        2.times {
            registry.registerDatastore("datastore$it", Mock(Datastore) {
                hasCurrentSession() >> true
            })
        }

        expect:
        selector.select(registry, null) == null
    }

    void 'select honors hasCurrentSession overridden through the meta class, #description'() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        GormRegistry registry = GormRegistry.instance
        def books = new BooksDatastore()
        registry.registerDatastore(ConnectionSource.DEFAULT, several ? Mock(Datastore) : books)
        if (several) {
            registry.registerEntityDatastore(TestEntity.name, ConnectionSource.DEFAULT, registry.defaultDatastore)
            registry.registerEntityDatastore(TestEntity.name, 'books', books)
        }
        if (bound) {
            TransactionSynchronizationManager.bindResource(books, new Object())
        }
        else {
            registry.registerDatastore('books', books)
        }

        expect:
        selector.select(registry, TestEntity.name) == null

        when:
        books.metaClass.hasCurrentSession = { -> true }

        then:
        selector.select(registry, TestEntity.name).is(books)

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(BooksDatastore)
        TransactionSynchronizationManager.unbindResourceIfPossible(books)

        where:
        description                                       | several | bound
        'for the datastore of an entity with one'         | false   | false
        'for a registered one of an entity with several'  | true    | false
        'for a bound one of an entity with several'       | true    | true
    }

    @AutoImplement
    static class BooksDatastore implements Datastore {
    }

    private static class TestEntity {
    }
}
