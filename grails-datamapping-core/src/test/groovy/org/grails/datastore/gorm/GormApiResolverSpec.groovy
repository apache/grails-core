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

import grails.gorm.MultiTenant
import grails.gorm.multitenancy.CurrentTenantHolder
import groovy.transform.AutoImplement
import groovy.transform.CompileStatic
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSourceSettings
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.multitenancy.TenantResolver
import org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException
import org.springframework.transaction.support.TransactionSynchronizationManager
import spock.lang.Specification

import java.lang.ref.WeakReference
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

class GormApiResolverSpec extends Specification {

    void setup() {
        GormEnhancerRegistry.instance.clearPreferredDatastore()
        GormEnhancerRegistry.instance.clearResolvingDatastoreDepth()
    }

    void cleanup() {
        GormEnhancerRegistry.instance.clearPreferredDatastore()
        GormEnhancerRegistry.instance.clearResolvingDatastoreDepth()
    }

    void "findDatastore returns the default-qualified datastore directly once the recursion guard trips"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(Datastore)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, defaultDs)
        GormEnhancerRegistry.instance.setResolvingDatastoreDepth(6)

        when:
        def result = resolver.findDatastore(PlainEntity, 'tenant1')

        then:
        result == defaultDs
    }

    void "findDatastore resolves the plain default datastore when nothing else applies"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        when:
        def result = resolver.findDatastore(PlainEntity, null)

        then:
        result == defaultDs
    }

    void "findDatastore returns null when the entity is null and no datastore is configured"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)

        expect:
        resolver.findDatastore(null, null) == null
    }

    void "findDatastore throws when an entity is given but no datastore is configured"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)

        when:
        resolver.findDatastore(PlainEntity, null)

        then:
        IllegalStateException ex = thrown()
        ex.message.contains(PlainEntity.name)
    }

    void "findDatastore prefers the thread's preferred datastore over the default"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def preferred = Stub(Datastore)
        GormEnhancerRegistry.instance.setPreferredDatastore(preferred)

        expect:
        resolver.findDatastore(null, null) == preferred
    }

    void "findDatastore delegates to the qualified selector for a non-default qualifier"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def qualifiedDs = Stub(Datastore)
        registry.datastoresByQualifier.put('secondary', qualifiedDs)

        expect:
        resolver.findDatastore(null, 'secondary') == qualifiedDs
    }

    void "findDatastore prefers a datastore with an active session over the plain default"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def activeDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.allDatastores.add(activeDs)
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        resolver.findDatastore(null, null) == activeDs

        cleanup:
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "findDatastore answers an entity with a single datastore without asking for a session or a tenant, qualifier #qualifier"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def datastore = Mock(MixedDatastore)
        registry.registerDatastore(datastore)
        if (mapped) {
            registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, datastore)
        }

        when:
        def result = resolver.findDatastore(PlainEntity, qualifier)

        then:
        result.is(datastore)
        0 * datastore.hasCurrentSession()
        0 * datastore.getTenantResolver()

        where:
        [mapped, qualifier] << [[true, false], [null, ConnectionSource.DEFAULT]].combinations()
    }

    void "findDatastore keeps an entity with a single datastore on it while a session of another is active"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def entityDs = Stub(Datastore)
        def otherDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerDatastore(entityDs)
        registry.registerDatastore('other', otherDs)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, entityDs)
        TransactionSynchronizationManager.bindResource(otherDs, new Object())

        expect:
        resolver.findDatastore(PlainEntity).is(entityDs)

        cleanup:
        TransactionSynchronizationManager.unbindResource(otherDs)
    }

    void "findDatastore follows the active session of an entity mapped to several connections, except in a connection scope"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        boolean active = false
        def defaultDs = Stub(Datastore)
        def booksDs = Stub(Datastore) {
            hasCurrentSession() >> { active }
        }
        registry.registerDatastore(defaultDs)
        registry.registerDatastore('books', booksDs)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)
        registry.registerEntityDatastore(PlainEntity.name, 'books', booksDs)

        expect:
        resolver.findDatastore(PlainEntity).is(defaultDs)

        when: 'a session of the other connection becomes active'
        active = true

        then:
        resolver.findDatastore(PlainEntity).is(booksDs)

        and: 'a connection scope takes precedence over the active session'
        GormRegistry.withConnectionScope(PlainEntity, 'books') {
            resolver.findDatastore(PlainEntity)
        }.is(defaultDs)

        and: 'a named connection is always the one used'
        resolver.findDatastore(PlainEntity, 'books').is(booksDs)
    }

    void "findDatastore follows datastores as they are registered and removed"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def first = Stub(Datastore)
        def second = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerDatastore(first)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, first)

        expect:
        resolver.findDatastore(PlainEntity).is(first)

        when: 'the entity gets a second connection, whose session is active'
        registry.registerDatastore('second', second)
        registry.registerEntityDatastore(PlainEntity.name, 'second', second)

        then:
        resolver.findDatastore(PlainEntity).is(second)

        when: 'that connection goes away again'
        registry.removeDatastore(second)

        then:
        resolver.findDatastore(PlainEntity).is(first)

        when: 'the entity is routed to a new datastore'
        def replacement = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, replacement)

        then:
        resolver.findDatastore(PlainEntity).is(replacement)

        when: 'the last datastores are removed'
        registry.removeDatastore(replacement)
        registry.removeDatastore(first)
        resolver.findDatastore(PlainEntity)

        then:
        thrown(IllegalStateException)
    }

    void "findDatastore uses the preferred datastore for an entity with a single datastore that it maps"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(Datastore)
        def preferred = Stub(Datastore) {
            getMappingContext() >> Stub(MappingContext) {
                getPersistentEntity(PlainEntity.name) >> Stub(PersistentEntity)
            }
        }
        registry.registerDatastore('preferred', preferred)

        expect: 'nothing else is mapped for the entity, so the preferred datastore serves it'
        GormEnhancerRegistry.instance.setPreferredDatastore(preferred)
        resolver.findDatastore(PlainEntity).is(preferred)

        when: 'the entity has a datastore of its own'
        registry.registerDatastore(defaultDs)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        then:
        resolver.findDatastore(PlainEntity).is(defaultDs)
    }

    void "findDatastore resolves the tenant of a multi-tenant entity with a single datastore in #mode mode"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantDs = Stub(Datastore)
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> mode
            getDatastoreForConnection('tenant1') >> tenantDs
            getTenantResolver() >> Stub(TenantResolver) {
                resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
            }
        }
        registry.registerDatastore(defaultDs)
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        when: 'a tenant is bound'
        def bound = CurrentTenantHolder.withTenant(defaultDs, 'tenant1') {
            [resolver.findDatastore(TenantEntity), resolver.findDatastore(PlainEntity)]
        }

        then: 'only the multi-tenant entity follows it'
        bound[0].is(separate ? tenantDs : defaultDs)
        bound[1].is(defaultDs)

        when: 'no tenant can be resolved'
        def unbound = null
        def failure = null
        try {
            unbound = resolver.findDatastore(TenantEntity)
        }
        catch (TenantNotFoundException e) {
            failure = e
        }

        then:
        separate ? failure != null : unbound.is(defaultDs)
        resolver.findDatastore(PlainEntity).is(defaultDs)

        where:
        mode                                                | separate
        MultiTenancySettings.MultiTenancyMode.DATABASE      | true
        MultiTenancySettings.MultiTenancyMode.SCHEMA        | true
        MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR | false
    }

    void "findDatastore resolves a tenant through the String overload a datastore adds"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantDs = Stub(Datastore)
        def datastore = new OverloadedTenantDatastore(byString: tenantDs, bySerializable: Stub(Datastore))
        registry.registerDatastore(datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, datastore)

        expect:
        resolver.findDatastore(PlainEntity, 'tenant1').is(tenantDs)
    }

    void "findDatastore calls the #scope override of getDatastoreForConnection on the #role datastore"() {
        given:
        def override = { String name -> delegate.connections['overridden'] }
        if (scope == 'class') {
            ConnectionsDatastore.metaClass.getDatastoreForConnection = override
        }
        def datastore = new ConnectionsDatastore(connections: [secondary: Stub(Datastore), overridden: Stub(Datastore)])
        if (scope == 'instance') {
            datastore.metaClass.getDatastoreForConnection = override
        }
        def resolver = resolverFor(datastore, role)

        when:
        def result = scope == 'category' ?
                use(ConnectionCategory) { resolver.findDatastore(TenantEntity, 'secondary') } :
                resolver.findDatastore(TenantEntity, 'secondary')

        then:
        result.is(datastore.connections['overridden'])

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(ConnectionsDatastore)

        where:
        [role, scope] << [['default', 'preferred'], ['instance', 'class', 'category']].combinations()
    }

    void "findDatastore calls the #scope override of resolveTenantIdentifier for the #role datastore in DATABASE mode"() {
        given:
        def override = { -> 'overridden' }
        if (scope == 'class') {
            FixedTenantResolver.metaClass.resolveTenantIdentifier = override
        }
        def tenantResolver = new FixedTenantResolver()
        if (scope == 'instance') {
            tenantResolver.metaClass.resolveTenantIdentifier = override
        }
        def datastore = new ConnectionsDatastore(
                connections: [tenant1: Stub(Datastore), overridden: Stub(Datastore)],
                tenantResolver: tenantResolver)
        def resolver = resolverFor(datastore, role)

        when:
        def result = scope == 'category' ?
                use(TenantIdentifierCategory) { resolver.findDatastore(TenantEntity) } :
                resolver.findDatastore(TenantEntity)

        then:
        result.is(datastore.connections['overridden'])

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(FixedTenantResolver)

        where:
        [role, scope] << [['default', 'preferred'], ['instance', 'class', 'category']].combinations()
    }

    void "findDatastore calls the resolveTenantIdentifier set on the meta class of a tenant resolver that is no Groovy object"() {
        given:
        def tenantResolver = { -> 'tenant1' } as TenantResolver
        tenantResolver.metaClass.resolveTenantIdentifier = { -> 'overridden' }
        def datastore = new ConnectionsDatastore(
                connections: [tenant1: Stub(Datastore), overridden: Stub(Datastore)], tenantResolver: tenantResolver)

        expect:
        resolverFor(datastore, 'default').findDatastore(TenantEntity).is(datastore.connections['overridden'])
    }

    void "findDatastore calls the getTenantResolver set on the meta class of the #role datastore"() {
        given:
        def datastore = new ConnectionsDatastore(connections: [tenant1: Stub(Datastore), overridden: Stub(Datastore)])
        datastore.metaClass.getTenantResolver = { -> new FixedTenantResolver(tenantId: 'overridden') }

        expect:
        resolverFor(datastore, role).findDatastore(TenantEntity).is(datastore.connections['overridden'])

        where:
        role << ['default', 'preferred']
    }

    void "findDatastore calls the getMultiTenancyMode set on the meta class of a datastore"() {
        given: 'a DATABASE mode datastore that is told to be a DISCRIMINATOR mode one'
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def datastore = new ConnectionsDatastore(connections: [tenant1: Stub(Datastore)], tenantResolver: tenantResolver)
        datastore.metaClass.getMultiTenancyMode = { -> MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR }
        def resolver = resolverFor(datastore, 'default')

        expect: 'the qualifier is a tenant of the datastore itself, and a missing tenant is not a failure'
        resolver.findDatastore(TenantEntity, 'tenant1').is(datastore)
        resolver.findDatastore(TenantEntity).is(datastore)
    }

    void "findDatastore calls the getMappingContext set on the meta class of the preferred datastore"() {
        given: 'a preferred datastore whose own mapping context does not know the entity'
        def defaultDs = Stub(Datastore)
        def preferred = new PlainDatastore()
        preferred.metaClass.getMappingContext = { -> Stub(MappingContext) }
        def registry = new GormRegistry()
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)
        registry.registerEntityDatastore(PlainEntity.name, 'secondary', preferred)
        GormEnhancerRegistry.instance.setPreferredDatastore(preferred)

        expect:
        new GormApiResolver(registry).findDatastore(PlainEntity).is(preferred)
    }

    void "findDatastore calls the datastore and tenant resolver through invokeMethod if they are interceptable"() {
        given:
        def datastore = new InterceptableDatastore(
                connections: [secondary: Stub(Datastore), tenant1: Stub(Datastore), overridden: Stub(Datastore)],
                tenantResolver: new InterceptableTenantResolver())
        def resolver = resolverFor(datastore, 'default')

        when:
        def connection = resolver.findDatastore(TenantEntity, 'secondary')
        def tenant = resolver.findDatastore(TenantEntity)

        then:
        connection.is(datastore.connections['overridden'])
        tenant.is(datastore.connections['overridden'])
        datastore.requested == ['secondary', 'intercepted']
    }

    /**
     * A resolver for a multi-tenant entity whose datastore is the default one, or the preferred one of the thread.
     */
    private GormApiResolver resolverFor(ConnectionsDatastore datastore, String role) {
        def registry = new GormRegistry()
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, datastore)
        if (role == 'preferred') {
            datastore.mappingContext = Stub(MappingContext)
            GormEnhancerRegistry.instance.setPreferredDatastore(datastore)
        }
        new GormApiResolver(registry)
    }

    void "findDatastore asks a registry that overrides #method for the datastores of an entity"() {
        given: 'an entity with a single datastore, and an active session of one that only the override maps it to'
        def booksDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        def registry = registryType.getDeclaredConstructor().newInstance()
        registry.books = booksDs
        def defaultDs = Stub(Datastore)
        registry.registerDatastore(defaultDs)
        registry.registerDatastore('books', booksDs)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        registry.apiResolver.findDatastore(PlainEntity).is(booksDs)

        where:
        method                           | registryType
        'isDatastoreRegisteredForEntity' | RegisteringRegistry
        'getDatastore(String, String)'   | RoutingRegistry
    }

    void "a registry that overrides how entity names are normalized resolves the APIs, datastore and entity of a class"() {
        given: 'a registry that lowercases the names it is given, and an entity with a datastore of its own'
        def registry = new LowerCaseRegistry()
        def persistentEntity = Stub(PersistentEntity)
        def mappingContext = Stub(MappingContext) {
            getMappingFactory() >> null
            getPersistentEntity(_) >> { String name -> name == PlainEntity.name ? persistentEntity : null }
        }
        def datastore = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        def datastoreResolver = Stub(DatastoreResolver) {
            resolve() >> datastore
        }
        def staticApi = new GormStaticApi(PlainEntity, mappingContext, [], datastoreResolver, ConnectionSource.DEFAULT, registry)
        def instanceApi = new GormInstanceApi(PlainEntity, mappingContext, datastoreResolver, registry)
        def validationApi = new GormValidationApi(PlainEntity, mappingContext, datastoreResolver, registry)

        when:
        registry.registerDatastore(Stub(Datastore))
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, datastore)
        registry.registerApi(PlainEntity.name, staticApi, instanceApi, validationApi)

        then:
        verifyAll {
            registry.normalizeEntityKey(PlainEntity) == PlainEntity.name.toLowerCase(Locale.ENGLISH)
            registry.resolveStaticApi(PlainEntity).is(staticApi)
            registry.resolveInstanceApi(PlainEntity).is(instanceApi)
            registry.resolveValidationApi(PlainEntity).is(validationApi)
            registry.getDatastore(PlainEntity).is(datastore)
            registry.apiResolver.findDatastore(PlainEntity).is(datastore)
            registry.apiResolver.findEntity(PlainEntity).is(persistentEntity)
        }
    }

    void "#method does not keep the class it is given, or its class loader, in memory"() {
        given:
        def registry = new GormRegistry()
        registry.registerDatastore(new PlainDatastore())

        when:
        def references = lookUpTemporaryClasses(registry.apiResolver, method == 'findEntity')

        then:
        references.size() == 20
        areCollected(references)

        and: 'the registry is still in use'
        registry.apiResolver.findDatastore(PlainEntity).is(registry.defaultDatastore)

        where:
        method << ['findDatastore', 'findEntity']
    }

    /**
     * Statically compiled, so that no call site or meta class of the test refers to a temporary class.
     */
    @CompileStatic
    private static List<WeakReference<Object>> lookUpTemporaryClasses(GormApiResolver resolver, boolean entity) {
        List<WeakReference<Object>> references = []
        for (int i = 0; i < 10; i++) {
            URLClassLoader loader = new URLClassLoader(new URL[0], GormApiResolverSpec.classLoader)
            InvocationHandler handler = { Object proxy, Method method, Object[] args -> null } as InvocationHandler
            Class<?> temporary = Proxy.newProxyInstance(loader, [TemporaryEntity] as Class<?>[], handler).getClass()
            boolean ownLoader = temporary.getClassLoader() == loader
            assert ownLoader
            if (entity) {
                resolver.findEntity(temporary)
            }
            else {
                resolver.findDatastore(temporary)
            }
            references.add(new WeakReference<Object>(temporary))
            references.add(new WeakReference<Object>(loader))
        }
        return references
    }

    @CompileStatic
    private static boolean areCollected(List<WeakReference<Object>> references) {
        for (int i = 0; i < 50; i++) {
            System.gc()
            if (references.every { WeakReference<Object> reference -> reference.get() == null }) {
                return true
            }
            Thread.sleep(20)
        }
        return false
    }

    void "findDatastoreByType returns the exact registered type"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def datastore = Stub(Datastore)
        registry.datastoresByType.put(Datastore, datastore)

        expect:
        resolver.findDatastoreByType(Datastore) == datastore
    }

    void "findDatastoreByType falls back to an assignable supertype"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def datastore = Stub(SubDatastore)
        registry.datastoresByType.put(SubDatastore, datastore)

        expect:
        resolver.findDatastoreByType(Datastore) == datastore
    }

    void "findDatastoreByType throws when nothing matches"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)

        when:
        resolver.findDatastoreByType(Datastore)

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('Datastore')
    }

    void "findSingleDatastore returns the default-qualified datastore when more than one qualifier is registered"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(Datastore)
        def secondaryDs = Stub(Datastore)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, defaultDs)
        registry.datastoresByQualifier.put('secondary', secondaryDs)

        expect:
        resolver.findSingleDatastore() == defaultDs
    }

    void 'findSingleDatastore returns the default-qualified datastore, not the one of the tenant bound for it, in DATABASE mode'() {
        given:
        final registry = new GormRegistry()
        final resolver = new GormApiResolver(registry)
        final defaultDs = Stub(MultiTenantCapableDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
        }
        final tenantDs = Stub(Datastore)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, defaultDs)
        registry.datastoresByQualifier.put('tenant1', tenantDs)

        expect:
        CurrentTenantHolder.withTenant(defaultDs, 'tenant1') { resolver.findSingleDatastore() }.is(defaultDs)
    }

    void 'findSingleDatastore returns the default-qualified datastore while a session of another qualifier is bound'() {
        given:
        var registry = new GormRegistry()
        var resolver = new GormApiResolver(registry)
        var defaultDs = Stub(Datastore)
        var secondaryDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, defaultDs)
        registry.datastoresByQualifier.put('secondary', secondaryDs)
        TransactionSynchronizationManager.bindResource(secondaryDs, new Object())

        expect:
        resolver.findSingleDatastore().is(defaultDs)

        cleanup:
        TransactionSynchronizationManager.unbindResource(secondaryDs)
    }

    void "findSingleDatastore returns the default-qualified datastore when exactly one is registered under DEFAULT"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(Datastore)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, defaultDs)

        expect:
        resolver.findSingleDatastore() == defaultDs
    }

    void "findSingleDatastore returns the sole non-default qualifier when only one is registered"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def onlyDs = Stub(Datastore)
        registry.datastoresByQualifier.put('secondary', onlyDs)

        expect:
        resolver.findSingleDatastore() == onlyDs
    }

    void "findSingleDatastore throws when no datastore is configured at all"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)

        when:
        resolver.findSingleDatastore()

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('No GORM implementations configured')
    }

    void "findSingleDatastore throws when more than one implementation is configured by type only"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        registry.datastoresByType.put(Datastore, Stub(Datastore))
        registry.datastoresByType.put(SubDatastore, Stub(SubDatastore))

        when:
        resolver.findSingleDatastore()

        then:
        IllegalStateException ex = thrown()
        ex.message.contains('More than one GORM implementation is configured')
    }

    void "findSingleDatastore falls back to the sole type-registered datastore when no qualifiers exist"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def onlyDs = Stub(Datastore)
        registry.datastoresByType.put(Datastore, onlyDs)

        expect:
        resolver.findSingleDatastore() == onlyDs
    }

    void "findServiceDatastore returns the entity-specific default datastore when mapped"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def mappedDs = Stub(Datastore)
        def otherDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, mappedDs)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, otherDs)

        expect:
        resolver.findServiceDatastore(PlainEntity) == mappedDs
    }

    void "findServiceDatastore falls back to the single configured datastore when the entity is null"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def onlyDs = Stub(Datastore)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, onlyDs)

        expect:
        resolver.findServiceDatastore(null) == onlyDs
    }

    void "findServiceDatastore falls back to the single configured datastore when the entity is unmapped"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def onlyDs = Stub(Datastore)
        registry.datastoresByQualifier.put(ConnectionSource.DEFAULT, onlyDs)

        expect:
        resolver.findServiceDatastore(PlainEntity) == onlyDs
    }

    void "findEntity resolves the persistent entity from the default datastore for a non-multi-tenant class"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def persistentEntity = Stub(PersistentEntity)
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(PlainEntity.name) >> persistentEntity
        }
        def datastore = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, datastore)

        expect:
        resolver.findEntity(PlainEntity) == persistentEntity
    }

    void "findEntity resolves the tenant-qualified datastore for a multi-tenant class using the current tenant"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantPersistentEntity = Stub(PersistentEntity)
        def tenantMappingContext = Stub(MappingContext) {
            getPersistentEntity(TenantEntity.name) >> tenantPersistentEntity
        }
        def tenantResolver = Stub(TenantResolver)
        def defaultDs = Stub(MixedDatastore) {
            getTenantResolver() >> tenantResolver
        }
        def tenantDs = Stub(Datastore) {
            getMappingContext() >> tenantMappingContext
        }
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)
        registry.datastoresByQualifier.put('tenant1', tenantDs)
        CurrentTenantHolder.set(defaultDs, 'tenant1')

        expect:
        resolver.findEntity(TenantEntity) == tenantPersistentEntity

        cleanup:
        CurrentTenantHolder.remove(defaultDs)
    }

    void "findEntity falls back to the DEFAULT qualifier when tenant resolution fails for a multi-tenant class"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def persistentEntity = Stub(PersistentEntity)
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(TenantEntity.name) >> persistentEntity
        }
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def defaultDs = Stub(MixedDatastore) {
            getTenantResolver() >> tenantResolver
            getMappingContext() >> mappingContext
        }
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        resolver.findEntity(TenantEntity) == persistentEntity
    }

    void "PreferredDatastoreSelector returns null when there is no preferred datastore"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)

        expect:
        selector.select(registry, stateRegistry, PlainEntity, null, PlainEntity.name, 0, resolver) == null
    }

    void "PreferredDatastoreSelector returns null when the preferred datastore does not map the requested entity"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(PlainEntity.name) >> null
        }
        def preferred = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, PlainEntity, null, PlainEntity.name, 0, resolver) == null
    }

    void "PreferredDatastoreSelector returns null when a different datastore owns the entity's default mapping"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(PlainEntity.name) >> Stub(PersistentEntity)
        }
        def preferred = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        def owningDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, owningDs)
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, PlainEntity, null, PlainEntity.name, 0, resolver) == null
    }

    void "PreferredDatastoreSelector returns the preferred datastore directly for a non-multi-tenant entity"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def preferred = Stub(Datastore)
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, null, null, null, 0, resolver) == preferred
    }

    void "PreferredDatastoreSelector re-resolves via the tenant id when the preferred datastore is multi-tenant"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def preferred = Stub(MixedDatastore)
        def tenantDs = Stub(Datastore)
        registry.datastoresByQualifier.put('tenant1', tenantDs)
        stateRegistry.setPreferredDatastore(preferred)
        CurrentTenantHolder.set(preferred, 'tenant1')

        expect:
        selector.select(registry, stateRegistry, TenantEntity, null, null, 0, resolver) == tenantDs

        cleanup:
        CurrentTenantHolder.remove(preferred)
    }

    void "PreferredDatastoreSelector re-throws TenantNotFoundException for a multi-tenant entity"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def preferred = Stub(MixedDatastore) {
            getTenantResolver() >> tenantResolver
        }
        stateRegistry.setPreferredDatastore(preferred)

        when:
        selector.select(registry, stateRegistry, TenantEntity, null, null, 0, resolver)

        then:
        thrown(TenantNotFoundException)
    }

    void "PreferredDatastoreSelector swallows tenant resolution failures for a non-multi-tenant entity and returns the preferred datastore"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def preferred = Stub(MixedDatastore) {
            getTenantResolver() >> tenantResolver
        }
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, PlainEntity, null, null, 0, resolver) == preferred
    }

    void "PreferredDatastoreSelector resolves a qualified connection from a preferred multi-connection datastore"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def connectionDs = Stub(Datastore)
        def preferred = Stub(MultipleConnectionSourceDatastore) {
            getDatastoreForConnection('secondary') >> connectionDs
        }
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, null, 'secondary', null, 0, resolver) == connectionDs
    }

    void "PreferredDatastoreSelector returns null when the preferred datastore cannot resolve the connection qualifier"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def preferred = Stub(Datastore)
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, null, 'secondary', null, 0, resolver) == null
    }

    void "PreferredDatastoreSelector swallows connection resolution failures on a multi-connection preferred datastore"() {
        given:
        def selector = new PreferredDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def preferred = Stub(MultipleConnectionSourceDatastore) {
            getDatastoreForConnection('secondary') >> { throw new IllegalStateException('boom') }
        }
        stateRegistry.setPreferredDatastore(preferred)

        expect:
        selector.select(registry, stateRegistry, null, 'secondary', null, 0, resolver) == null
    }

    void "QualifiedDatastoreSelector returns a datastore directly bound to the qualifier in the transaction sync manager"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def bound = Stub(Datastore)
        TransactionSynchronizationManager.bindResource('secondary', bound)

        expect:
        selector.select(registry, stateRegistry, null, 'secondary', 0) == bound

        cleanup:
        TransactionSynchronizationManager.unbindResource('secondary')
    }

    void "QualifiedDatastoreSelector returns the entity-specific mapped datastore for the qualifier"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def mappedDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, 'tenant1', mappedDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'tenant1', 0) == mappedDs
    }

    void "QualifiedDatastoreSelector returns the DISCRIMINATOR-mode default datastore for a logical tenant qualifier"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'tenant1', 0) == defaultDs
    }

    void "QualifiedDatastoreSelector resolves a connection-source qualifier via a multi-connection default datastore"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def connectionDs = Stub(Datastore)
        def defaultDs = Stub(MultipleConnectionSourceDatastore) {
            getDatastoreForConnection('secondary') >> connectionDs
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'secondary', 0) == connectionDs
    }

    void "QualifiedDatastoreSelector swallows connection resolution failures and falls back to the default datastore"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def defaultDs = Stub(MultipleConnectionSourceDatastore) {
            getDatastoreForConnection('secondary') >> { throw new IllegalStateException('boom') }
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'secondary', 0) == defaultDs
    }

    void "QualifiedDatastoreSelector resolves a tenant id via a multi-tenant-capable default datastore"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def tenantDs = Stub(Datastore)
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.SCHEMA
            getDatastoreForTenantId('tenant1') >> tenantDs
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'tenant1', 0) == tenantDs
    }

    void "QualifiedDatastoreSelector swallows tenant id resolution failures and falls back to the default datastore"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.SCHEMA
            getDatastoreForTenantId('tenant1') >> { throw new TenantNotFoundException() }
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'tenant1', 0) == defaultDs
    }

    void "QualifiedDatastoreSelector falls back to the plain default datastore when nothing else resolves the qualifier"() {
        given:
        def selector = new QualifiedDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def defaultDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity.name, 'tenant1', 0) == defaultDs
    }

    void "ActiveSessionDatastoreSelector returns the entity-matching datastore with an active session"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, activeDs)
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        selector.select(registry, PlainEntity.name) == activeDs

        cleanup:
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "ActiveSessionDatastoreSelector ignores sessions bound for unrelated datastores"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def unrelatedActiveDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        def mappedDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, mappedDs)
        TransactionSynchronizationManager.bindResource(unrelatedActiveDs, new Object())

        expect:
        selector.select(registry, PlainEntity.name) == null

        cleanup:
        TransactionSynchronizationManager.unbindResource(unrelatedActiveDs)
    }

    void "ActiveSessionDatastoreSelector skips a DATABASE-mode datastore whose active connection does not match the resolved tenant"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(MixedDatastore) {
            hasCurrentSession() >> true
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getConnectionSources() >> Stub(ConnectionSources) {
                getDefaultConnectionSource() >> Stub(ConnectionSource) {
                    getName() >> 'tenant2'
                }
            }
        }
        def persistentEntity = Stub(PersistentEntity) {
            isMultiTenant() >> true
        }
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(TenantEntity.name) >> persistentEntity
        }
        activeDs.getMappingContext() >> mappingContext
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, activeDs)
        CurrentTenantHolder.set(activeDs, 'tenant1')
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        selector.select(registry, TenantEntity.name) == null

        cleanup:
        CurrentTenantHolder.remove(activeDs)
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "ActiveSessionDatastoreSelector returns a DATABASE-mode datastore whose active connection matches the resolved tenant"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(MixedDatastore) {
            hasCurrentSession() >> true
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getConnectionSources() >> Stub(ConnectionSources) {
                getDefaultConnectionSource() >> Stub(ConnectionSource) {
                    getName() >> 'tenant1'
                }
            }
        }
        def persistentEntity = Stub(PersistentEntity) {
            isMultiTenant() >> true
        }
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(TenantEntity.name) >> persistentEntity
        }
        activeDs.getMappingContext() >> mappingContext
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, activeDs)
        CurrentTenantHolder.set(activeDs, 'tenant1')
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        selector.select(registry, TenantEntity.name) == activeDs

        cleanup:
        CurrentTenantHolder.remove(activeDs)
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "ActiveSessionDatastoreSelector skips a DATABASE-mode datastore when the tenant cannot be resolved"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def activeDs = Stub(MixedDatastore) {
            hasCurrentSession() >> true
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getTenantResolver() >> tenantResolver
        }
        def persistentEntity = Stub(PersistentEntity) {
            isMultiTenant() >> true
        }
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(TenantEntity.name) >> persistentEntity
        }
        activeDs.getMappingContext() >> mappingContext
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, activeDs)
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        selector.select(registry, TenantEntity.name) == null

        cleanup:
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "ActiveSessionDatastoreSelector skips a DATABASE-mode datastore whose active connection is still DEFAULT"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(MixedDatastore) {
            hasCurrentSession() >> true
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getConnectionSources() >> Stub(ConnectionSources) {
                getDefaultConnectionSource() >> Stub(ConnectionSource) {
                    getName() >> ConnectionSource.DEFAULT
                }
            }
        }
        def persistentEntity = Stub(PersistentEntity) {
            isMultiTenant() >> true
        }
        def mappingContext = Stub(MappingContext) {
            getPersistentEntity(TenantEntity.name) >> persistentEntity
        }
        activeDs.getMappingContext() >> mappingContext
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, activeDs)
        CurrentTenantHolder.set(activeDs, 'tenant1')
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        selector.select(registry, TenantEntity.name) == null

        cleanup:
        CurrentTenantHolder.remove(activeDs)
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "ActiveSessionDatastoreSelector skips a single-tenant-context DEFAULT-connection datastore when no className is given"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(MixedDatastore) {
            hasCurrentSession() >> true
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getConnectionSources() >> Stub(ConnectionSources) {
                getDefaultConnectionSource() >> Stub(ConnectionSource) {
                    getName() >> ConnectionSource.DEFAULT
                }
            }
        }
        registry.allDatastores.add(activeDs)
        TransactionSynchronizationManager.bindResource(activeDs, new Object())

        expect:
        selector.select(registry, null) == null

        cleanup:
        TransactionSynchronizationManager.unbindResource(activeDs)
    }

    void "ActiveSessionDatastoreSelector falls back to iterating allDatastores when nothing is bound in the transaction sync manager"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.allDatastores.add(activeDs)

        expect:
        selector.select(registry, null) == activeDs
    }

    void "ActiveSessionDatastoreSelector falls back to iterating allDatastores for a specific entity className"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        def activeDs = Stub(Datastore) {
            hasCurrentSession() >> true
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, activeDs)
        registry.allDatastores.add(activeDs)

        expect:
        selector.select(registry, PlainEntity.name) == activeDs
    }

    void "ActiveSessionDatastoreSelector skips the fallback iteration when more than ten datastores are registered"() {
        given:
        def selector = new ActiveSessionDatastoreSelector()
        def registry = new GormRegistry()
        (1..11).each { i ->
            registry.allDatastores.add(Stub(Datastore) {
                hasCurrentSession() >> true
            })
        }

        expect:
        selector.select(registry, null) == null
    }

    void "DefaultDatastoreSelector returns a non-multi-tenant default datastore directly"() {
        given:
        def selector = new DefaultDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(Datastore)
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity, PlainEntity.name, 0, resolver) == defaultDs
    }

    void "DefaultDatastoreSelector returns the default datastore when the resolved tenant id is DEFAULT"() {
        given:
        def selector = new DefaultDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(MixedDatastore)
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)
        CurrentTenantHolder.set(defaultDs, ConnectionSource.DEFAULT)

        expect:
        selector.select(registry, stateRegistry, TenantEntity, TenantEntity.name, 0, resolver) == defaultDs

        cleanup:
        CurrentTenantHolder.remove(defaultDs)
    }

    void "DefaultDatastoreSelector recursively resolves the tenant-qualified datastore when the current tenant is not DEFAULT"() {
        given:
        def selector = new DefaultDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def defaultDs = Stub(MixedDatastore)
        def tenantDs = Stub(Datastore)
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)
        registry.datastoresByQualifier.put('tenant1', tenantDs)
        CurrentTenantHolder.set(defaultDs, 'tenant1')

        expect:
        selector.select(registry, stateRegistry, TenantEntity, TenantEntity.name, 0, resolver) == tenantDs

        cleanup:
        CurrentTenantHolder.remove(defaultDs)
    }

    void "DefaultDatastoreSelector re-throws TenantNotFoundException for a DATABASE-mode multi-tenant entity"() {
        given:
        def selector = new DefaultDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getTenantResolver() >> tenantResolver
        }
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)

        when:
        selector.select(registry, stateRegistry, TenantEntity, TenantEntity.name, 0, resolver)

        then:
        thrown(TenantNotFoundException)
    }

    void "DefaultDatastoreSelector swallows TenantNotFoundException for a DISCRIMINATOR-mode multi-tenant entity"() {
        given:
        def selector = new DefaultDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR
            getTenantResolver() >> tenantResolver
        }
        registry.registerEntityDatastore(TenantEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, TenantEntity, TenantEntity.name, 0, resolver) == defaultDs
    }

    void "DefaultDatastoreSelector swallows TenantNotFoundException for a non-multi-tenant entity class"() {
        given:
        def selector = new DefaultDatastoreSelector()
        def registry = new GormRegistry()
        def stateRegistry = new GormEnhancerRegistry()
        def resolver = new GormApiResolver(registry)
        def tenantResolver = Stub(TenantResolver) {
            resolveTenantIdentifier() >> { throw new TenantNotFoundException() }
        }
        def defaultDs = Stub(MixedDatastore) {
            getMultiTenancyMode() >> MultiTenancySettings.MultiTenancyMode.DATABASE
            getTenantResolver() >> tenantResolver
        }
        registry.registerEntityDatastore(PlainEntity.name, ConnectionSource.DEFAULT, defaultDs)

        expect:
        selector.select(registry, stateRegistry, PlainEntity, PlainEntity.name, 0, resolver) == defaultDs
    }

    void "findEntity looks up a dollar-named proxy by the unwrapped entity name"() {
        given:
        def registry = new GormRegistry()
        def resolver = new GormApiResolver(registry)
        def persistentEntity = Stub(PersistentEntity)
        def mappingContext = Mock(MappingContext)
        def datastore = Stub(Datastore) {
            getMappingContext() >> mappingContext
        }
        registry.registerEntityDatastore(GormApiResolverProxyEntity.name, ConnectionSource.DEFAULT, datastore)

        when:
        def stock = resolver.findEntity(GormApiResolverProxyEntity$HibernateProxy)
        def wrapped = resolver.findEntity(GormApiResolverProxyEntity$HibernateProxy$ByteBuddy$Wrapper)

        then:
        2 * mappingContext.getPersistentEntity(GormApiResolverProxyEntity.name) >> persistentEntity
        stock == persistentEntity
        wrapped == persistentEntity
    }

    interface SubDatastore extends Datastore {}
    interface MultipleConnectionSourceDatastore extends Datastore, MultipleConnectionSourceCapableDatastore {}
    interface MixedDatastore extends MultiTenantCapableDatastore, MultipleConnectionSourceCapableDatastore, Datastore {}

    interface TemporaryEntity {}

    @AutoImplement
    static class PlainDatastore implements Datastore {
    }

    static class OverloadedTenantDatastore extends PlainDatastore implements MultiTenantCapableDatastore<Object, ConnectionSourceSettings> {

        Datastore byString
        Datastore bySerializable
        final MultiTenancySettings.MultiTenancyMode multiTenancyMode = MultiTenancySettings.MultiTenancyMode.DATABASE
        final TenantResolver tenantResolver = null
        final ConnectionSources<Object, ConnectionSourceSettings> connectionSources = null

        @Override
        <T1> T1 withNewSession(Serializable tenantId, Closure<T1> callable) {
            callable.call()
        }

        @Override
        Datastore getDatastoreForTenantId(Serializable tenantId) {
            bySerializable
        }

        Datastore getDatastoreForTenantId(String tenantId) {
            byString
        }
    }

    static class ConnectionsDatastore extends PlainDatastore
            implements MultiTenantCapableDatastore<Object, ConnectionSourceSettings>, MultipleConnectionSourceCapableDatastore {

        Map<String, Datastore> connections
        MappingContext mappingContext
        TenantResolver tenantResolver = new FixedTenantResolver()
        final MultiTenancySettings.MultiTenancyMode multiTenancyMode = MultiTenancySettings.MultiTenancyMode.DATABASE
        final ConnectionSources<Object, ConnectionSourceSettings> connectionSources = null

        @Override
        <T1> T1 withNewSession(Serializable tenantId, Closure<T1> callable) {
            callable.call()
        }

        @Override
        Datastore getDatastoreForTenantId(Serializable tenantId) {
            connections[tenantId.toString()]
        }

        @Override
        Datastore getDatastoreForConnection(String connectionName) {
            connections[connectionName]
        }
    }

    static class InterceptableDatastore extends ConnectionsDatastore implements GroovyInterceptable {

        final List<String> requested = []

        @Override
        Object invokeMethod(String name, Object args) {
            if (name == 'getDatastoreForConnection') {
                requested << ((Object[]) args)[0]
                return connections['overridden']
            }
            metaClass.getMetaMethod(name, (Object[]) args).invoke(this, (Object[]) args)
        }
    }

    static class FixedTenantResolver implements TenantResolver {

        Serializable tenantId = 'tenant1'

        @Override
        Serializable resolveTenantIdentifier() {
            tenantId
        }
    }

    static class InterceptableTenantResolver extends FixedTenantResolver implements GroovyInterceptable {

        @Override
        Object invokeMethod(String name, Object args) {
            'intercepted'
        }
    }

    static class ConnectionCategory {

        static Datastore getDatastoreForConnection(ConnectionsDatastore self, String connectionName) {
            self.connections['overridden']
        }
    }

    static class TenantIdentifierCategory {

        static Serializable resolveTenantIdentifier(FixedTenantResolver self) {
            'overridden'
        }
    }

    static class RegisteringRegistry extends GormRegistry {

        Datastore books

        @Override
        boolean isDatastoreRegisteredForEntity(String className, Datastore datastore) {
            datastore.is(books) || super.isDatastoreRegisteredForEntity(className, datastore)
        }
    }

    static class RoutingRegistry extends GormRegistry {

        Datastore books

        @Override
        Datastore getDatastore(String className, String qualifier) {
            className == PlainEntity.name ? books : super.getDatastore(className, qualifier)
        }
    }

    static class LowerCaseRegistry extends GormRegistry {

        @Override
        String normalizeEntityKey(Object entityKey) {
            String normalized = super.normalizeEntityKey(entityKey)
            entityKey instanceof String ? normalized?.toLowerCase(Locale.ENGLISH) : normalized
        }
    }

    static class PlainEntity {
        Long id
    }

    static class TenantEntity implements MultiTenant<TenantEntity> {
        Long id
    }
}

class GormApiResolverProxyEntity {
}

class GormApiResolverProxyEntity$HibernateProxy extends GormApiResolverProxyEntity {
}

class GormApiResolverProxyEntity$HibernateProxy$ByteBuddy$Wrapper extends GormApiResolverProxyEntity$HibernateProxy {
}
