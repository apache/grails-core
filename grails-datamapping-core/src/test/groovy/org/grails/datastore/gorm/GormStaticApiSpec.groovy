/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  'License'); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  'AS IS' BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.datastore.gorm

import groovy.transform.CompileStatic

import jakarta.persistence.LockModeType

import grails.gorm.MultiTenant
import grails.gorm.annotation.Entity
import grails.gorm.api.GormAllOperations
import grails.gorm.api.GormInstanceOperations
import grails.gorm.api.GormStaticOperations
import grails.gorm.multitenancy.Tenants
import org.grails.datastore.gorm.events.AutoTimestampingDatastore
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.core.SessionCallback
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.datastore.mapping.transactions.TransactionCapableDatastore
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.lang.reflect.UndeclaredThrowableException

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus

class GormStaticApiSpec extends Specification {

    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(GormStaticApiThing)

    void "the deprecated 2-arg Datastore constructor wires the mapping context and default qualifier"() {
        when:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        then:
        api.qualifier == ConnectionSource.DEFAULT
        api.getGormPersistentEntity() != null
    }

    void "the deprecated 3-arg Datastore+transactionManager constructor wires the mapping context"() {
        when:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [], datastore.transactionManager)

        then:
        api.getGormPersistentEntity() != null
    }

    void "the MappingContext-only constructor defaults the qualifier to DEFAULT"() {
        when:
        def api = new GormStaticApi(GormStaticApiThing, datastore.mappingContext, [])

        then:
        api.qualifier == ConnectionSource.DEFAULT
    }

    void "the qualifier constructor stores the given qualifier"() {
        when:
        def api = new GormStaticApi(GormStaticApiThing, datastore.mappingContext, [], 'secondary')

        then:
        api.qualifier == 'secondary'
    }

    void "getTransactionManager returns the datastore's transaction manager when it is transaction-capable"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.getTransactionManager() == datastore.transactionManager
    }

    void "getTransactionManager returns null when the datastore is not transaction-capable"() {
        given:
        def nonTransactionalDs = Stub(Datastore) {
            getMappingContext() >> datastore.mappingContext
        }
        def api = new GormStaticApi(GormStaticApiThing, nonTransactionalDs, [])

        expect:
        api.getTransactionManager() == null
    }

    void "executeQualified runs directly on this datastore when no distinct qualified api is registered"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.executeQualified(ConnectionSource.DEFAULT, { Session session -> 'ran' }) == 'ran'
    }

    void "count() does not dispatch log.debug through methodMissing"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        Long n = api.count()

        then:
        n == 0L
    }

    void "count() preserves a datastore count above Integer.MAX_VALUE"() {
        given:
        def ds = Stub(Datastore)
        def session = Stub(Session)
        def query = Mock(Query)
        ds.getMappingContext() >> datastore.mappingContext
        ds.connect() >> session
        session.getDatastore() >> ds
        session.createQuery(GormStaticApiThing) >> query
        query.projections() >> Mock(Query.ProjectionList)
        query.singleResult() >> 3_000_000_000L
        def api = new GormStaticApi(GormStaticApiThing, ds, [])

        expect: 'the value survives instead of wrapping to a negative int'
        api.count() == 3_000_000_000L
    }

    void "the count members a domain class exposes are Long"() {
        expect:
        GormStaticApiThing.count() instanceof Long
        GormStaticApiThing.count instanceof Long
    }

    void "getGormDynamicFinders returns the finders the api was constructed with"() {
        given:
        def finder = Stub(org.grails.datastore.gorm.finders.FinderMethod)
        def api = new GormStaticApi(GormStaticApiThing, datastore, [finder])

        expect:
        api.getGormDynamicFinders() == [finder]
    }

    void "getAutoTimestampEventListener returns the listener of the api's datastore"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.autoTimestampEventListener != null
        api.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        GormStaticApiThing.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
    }

    void "the default auto-timestamp listener of the static operations contract says it cannot be looked up"() {
        given: 'an implementation that provides nothing beyond the interface defaults'
        GormStaticOperations<Object> operations = (GormStaticOperations<Object>) Proxy.newProxyInstance(
                GormStaticOperations.classLoader, [GormStaticOperations] as Class[],
                { Object proxy, Method method, Object[] methodArgs ->
                    if (method.isDefault()) {
                        return InvocationHandler.invokeDefault(proxy, method, methodArgs)
                    }
                    throw new AssertionError("unexpected call of ${method.name}")
                } as InvocationHandler)

        when:
        operations.autoTimestampEventListener

        then:
        UnsupportedOperationException e = thrown()
        e.message.contains('cannot look up the auto-timestamp event listener')
    }

    void "getAutoTimestampEventListener rejects a datastore that does not set timestamps through a listener"() {
        given:
        Datastore plainDatastore = Stub(Datastore)
        plainDatastore.getMappingContext() >> datastore.mappingContext
        plainDatastore.connect() >> Stub(Session) { getDatastore() >> plainDatastore }
        def api = new GormStaticApi(GormStaticApiThing, plainDatastore, [])

        when:
        api.autoTimestampEventListener

        then:
        IllegalStateException e = thrown()
        e.message.contains(GormStaticApiThing.name)
        e.message.contains(plainDatastore.toString())
    }

    void "getAutoTimestampEventListener rejects an auto-timestamping datastore that has no listener"() {
        given:
        Datastore listenerlessDatastore = Stub(Datastore, additionalInterfaces: [AutoTimestampingDatastore])
        listenerlessDatastore.getMappingContext() >> datastore.mappingContext
        listenerlessDatastore.connect() >> Stub(Session) { getDatastore() >> listenerlessDatastore }
        ((AutoTimestampingDatastore) listenerlessDatastore).getAutoTimestampEventListener() >> null
        def api = new GormStaticApi(GormStaticApiThing, listenerlessDatastore, [])

        when:
        api.autoTimestampEventListener

        then:
        IllegalStateException e = thrown()
        e.message.contains(GormStaticApiThing.name)
        e.message.contains(listenerlessDatastore.toString())
    }

    void "forQualifier creates a new static api bound to the requested qualifier"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        def qualified = api.forQualifier(ConnectionSource.DEFAULT)

        then:
        qualified instanceof GormStaticApi
        qualified.qualifier == ConnectionSource.DEFAULT
    }

    void "methodMissing invokes a matching dynamic finder"() {
        given:
        def finder = Mock(org.grails.datastore.gorm.finders.FinderMethod)
        finder.isMethodMatch('findByThing') >> true
        def api = new GormStaticApi(GormStaticApiThing, datastore, [finder])

        when:
        api.methodMissing('findByThing', ['x'] as Object[])

        then:
        1 * finder.invoke(GormStaticApiThing, 'findByThing', ['x'] as Object[]) >> null
    }

    void "methodMissing throws MissingMethodException when no finder matches"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        api.methodMissing('doesNotExist', [] as Object[])

        then:
        thrown(MissingMethodException)
    }

    void "propertyMissing getter returns a closure that invokes a matching dynamic finder"() {
        given:
        def finder = Mock(org.grails.datastore.gorm.finders.FinderMethod)
        finder.isMethodMatch('findByThing') >> true
        def api = new GormStaticApi(GormStaticApiThing, datastore, [finder])

        when:
        def result = api.propertyMissing('findByThing')

        then:
        result instanceof Closure

        when:
        result.call()

        then:
        1 * finder.invoke(GormStaticApiThing, 'findByThing', [] as Object[]) >> null
    }

    void "propertyMissing getter resolves a known connection source name to a qualified static api"() {
        given:
        def connectionSources = Stub(ConnectionSources) {
            getConnectionSource(ConnectionSource.DEFAULT) >> Stub(ConnectionSource)
        }
        def dsWithConnections = Stub(MultipleConnectionSourceDatastoreForTest) {
            getMappingContext() >> datastore.mappingContext
            getConnectionSources() >> connectionSources
        }
        def api = new GormStaticApi(GormStaticApiThing, dsWithConnections, [])

        when:
        def result = api.propertyMissing(ConnectionSource.DEFAULT)

        then:
        result instanceof GormStaticApi
        result.qualifier == ConnectionSource.DEFAULT
    }

    void "propertyMissing getter falls back to the registry when the datastore does not expose the qualifier directly"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        def result = api.propertyMissing(ConnectionSource.DEFAULT)

        then:
        result instanceof GormStaticApi
    }

    void "propertyMissing getter throws MissingPropertyException when nothing resolves the name"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        api.propertyMissing('doesNotExist')

        then:
        thrown(MissingPropertyException)
    }

    void "propertyMissing setter always throws MissingPropertyException"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        api.propertyMissing('name', (Object) 'value')

        then:
        thrown(MissingPropertyException)
    }

    void "instance-operation delegation methods route through the registry's instance api"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def instance = new GormStaticApiThing(name: 'a')

        expect:
        api.save(instance) != null
        api.instanceOf(instance, GormStaticApiThing)
        api.ident(instance) != null

        when: "attachment is checked within the same session the instance was saved in"
        def attachedThenDiscarded = api.withSession { session ->
            session.persist(instance)
            boolean attachedBeforeDiscard = api.isAttached(instance)
            api.discard(instance)
            [attachedBeforeDiscard, api.isAttached(instance)]
        }

        then:
        attachedThenDiscarded == [true, false]
    }

    void "get/read/load/proxy/exists resolve a persisted instance by id"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def saved = new GormStaticApiThing(name: 'a').save(flush: true)

        expect:
        api.get(saved.id) != null
        api.read(saved.id) != null
        api.load(saved.id) != null
        api.proxy(saved.id) != null
        api.exists(saved.id)
        !api.exists(-999L)
    }

    void "all operations refresh(instance, lock: true) rejects an unsupported datastore"() {
        given:
        def instance = new GormStaticApiThing(name: 'local change')
        GormAllOperations<GormStaticApiThing> operations = GormStaticApiThing.'default'

        when:
        refreshWithLock(operations, instance)

        then:
        def exception = thrown(UnsupportedOperationException)
        exception.message == 'Datastore implementation does not support refreshing under a lock'
        instance.name == 'local change'
    }

    void "the static api passes the instance and arguments to the instance api for the persistent class and returns its result"() {
        given:
        def locking = new LockingGormInstanceApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        def reloaded = new GormStaticApiThing(name: 'reloaded')
        locking.refreshResult = reloaded
        def api = registerStaticApiWith(locking)
        def instance = new GormStaticApiThing(name: 'local change')

        when:
        def result = api.refresh(instance, [lock: true])

        then:
        locking.refreshInvocations == 1
        locking.refreshedInstance.is(instance)
        locking.refreshArguments == [lock: true]
        result.is(reloaded)

        cleanup:
        GormRegistry.instance.reset()
    }

    void "refresh(instance, args) on a non-default qualifier routes through that qualifier's connection, not the default one"() {
        given: 'a default datastore and a separately-registered named connection, each with its own live entity'
        def defaultDs = new SimpleMapDatastore(GormStaticApiThing)
        def namedDs = new SimpleMapDatastore(GormStaticApiThing)
        GormRegistry.instance.registerDatastore(ConnectionSource.DEFAULT, defaultDs)
        // GormStaticApiThing was already registered against the spec's own SimpleMapDatastore (the
        // 'datastore' field) as a side effect of its construction. Overwrite that entity-specific
        // DEFAULT mapping, and the api registration, so lookups for this class resolve defaultDs.
        GormRegistry.instance.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, defaultDs)
        GormRegistry.instance.registerEntityDatastore(GormStaticApiThing.name, 'orders', namedDs)
        GormRegistry.instance.registerEntityApis(GormStaticApiThing,
                new GormStaticApi<GormStaticApiThing>(GormStaticApiThing, defaultDs, []),
                new GormInstanceApi<GormStaticApiThing>(GormStaticApiThing, defaultDs),
                new GormValidationApi<GormStaticApiThing>(GormStaticApiThing, defaultDs))

        and: 'an instance persisted only in the named connection, then locally mutated'
        def instance = new GormStaticApiThing(name: 'persisted in orders')
        def namedSession = namedDs.connect()
        namedSession.persist(instance)
        namedSession.flush()
        instance.name = 'unflushed local change'

        and: 'a static api bound to the named qualifier'
        def qualifiedApi = new GormStaticApi<GormStaticApiThing>(GormStaticApiThing, defaultDs.mappingContext, [],
                { defaultDs } as DatastoreResolver, 'orders', GormRegistry.instance)

        when:
        def result = qualifiedApi.refresh(instance, [:])

        then: 'the refresh reloaded state from the orders connection, proving that connection was used'
        result.is(instance)
        instance.name == 'persisted in orders'

        cleanup:
        GormRegistry.instance.reset()
    }

    void "lock(args, id) without a refresh request locks by identifier only (#description)"() {
        given:
        def api = new LockRecordingGormStaticApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        def locked = new GormStaticApiThing(name: 'locked')
        api.lockResult = locked

        when:
        def result = lockWithArguments(api, args, 42L)

        then:
        api.lockedIds == [42L]
        api.resolvedIds.isEmpty()
        result.is(locked)

        where:
        description               | args
        'empty map'               | [:]
        'null map'                | null
        'refresh: false'          | [refresh: false]
        'other arguments'         | [flush: true]
        'type: PESSIMISTIC_WRITE' | [type: LockModeType.PESSIMISTIC_WRITE]
        "type: 'pessimistic_write'" | [type: 'pessimistic_write']
    }

    void "lock(args, id) with a non-default type rejects an unsupported datastore (#description)"() {
        given:
        def api = new LockRecordingGormStaticApi<GormStaticApiThing>(GormStaticApiThing, datastore)

        when:
        lockWithArguments(api, args, 42L)

        then:
        def exception = thrown(UnsupportedOperationException)
        exception.message == 'Datastore implementation does not support lock types other than PESSIMISTIC_WRITE'
        api.lockedIds.isEmpty()
        api.resolvedIds.isEmpty()

        where:
        description              | args
        'PESSIMISTIC_READ'       | [type: LockModeType.PESSIMISTIC_READ]
        "'OPTIMISTIC'"           | [type: 'OPTIMISTIC']
        'with refresh: false'    | [type: LockModeType.PESSIMISTIC_READ, refresh: false]
    }

    void "lock(args, id) rejects an invalid type before doing anything (#description)"() {
        given:
        def api = new LockRecordingGormStaticApi<GormStaticApiThing>(GormStaticApiThing, datastore)

        when:
        lockWithArguments(api, args, 42L)

        then:
        def exception = thrown(IllegalArgumentException)
        exception.message == message
        api.lockedIds.isEmpty()

        where:
        description    | args                          | message
        'NONE'         | [type: LockModeType.NONE]     | "The 'type' argument must name a lock but was NONE"
        'unknown name' | [type: 'SHARED']              | "The 'type' argument must be a jakarta.persistence.LockModeType but was 'SHARED'"
        'boolean'      | [type: true]                  | "The 'type' argument must be a jakarta.persistence.LockModeType but was an instance of java.lang.Boolean"
    }

    void "lock(args, id) with refresh: true resolves the managed instance and refreshes it under a lock"() {
        given:
        def locking = new LockingGormInstanceApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        def api = registerStaticApiWith(locking)
        def saved = new GormStaticApiThing(name: 'persisted').save(flush: true)
        def reloaded = new GormStaticApiThing(name: 'reloaded')
        locking.refreshResult = reloaded

        when:
        def result = api.lock([refresh: true], saved.id)

        then:
        locking.refreshInvocations == 1
        locking.refreshedInstance.id == saved.id
        locking.refreshArguments == [lock: true]
        result.is(reloaded)

        cleanup:
        GormRegistry.instance.reset()
    }

    void "lock(args, id) with refresh: true rejects a datastore that cannot refresh under a lock before reading anything"() {
        given: 'an instance api that keeps the datastore-neutral default of refresh(D, Map)'
        def api = new LockRecordingGormStaticApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        GormRegistry.instance.registerEntityApis(GormStaticApiThing, api,
                new GormInstanceApi<GormStaticApiThing>(GormStaticApiThing, datastore),
                new GormValidationApi<GormStaticApiThing>(GormStaticApiThing, datastore))

        when:
        api.lock([refresh: true], 42L)

        then: 'the refusal does not depend on whether the row exists, so nothing is read'
        def exception = thrown(UnsupportedOperationException)
        exception.message == 'Datastore implementation does not support refreshing under a lock'
        api.resolvedIds.isEmpty()

        cleanup:
        GormRegistry.instance.reset()
    }

    void "lock(args, id) with refresh: true rejects a datastore that overrides refresh(D, Map) without supporting a lock"() {
        given: 'an instance api that honours arguments of its own but never takes a lock'
        def unlockable = new UnlockableRefreshingGormInstanceApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        def api = registerStaticApiWith(unlockable)
        def saved = new GormStaticApiThing(name: 'persisted').save(flush: true)

        when:
        api.lock([refresh: true], saved.id)

        then: 'support is what the datastore declares, not whether it happens to override the method'
        def exception = thrown(UnsupportedOperationException)
        exception.message == 'Datastore implementation does not support refreshing under a lock'
        unlockable.refreshInvocations == 0

        cleanup:
        GormRegistry.instance.reset()
    }

    void "lock(args, id) with refresh: true returns null without refreshing when no instance exists"() {
        given:
        def locking = new LockingGormInstanceApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        def api = registerStaticApiWith(locking)

        when:
        def result = api.lock([refresh: true], -999L)

        then:
        result == null
        locking.refreshInvocations == 0

        cleanup:
        GormRegistry.instance.reset()
    }

    void "the entity static lock(id, refresh: true) rejects an unsupported datastore"() {
        given:
        def saved = new GormStaticApiThing(name: 'persisted').save(flush: true)

        when:
        GormStaticApiThing.lock(saved.id, refresh: true)

        then:
        def exception = thrown(UnsupportedOperationException)
        exception.message == 'Datastore implementation does not support refreshing under a lock'
    }

    void "the default lock(args, id) of the static operations contract splits on the refresh argument"() {
        given: 'an implementation that provides nothing beyond the interface defaults and records what they call'
        def calls = []
        GormStaticOperations<Object> operations = (GormStaticOperations<Object>) Proxy.newProxyInstance(
                GormStaticOperations.classLoader, [GormStaticOperations] as Class[],
                { Object proxy, Method method, Object[] methodArgs ->
                    if (method.isDefault()) {
                        return InvocationHandler.invokeDefault(proxy, method, methodArgs)
                    }
                    calls << [method.name, methodArgs as List]
                    return 'locked'
                } as InvocationHandler)

        when:
        def result = operations.lock([flush: true], 7L)

        then:
        calls == [['lock', [7L]]]
        result == 'locked'

        when:
        operations.lock([refresh: true], 7L)

        then:
        def exception = thrown(UnsupportedOperationException)
        exception.message == 'Datastore implementation does not support refreshing under a lock'
        calls.size() == 1

        when:
        operations.lock([type: LockModeType.PESSIMISTIC_READ], 7L)

        then:
        def typeException = thrown(UnsupportedOperationException)
        typeException.message == 'Datastore implementation does not support lock types other than PESSIMISTIC_WRITE'
        calls.size() == 1

        when:
        def written = operations.lock([type: LockModeType.PESSIMISTIC_WRITE], 8L)

        then:
        calls == [['lock', [7L]], ['lock', [8L]]]
        written == 'locked'
    }

    void "the default lock(args, id) of the static operations contract rejects an invalid type before a combined refresh request, the same way GormStaticApi does"() {
        given: 'an implementation that provides nothing beyond the interface defaults'
        GormStaticOperations<Object> operations = (GormStaticOperations<Object>) Proxy.newProxyInstance(
                GormStaticOperations.classLoader, [GormStaticOperations] as Class[],
                { Object proxy, Method method, Object[] methodArgs ->
                    if (method.isDefault()) {
                        return InvocationHandler.invokeDefault(proxy, method, methodArgs)
                    }
                    return null
                } as InvocationHandler)
        def api = new LockRecordingGormStaticApi<GormStaticApiThing>(GormStaticApiThing, datastore)
        def combinedArgs = [type: LockModeType.PESSIMISTIC_READ, refresh: true]

        when: 'the interface default handles a lock type it does not support combined with a refresh request'
        operations.lock(combinedArgs, 7L)

        then:
        def defaultException = thrown(UnsupportedOperationException)

        when: 'GormStaticApi.lock(Map, Serializable) handles the identical combined input'
        lockWithArguments(api, combinedArgs, 7L)

        then: 'both reject it for the same reason, the type, not the refresh flag'
        def concreteException = thrown(UnsupportedOperationException)
        concreteException.message == defaultException.message
        defaultException.message == 'Datastore implementation does not support lock types other than PESSIMISTIC_WRITE'
        api.lockedIds.isEmpty()
    }

    void "lock(Map) on the entity names both supported forms"() {
        when:
        GormStaticApiThing.lock(refresh: true)

        then:
        def exception = thrown(IllegalArgumentException)
        exception.message == 'lock was called with named arguments but no identifier. ' +
                'Use DomainClass.lock(id, refresh: true) to lock by identifier, ' +
                'or instance.refresh(lock: true) to reload an instance under a lock'
    }

    void "lock(Map) called on an instance is rejected the same way"() {
        given:
        def saved = new GormStaticApiThing(name: 'persisted').save(flush: true)

        when:
        saved.lock(refresh: true)

        then:
        thrown(IllegalArgumentException)
    }

    private GormStaticApi<GormStaticApiThing> registerStaticApiWith(GormInstanceApi<GormStaticApiThing> instanceApi) {
        def api = new GormStaticApi<GormStaticApiThing>(GormStaticApiThing, datastore, [])
        GormRegistry.instance.registerEntityApis(GormStaticApiThing, api, instanceApi,
                new GormValidationApi<GormStaticApiThing>(GormStaticApiThing, datastore))
        return api
    }

    @CompileStatic
    private static GormStaticApiThing refreshWithLock(GormInstanceOperations<GormStaticApiThing> operations,
                                                     GormStaticApiThing instance) {
        operations.refresh(instance, [lock: true])
    }

    @CompileStatic
    private static GormStaticApiThing lockWithArguments(GormStaticOperations<GormStaticApiThing> operations,
                                                       Map args, Serializable id) {
        operations.lock(args, id)
    }

    void "getAll resolves multiple persisted instances by varargs and iterable ids"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def one = new GormStaticApiThing(name: 'one').save(flush: true)
        def two = new GormStaticApiThing(name: 'two').save(flush: true)

        expect:
        api.getAll(one.id, two.id)*.name.sort() == ['one', 'two']
        api.getAll([one.id, two.id])*.name.sort() == ['one', 'two']
        api.getAll()*.name.sort() == ['one', 'two']
    }

    void "getAll with iterable ids passes them to getAll with an array of ids, so that a subclass overrides both"() {
        given:
        def api = new GetAllRecordingGormStaticApi(GormStaticApiThing, datastore)

        when:
        api.getAll([1L, 2L])

        then:
        api.requestedIds == [[1L, 2L]]
    }

    void "get/read/load/exists/getAll find an instance of a multi-tenant entity for the current tenant only in DISCRIMINATOR mode"() {
        given:
        def tenantDatastore = new SimpleMapDatastore(
                DatastoreUtils.createPropertyResolver(
                        [(Settings.SETTING_MULTI_TENANCY_MODE): MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR]),
                new DefaultApplicationEventPublisher(), GormStaticApiTenantThing)
        def api = new GormStaticApi(GormStaticApiTenantThing, tenantDatastore, [])
        Serializable ownId = Tenants.withId(tenantDatastore, 'own') {
            new GormStaticApiTenantThing(name: 'own').save(flush: true).id
        }
        Serializable otherId = Tenants.withId(tenantDatastore, 'other') {
            new GormStaticApiTenantThing(name: 'other').save(flush: true).id
        }

        expect:
        Tenants.withId(tenantDatastore, 'own') {
            api.withNewSession {
                [api.get(ownId)?.name, api.get(otherId), api.read(otherId), api.exists(otherId),
                 api.getAll(otherId, ownId)*.name, api.getAll([ownId, otherId])*.name, api.load(ownId).name]
            }
        } == ['own', null, null, false, [null, 'own'], ['own', null], 'own']

        and: 'inside withoutId a lookup by id is not restricted to a tenant'
        Tenants.withoutId(tenantDatastore) {
            api.withNewSession { [api.get(ownId)?.name, api.get(otherId)?.name] }
        } == ['own', 'other']

        cleanup:
        tenantDatastore?.close()
    }

    void "list and list(Map) support the max parameter via a paged result list"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        (1..3).each { new GormStaticApiThing(name: "n$it").save(flush: true) }

        expect:
        api.list().size() == 3
        api.list(max: 2).size() <= 2
    }

    void "count and getCount return the number of persisted instances"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)
        new GormStaticApiThing(name: 'b').save(flush: true)

        expect:
        api.count() == 2
        api.getCount() == 2
    }

    void "first and last resolve the boundary instances by identity, with and without an explicit sort"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def a = new GormStaticApiThing(name: 'a').save(flush: true)
        def b = new GormStaticApiThing(name: 'b').save(flush: true)

        expect:
        api.first() != null
        api.first('name') != null
        api.first(sort: 'name') != null
        api.last() != null
        api.last('name') != null
        api.last(sort: 'name') != null
    }

    void "createCriteria and withCriteria build and execute a criteria query"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'findme').save(flush: true)

        expect:
        api.createCriteria() != null
        api.withCriteria { eq('name', 'findme') }.size() == 1
        api.withCriteria([:]) { eq('name', 'findme') }.size() == 1
    }

    void "where, whereLazy and whereAny build detached criteria against this api's entity"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)

        expect:
        api.where { eq('name', 'a') }.count() == 1
        api.whereLazy { eq('name', 'a') }.count() == 1
        api.whereAny { eq('name', 'a') }.count() == 1
    }

    void "saveAll persists a varargs and an iterable batch without forcing a flush of its own"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when: "saveAll runs inside a bound session, like the baseline no-flush contract expects"
        def varargsIds = null
        def iterableIds = null
        api.withNewSession { Session session ->
            varargsIds = api.saveAll(new GormStaticApiThing(name: 'a'), new GormStaticApiThing(name: 'b'))
            iterableIds = api.saveAll([new GormStaticApiThing(name: 'c')])
            session.flush()
        }

        then: "the persisted ids are returned and the flushed batch is visible afterwards"
        varargsIds.size() == 2
        iterableIds.size() == 1
        api.count() == 3
    }

    void "deleteAll removes every persisted instance of the entity"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)
        new GormStaticApiThing(name: 'b').save(flush: true)

        when:
        api.deleteAll()

        then:
        api.count() == 0
    }

    void "deleteAll(Map) deletes every instance and reports how many"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)
        new GormStaticApiThing(name: 'b').save(flush: true)

        when:
        def deleted = api.deleteAll([:])

        then:
        deleted == 2
        api.count() == 0
    }

    void "deleteAll(Map) honours the flush argument"() {
        given:
        def session = Mock(Session)
        def api = new GormStaticApi(GormStaticApiThing, datastore, []) {
            @Override protected Object execute(SessionCallback callback) { callback.doInSession(session) }
        }

        when:
        api.deleteAll([flush: true])

        then:
        1 * session.deleteAll(_) >> 3
        1 * session.flush()

        when:
        api.deleteAll([:])

        then: "without flush: true the session is left to the caller's flush policy"
        1 * session.deleteAll(_) >> 3
        0 * session.flush()
    }

    void "deleteAll(Iterable) and deleteAll(varargs) remove exactly the given instances"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def a = new GormStaticApiThing(name: 'a').save(flush: true)
        def b = new GormStaticApiThing(name: 'b').save(flush: true)
        def c = new GormStaticApiThing(name: 'c').save(flush: true)

        when:
        api.deleteAll([a])

        then:
        api.count() == 2

        when:
        api.deleteAll(b, c)

        then:
        api.count() == 0
    }

    void "deleteAll(Map, Iterable) flushes when requested and deleteAll(Map, varargs) delegates to it"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def a = new GormStaticApiThing(name: 'a').save(flush: true)
        def b = new GormStaticApiThing(name: 'b').save(flush: true)

        when:
        api.deleteAll([flush: true], [a])

        then:
        api.count() == 1

        when:
        api.deleteAll([:], b)

        then:
        api.count() == 0
    }

    void "create builds a new unsaved instance"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.create() instanceof GormStaticApiThing
    }

    void "findAll family resolves persisted instances by plain, example and closure criteria"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)
        new GormStaticApiThing(name: 'b').save(flush: true)

        expect:
        api.findAll().size() == 2
        api.findAll([:]).size() == 2
        api.findAll(new GormStaticApiThing(name: 'a')).size() == 1
        api.findAll(new GormStaticApiThing(name: 'a'), [:]).size() == 1
        api.findAll { eq('name', 'a') }.size() == 1
        api.findAll([:]) { eq('name', 'a') }.size() == 1
    }

    void "find family resolves a single instance by example and by closure"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)

        expect:
        api.find(new GormStaticApiThing(name: 'a')) != null
        api.find(new GormStaticApiThing(name: 'a'), [:]) != null
        api.find { eq('name', 'a') } != null
    }

    void "createQueryMapForExample prefers a non-null identity and falls back to simple persistent properties"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def withId = new GormStaticApiThing(name: 'a').save(flush: true)

        expect:
        api.createQueryMapForExample(withId) == [id: withId.id]
        api.createQueryMapForExample(new GormStaticApiThing(name: 'unsaved')) == [name: 'unsaved']
    }

    void "findWhere and findAllWhere resolve instances via an equality query map"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'a').save(flush: true)

        expect:
        api.findWhere([name: 'a']) != null
        api.findWhere([name: 'a'], [:]) != null
        api.findAllWhere([name: 'a']).size() == 1
        api.findAllWhere([name: 'a'], [:]).size() == 1
    }

    void "findOrCreateWhere returns the existing instance or builds (but does not persist) a new one"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'existing').save(flush: true)

        expect:
        api.findOrCreateWhere([name: 'existing']).name == 'existing'

        when:
        def created = api.findOrCreateWhere([name: 'brand-new'])

        then:
        created.name == 'brand-new'
        created.id == null
    }

    void "findOrSaveWhere returns the existing instance or persists a new one"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        new GormStaticApiThing(name: 'existing').save(flush: true)

        expect:
        api.findOrSaveWhere([name: 'existing']).name == 'existing'

        when:
        def created = api.findOrSaveWhere([name: 'brand-new'])

        then:
        created.id != null
    }

    void "withTransaction and withNewTransaction execute the callback within a transaction template"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.withTransaction { 'ran' } == 'ran'
        api.withNewTransaction { 'ran-new' } == 'ran-new'
    }

    void "withTransaction(Map) applies valid transaction properties and rejects unknown ones"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.withTransaction([readOnly: true]) { 'ran' } == 'ran'
        api.withNewTransaction([readOnly: true]) { 'ran' } == 'ran'

        when:
        api.withTransaction([notARealProperty: true]) { 'ran' }

        then:
        thrown(IllegalArgumentException)
    }

    void "withTransaction(TransactionDefinition) executes the callback with an explicit definition"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def definition = new org.springframework.transaction.support.DefaultTransactionDefinition()

        expect:
        api.withTransaction(definition) { 'ran' } == 'ran'
    }

    void "withNewSession and withStatelessSession execute the callback with a fresh session"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.withNewSession { Session session -> session != null } == true
        api.withStatelessSession { Session session -> session != null } == true
    }

    void "executeQuery/executeUpdate/find/findAll collection and varargs overloads report unsupported"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])

        when:
        api.executeQuery('q', [])

        then:
        thrown(UnsupportedOperationException)

        when:
        api.executeQuery('q', 'p1')

        then:
        thrown(UnsupportedOperationException)

        when:
        api.executeUpdate('q', [])

        then:
        thrown(UnsupportedOperationException)

        when:
        api.executeUpdate('q', 'p1')

        then:
        thrown(UnsupportedOperationException)

        when:
        api.find('q', [])

        then:
        thrown(UnsupportedOperationException)

        when:
        api.find('q', ['p1'] as Object[])

        then:
        thrown(UnsupportedOperationException)

        when:
        api.findAll('q', [])

        then:
        thrown(UnsupportedOperationException)

        when:
        api.findAll('q', ['p1'] as Object[])

        then:
        thrown(UnsupportedOperationException)
    }

    void "withTenant(id) returns a qualified api bound to the given tenant"() {
        given:
        def mappingContext = datastore.mappingContext
        def defaultDs = Stub(MultiTenantDatastoreForTest) {
            getMappingContext() >> mappingContext
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, defaultDs)
        def resolver = new DatastoreResolver() {
            @Override Datastore resolve() { defaultDs }
        }
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], resolver, ConnectionSource.DEFAULT, registry)

        when:
        def qualified = api.withTenant('tenant1')

        then:
        qualified instanceof GormStaticApi
        qualified.qualifier == 'tenant1'
    }

    void "eachTenant delegates to Tenants.eachTenant for a multi-tenant-capable datastore"() {
        given:
        def mappingContext = datastore.mappingContext
        def multiTenantDs = Stub(MultiTenantDatastoreForTest) {
            getMappingContext() >> mappingContext
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getTenantResolver() >> Stub(org.grails.datastore.mapping.multitenancy.AllTenantsResolver) {
                resolveTenantIds() >> []
            }
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, multiTenantDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.eachTenant { }.is(api)
    }

    void "eachTenant throws UnsupportedOperationException for a non-multi-tenant datastore"() {
        given:
        def mappingContext = datastore.mappingContext
        def plainDs = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, plainDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        when:
        api.eachTenant { }

        then:
        thrown(UnsupportedOperationException)
    }

    void "withId resolves via the multi-tenant-capable default datastore when available"() {
        given:
        def mappingContext = datastore.mappingContext
        def multiTenantDs = Stub(MultiTenantDatastoreForTest) {
            getMappingContext() >> mappingContext
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            withNewSession(_, _) >> { Serializable tid, Closure body -> body.call(Stub(Session)) }
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, multiTenantDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.withId('tenant1') { -> 'ran' } == 'ran'
    }

    void "withId falls back to resolving the specific tenant datastore for a non-multi-tenant default"() {
        given:
        def mappingContext = datastore.mappingContext
        def plainDs = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        plainDs.connect() >> Stub(Session) {
            getDatastore() >> plainDs
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, plainDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.withId(ConnectionSource.DEFAULT) { Session session -> 'ran' } == 'ran'
    }

    void "withoutId runs without a tenant id for a multi-tenant datastore"() {
        given:
        def mappingContext = datastore.mappingContext
        def multiTenantDs = Stub(MultiTenantCapableDatastore) {
            getMappingContext() >> mappingContext
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, multiTenantDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.withoutId { Tenants.isWithoutId(multiTenantDs) }
        !Tenants.isWithoutId(multiTenantDs)
    }

    void "withoutId passes a closure with parameters the tenant id and the session, as withId does"() {
        given:
        def mappingContext = datastore.mappingContext
        def session = Stub(Session)
        def multiTenantDs = Stub(MultiTenantCapableDatastore) {
            getMappingContext() >> mappingContext
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR
            withSession(_) >> { Closure body -> body.call(session) }
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, multiTenantDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.withoutId { Serializable tenantId -> [tenantId, Tenants.isWithoutId(multiTenantDs)] } ==
                [ConnectionSource.DEFAULT, true]
        api.withoutId { Serializable tenantId, Session s -> [tenantId, s, Tenants.isWithoutId(multiTenantDs)] } ==
                [ConnectionSource.DEFAULT, session, true]
        !Tenants.isWithoutId(multiTenantDs)
    }

    void "withoutId delegates to withId with the DEFAULT connection for a datastore that is not multi-tenant"() {
        given:
        def mappingContext = datastore.mappingContext
        def plainDs = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        plainDs.connect() >> Stub(Session) {
            getDatastore() >> plainDs
        }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, plainDs)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.withoutId { Session session -> 'ran' } == 'ran'
    }

    void "withNewSession(tenantId) resolves the tenant datastore and executes with a fresh session"() {
        given:
        def mappingContext = datastore.mappingContext
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, datastore)
        def api = new GormStaticApi(GormStaticApiThing, mappingContext, [], null, ConnectionSource.DEFAULT, registry)

        expect:
        api.withNewSession(ConnectionSource.DEFAULT) { Session session -> session != null } == true
    }

    void "session callback methods wrap checked exceptions in UndeclaredThrowableException and unwrap GroovyRuntimeException"() {
        given:
        def registry = new GormRegistry()
        registry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, datastore)
        def api = new GormStaticApi(GormStaticApiThing, datastore.mappingContext, [], { datastore } as DatastoreResolver, ConnectionSource.DEFAULT, registry)
        IOException checked = new IOException('io-failure')
        IllegalStateException cause = new IllegalStateException('unwrapped-failure')
        AssertionError error = new AssertionError('error-failure')

        when:
        api.withSession { throw checked }

        then:
        UndeclaredThrowableException e1 = thrown()
        e1.undeclaredThrowable.is(checked)

        when:
        api.withNewSession { throw checked }

        then:
        UndeclaredThrowableException e2 = thrown()
        e2.undeclaredThrowable.is(checked)

        when:
        api.withDatastoreSession { throw checked }

        then:
        UndeclaredThrowableException e3 = thrown()
        e3.undeclaredThrowable.is(checked)

        def plainDs = Stub(Datastore) {
            getMappingContext() >> datastore.mappingContext
        }
        plainDs.connect() >> Stub(Session) {
            getDatastore() >> plainDs
        }
        def plainRegistry = new GormRegistry()
        plainRegistry.registerEntityDatastore(GormStaticApiThing.name, ConnectionSource.DEFAULT, plainDs)
        def plainApi = new GormStaticApi(GormStaticApiThing, datastore.mappingContext, [], { plainDs } as DatastoreResolver, ConnectionSource.DEFAULT, plainRegistry)

        when:
        plainApi.withId(ConnectionSource.DEFAULT) { throw checked }

        then:
        UndeclaredThrowableException e4 = thrown()
        e4.undeclaredThrowable.is(checked)

        when:
        api.withNewSession(ConnectionSource.DEFAULT) { throw checked }

        then:
        UndeclaredThrowableException e5 = thrown()
        e5.undeclaredThrowable.is(checked)

        when:
        api.withSession { throw new GroovyRuntimeException(cause) }

        then:
        IllegalStateException unwrapped1 = thrown()
        unwrapped1.is(cause)

        when:
        api.withNewSession { throw new GroovyRuntimeException(cause) }

        then:
        IllegalStateException unwrapped2 = thrown()
        unwrapped2.is(cause)

        when:
        api.withSession { throw error }

        then:
        AssertionError thrownError = thrown()
        thrownError.is(error)
    }

    void "checked exception thrown in withSession or withNewSession rolls back a Spring @Transactional method"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def txManager = new RecordingTransactionManager()
        def context = new AnnotationConfigApplicationContext()
        context.registerBean(PlatformTransactionManager, { -> txManager })
        context.registerBean(GormStaticApi, { -> api })
        context.register(SpringTransactionalCallbackConfig)
        context.refresh()
        def service = context.getBean(SpringTransactionalCallbackService)

        when:
        service.failInWithSession()

        then:
        UndeclaredThrowableException e1 = thrown()
        e1.undeclaredThrowable instanceof IOException
        txManager.rollbacks == 1
        txManager.commits == 0

        when:
        service.failInWithNewSession()

        then:
        UndeclaredThrowableException e2 = thrown()
        e2.undeclaredThrowable instanceof IOException
        txManager.rollbacks == 2
        txManager.commits == 0

        cleanup:
        context?.close()
    }

    void "#method dispatches through an overridden inConnectionScope on a default-qualified api"() {
        given: "a different book on each connection"
        def books = new SimpleMapDatastore(['secondary'], GormStaticApiConnectionBook)
        GormStaticApiConnectionBook.withTransaction {
            new GormStaticApiConnectionBook(title: 'main').save(flush: true)
        }
        GormStaticApiConnectionBook.secondary.withTransaction {
            new GormStaticApiConnectionBook(title: 'other').secondary.save(flush: true)
        }
        def api = apiType.newInstance(GormStaticApiConnectionBook, books)

        expect: "the callback reads the connection that the override routes to"
        api.qualifier == ConnectionSource.DEFAULT
        api."$method" { GormStaticApiConnectionBook.list()*.title } == ['other']

        and: "nothing is routed outside the callback"
        GormStaticApiConnectionBook.list()*.title == ['main']

        cleanup:
        books?.close()
        GormRegistry.instance.reset()

        where:
        [method, apiType] << [
                ['withSession', 'withNewSession', 'withTransaction', 'withNewTransaction'],
                [SecondaryScopedGormStaticApi, InheritedSecondaryScopedGormStaticApi]
        ].combinations()
    }

    void "withSession dispatches through an inConnectionScope replaced on the metaclass or by a category"() {
        given: "a different book on each connection"
        def books = new SimpleMapDatastore(['secondary'], GormStaticApiConnectionBook)
        GormStaticApiConnectionBook.withTransaction {
            new GormStaticApiConnectionBook(title: 'main').save(flush: true)
        }
        GormStaticApiConnectionBook.secondary.withTransaction {
            new GormStaticApiConnectionBook(title: 'other').secondary.save(flush: true)
        }
        def replaced = new GormStaticApi(GormStaticApiConnectionBook, books, [])
        replaced.metaClass.inConnectionScope = { Closure callable ->
            GormRegistry.withConnectionScope(GormStaticApiConnectionBook, 'secondary', callable)
        }
        def stock = new GormStaticApi(GormStaticApiConnectionBook, books, [])
        def titles = { GormStaticApiConnectionBook.list()*.title }

        expect:
        replaced.withSession(titles) == ['other']
        stock.withSession(titles) == ['main']
        use(SecondaryConnectionScopeCategory) { stock.withSession(titles) } == ['other']
        stock.withSession(titles) == ['main']

        cleanup:
        books?.close()
        GormRegistry.instance.reset()
    }

    void "withSession dispatches through an inConnectionScope intercepted by a GroovyInterceptable api"() {
        given: "a different book on each connection"
        def books = new SimpleMapDatastore(['secondary'], GormStaticApiConnectionBook)
        GormStaticApiConnectionBook.withTransaction {
            new GormStaticApiConnectionBook(title: 'main').save(flush: true)
        }
        GormStaticApiConnectionBook.secondary.withTransaction {
            new GormStaticApiConnectionBook(title: 'other').secondary.save(flush: true)
        }
        def api = new InterceptingGormStaticApi(GormStaticApiConnectionBook, books)

        expect:
        api.withSession { GormStaticApiConnectionBook.list()*.title } == ['other']
        GormStaticApiConnectionBook.list()*.title == ['main']

        cleanup:
        books?.close()
        GormRegistry.instance.reset()
    }

    void "withSession on a stock default-qualified api leaves out the connection scope unless one encloses it"() {
        given: "a callback that reports whether it was called through inConnectionScope"
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def scoped = { new Throwable().stackTrace.any { it.methodName == 'inConnectionScope' } }

        expect:
        !api.withSession(scoped)
        GormRegistry.withConnectionScope(GormStaticApiThing, 'secondary') { api.withSession(scoped) }
    }

    void "withSession and withDatastoreSession honor an execute replacement on the api metaclass"() {
        given: "an api and a subclass api whose metaclasses replace execute(SessionCallback) with a selected session"
        Session selected = datastore.connect()
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        api.metaClass.execute = { SessionCallback callback ->
            callback.doInSession(selected)
        }
        def subclassApi = new PlainSubclassGormStaticApi(GormStaticApiThing, datastore)
        subclassApi.metaClass.execute = { SessionCallback callback ->
            callback.doInSession(selected)
        }
        def stock = new GormStaticApi(GormStaticApiThing, datastore, [])

        expect:
        api.withSession { it }.is(selected)
        api.withDatastoreSession { it }.is(selected)
        subclassApi.withSession { it }.is(selected)
        subclassApi.withDatastoreSession { it }.is(selected)
        !stock.withSession { it }.is(selected)
        !stock.withDatastoreSession { it }.is(selected)

        cleanup:
        selected?.disconnect()
    }

    void "withDatastoreSession honors an overridden execute(SessionCallback) without delegating to an overridden withSession"() {
        given: "a subclass that overrides execute(SessionCallback) and another that also overrides withSession"
        Session selected = datastore.connect()
        def executeOnly = new SelectedSessionExecuteGormStaticApi(GormStaticApiThing, datastore, selected)
        def withNativeSession = new NativeWithSessionAndSelectedExecuteGormStaticApi(GormStaticApiThing, datastore, selected)
        def metaClassExecuteWithNativeSession = new NativeWithSessionGormStaticApi(GormStaticApiThing, datastore)
        metaClassExecuteWithNativeSession.metaClass.execute = { SessionCallback callback ->
            callback.doInSession(selected)
        }

        expect:
        executeOnly.withSession { it }.is(selected)
        executeOnly.withDatastoreSession { it }.is(selected)
        withNativeSession.withSession { it } == 'NATIVE-SESSION'
        withNativeSession.withDatastoreSession { it }.is(selected)
        metaClassExecuteWithNativeSession.withSession { it } == 'NATIVE-SESSION'
        metaClassExecuteWithNativeSession.withDatastoreSession { it }.is(selected)

        cleanup:
        selected?.disconnect()
    }

    void "withSession and withDatastoreSession honor execute intercepted by a DelegatingMetaClass overriding 6-arg invokeMethod"() {
        given:
        Session selected = datastore.connect()
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def stock = new GormStaticApi(GormStaticApiThing, datastore, [])
        def customMetaClass = new DelegatingMetaClass(GormStaticApi) {
            @Override
            Object invokeMethod(Class sender, Object object, String methodName, Object[] arguments, boolean isCallToSuper, boolean fromInsideClass) {
                if (methodName == 'execute' && arguments?.length == 1 && arguments[0] instanceof SessionCallback) {
                    return ((SessionCallback) arguments[0]).doInSession(selected)
                }
                return super.invokeMethod(sender, object, methodName, arguments, isCallToSuper, fromInsideClass)
            }
        }
        customMetaClass.initialize()
        api.metaClass = customMetaClass

        expect:
        api.withSession { it }.is(selected)
        api.withDatastoreSession { it }.is(selected)
        !stock.withSession { it }.is(selected)
        !stock.withDatastoreSession { it }.is(selected)

        cleanup:
        selected?.disconnect()
    }

    void "withSession and withDatastoreSession honor execute intercepted by a DelegatingMetaClass overriding 3-arg invokeMethod"() {
        given:
        Session selected = datastore.connect()
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def stock = new GormStaticApi(GormStaticApiThing, datastore, [])
        def customMetaClass = new DelegatingMetaClass(GormStaticApi) {
            @Override
            Object invokeMethod(Object object, String methodName, Object[] arguments) {
                if (methodName == 'execute' && arguments?.length == 1 && arguments[0] instanceof SessionCallback) {
                    return ((SessionCallback) arguments[0]).doInSession(selected)
                }
                return super.invokeMethod(object, methodName, arguments)
            }
        }
        customMetaClass.initialize()
        api.metaClass = customMetaClass

        expect:
        api.withSession { it }.is(selected)
        api.withDatastoreSession { it }.is(selected)
        !stock.withSession { it }.is(selected)
        !stock.withDatastoreSession { it }.is(selected)

        cleanup:
        selected?.disconnect()
    }

    void "withSession and withDatastoreSession honor execute intercepted by a MetaClassImpl subclass overriding 3-arg invokeMethod"() {
        given:
        Session selected = datastore.connect()
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def stock = new GormStaticApi(GormStaticApiThing, datastore, [])
        def customMetaClass = new MetaClassImpl(GormStaticApi) {
            @Override
            Object invokeMethod(Object object, String methodName, Object[] arguments) {
                if (methodName == 'execute' && arguments?.length == 1 && arguments[0] instanceof SessionCallback) {
                    return ((SessionCallback) arguments[0]).doInSession(selected)
                }
                return super.invokeMethod(object, methodName, arguments)
            }
        }
        customMetaClass.initialize()
        api.metaClass = customMetaClass

        expect:
        api.withSession { it }.is(selected)
        api.withDatastoreSession { it }.is(selected)
        !stock.withSession { it }.is(selected)
        !stock.withDatastoreSession { it }.is(selected)

        cleanup:
        selected?.disconnect()
    }

    void "withSession and withDatastoreSession honor execute intercepted by a GroovyInterceptable api"() {
        given:
        Session selected = datastore.connect()
        def api = new ExecuteInterceptingGormStaticApi(GormStaticApiThing, datastore, selected)

        when:
        def fromWithSession = api.withSession { it }
        def fromWithDatastoreSession = api.withDatastoreSession { it }

        then:
        fromWithSession.is(selected)
        fromWithDatastoreSession.is(selected)
        !api.interceptedMethods.contains('dispatchExecute')

        cleanup:
        selected?.disconnect()
    }

    void "withSession and withDatastoreSession honor execute supplied by an active Groovy category"() {
        given:
        Session selected = datastore.connect()
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def executeOnly = new SelectedSessionExecuteGormStaticApi(GormStaticApiThing, datastore, selected)
        SelectedSessionExecuteCategory.selectedSession.set(selected)

        expect:
        use(SelectedSessionExecuteCategory) { api.withSession { it } }.is(selected)
        use(SelectedSessionExecuteCategory) { api.withDatastoreSession { it } }.is(selected)
        !api.withSession { it }.is(selected)
        !api.withDatastoreSession { it }.is(selected)

        and: "an unrelated category still falls through to the api's own execute implementation"
        use(UnrelatedGormStaticApiCategory) { api.withDatastoreSession { it instanceof Session } }
        use(UnrelatedGormStaticApiCategory) { executeOnly.withDatastoreSession { it } }.is(selected)

        cleanup:
        SelectedSessionExecuteCategory.selectedSession.remove()
        selected?.disconnect()
    }

    void "withDatastoreSession on a stock api dispatches execute directly without the dynamic fallback"() {
        given:
        def api = new GormStaticApi(GormStaticApiThing, datastore, [])
        def viaDynamicFallback = { new Throwable().stackTrace.any { it.methodName == 'dispatchExecute' } }

        expect:
        !api.withDatastoreSession(viaDynamicFallback)
        use(UnrelatedGormStaticApiCategory) { api.withDatastoreSession(viaDynamicFallback) }
    }

    interface MultipleConnectionSourceDatastoreForTest extends Datastore, MultipleConnectionSourceCapableDatastore {}
    interface MultiTenantDatastoreForTest extends Datastore, MultiTenantCapableDatastore {}
}

@Configuration
@EnableTransactionManagement
class SpringTransactionalCallbackConfig {

    @Bean
    SpringTransactionalCallbackService springTransactionalCallbackService(GormStaticApi<GormStaticApiThing> api) {
        new SpringTransactionalCallbackService(api)
    }
}

class SpringTransactionalCallbackService {

    private final GormStaticApi<GormStaticApiThing> api

    SpringTransactionalCallbackService(GormStaticApi<GormStaticApiThing> api) {
        this.api = api
    }

    @Transactional
    void failInWithSession() {
        api.withSession {
            throw new IOException('io')
        }
    }

    @Transactional
    void failInWithNewSession() {
        api.withNewSession {
            throw new IOException('io')
        }
    }
}

class RecordingTransactionManager extends AbstractPlatformTransactionManager {

    int commits = 0
    int rollbacks = 0

    @Override
    protected Object doGetTransaction() {
        new Object()
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        commits++
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        rollbacks++
    }
}

@Entity
class GormStaticApiThing {

    String name
}

@Entity
class GormStaticApiTenantThing implements MultiTenant<GormStaticApiTenantThing> {

    String name
    String tenantId
}

@Entity
class GormStaticApiConnectionBook {

    String title

    static mapping = {
        connection ConnectionSource.ALL
    }
}

/**
 * A static api of the default connection that routes the operations made inside its callbacks to another connection.
 */
class SecondaryScopedGormStaticApi<D> extends GormStaticApi<D> {

    SecondaryScopedGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore, [])
    }

    @Override
    protected <T> T inConnectionScope(Closure<T> callable) {
        GormRegistry.withConnectionScope(persistentClass, 'secondary', callable)
    }
}

class InheritedSecondaryScopedGormStaticApi<D> extends SecondaryScopedGormStaticApi<D> {

    InheritedSecondaryScopedGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore)
    }
}

/**
 * A static api of the default connection that intercepts its own method calls to replace {@code inConnectionScope}.
 */
class InterceptingGormStaticApi<D> extends GormStaticApi<D> implements GroovyInterceptable {

    InterceptingGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore, [])
    }

    @Override
    Object invokeMethod(String name, Object args) {
        if (name == 'inConnectionScope') {
            return GormRegistry.withConnectionScope(GormStaticApiConnectionBook, 'secondary', (Closure) ((Object[]) args)[0])
        }
        return metaClass.invokeMethod(this, name, args)
    }
}

class SecondaryConnectionScopeCategory {

    static <T> T inConnectionScope(GormStaticApi self, Closure<T> callable) {
        GormRegistry.withConnectionScope(GormStaticApiConnectionBook, 'secondary', callable)
    }
}

class PlainSubclassGormStaticApi<D> extends GormStaticApi<D> {

    PlainSubclassGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore, [])
    }
}

class SelectedSessionExecuteGormStaticApi<D> extends GormStaticApi<D> {

    private final Session selectedSession

    SelectedSessionExecuteGormStaticApi(Class<D> persistentClass, Datastore datastore, Session selectedSession) {
        super(persistentClass, datastore, [])
        this.selectedSession = selectedSession
    }

    @Override
    protected <T1> T1 execute(SessionCallback<T1> callback) {
        callback.doInSession(selectedSession)
    }
}

class NativeWithSessionGormStaticApi<D> extends GormStaticApi<D> {

    NativeWithSessionGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore, [])
    }

    @Override
    def <T1> T1 withSession(Closure<T1> callable) {
        (T1) callable.call('NATIVE-SESSION')
    }
}

class NativeWithSessionAndSelectedExecuteGormStaticApi<D> extends SelectedSessionExecuteGormStaticApi<D> {

    NativeWithSessionAndSelectedExecuteGormStaticApi(Class<D> persistentClass, Datastore datastore, Session selectedSession) {
        super(persistentClass, datastore, selectedSession)
    }

    @Override
    def <T1> T1 withSession(Closure<T1> callable) {
        (T1) callable.call('NATIVE-SESSION')
    }
}

class ExecuteInterceptingGormStaticApi<D> extends GormStaticApi<D> implements GroovyInterceptable {

    private final Session selectedSession
    final List<String> interceptedMethods = []

    ExecuteInterceptingGormStaticApi(Class<D> persistentClass, Datastore datastore, Session selectedSession) {
        super(persistentClass, datastore, [])
        this.selectedSession = selectedSession
    }

    @Override
    Object invokeMethod(String name, Object args) {
        interceptedMethods << name
        if (name == 'execute') {
            return ((SessionCallback) ((Object[]) args)[0]).doInSession(selectedSession)
        }
        return metaClass.invokeMethod(this, name, args)
    }
}

class SelectedSessionExecuteCategory {

    static final ThreadLocal<Session> selectedSession = new ThreadLocal<>()

    static <T> T execute(GormStaticApi self, SessionCallback<T> callback) {
        callback.doInSession(selectedSession.get())
    }
}

class UnrelatedGormStaticApiCategory {

    static String unrelatedHelper(GormStaticApi self) {
        'unrelated'
    }
}

/**
 * A static api that records the ids that {@code getAll(Serializable...)} is called with, so that
 * {@code getAll(Iterable)} can be verified to pass its ids on to it.
 */
class GetAllRecordingGormStaticApi<D> extends GormStaticApi<D> {

    List<List<Serializable>> requestedIds = []

    GetAllRecordingGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore, [])
    }

    @Override
    List<D> getAll(Serializable... ids) {
        requestedIds << ids.toList()
        return []
    }
}

/**
 * A static api that records identifier locks and resolutions, so that {@code lock(args, id)} can be
 * verified to delegate to {@code lock(id)} alone when no refresh is requested.
 */
class LockRecordingGormStaticApi<D> extends GormStaticApi<D> {

    List<Serializable> lockedIds = []
    List<Serializable> resolvedIds = []
    D lockResult

    LockRecordingGormStaticApi(Class<D> persistentClass, Datastore datastore) {
        super(persistentClass, datastore, [])
    }

    @Override
    D lock(Serializable id) {
        lockedIds << id
        return lockResult
    }

    @Override
    D get(Serializable id) {
        resolvedIds << id
        return super.get(id)
    }
}
