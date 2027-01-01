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

import java.lang.reflect.UndeclaredThrowableException

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.codehaus.groovy.runtime.GroovyCategorySupport
import org.codehaus.groovy.runtime.InvokerHelper
import org.codehaus.groovy.runtime.ScriptBytecodeAdapter

import jakarta.persistence.FlushModeType
import jakarta.persistence.LockModeType

import org.springframework.core.convert.ConversionFailedException
import org.springframework.core.convert.ConversionService
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.DefaultTransactionDefinition

import grails.gorm.CriteriaBuilder
import grails.gorm.DetachedCriteria
import grails.gorm.api.GormAllOperations
import grails.gorm.api.GormInstanceOperations
import grails.gorm.api.GormStaticOperations
import grails.gorm.multitenancy.CurrentTenantHolder
import grails.gorm.multitenancy.Tenants
import grails.gorm.transactions.GrailsTransactionTemplate
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampingDatastore
import org.grails.datastore.gorm.finders.FinderMethod
import org.grails.datastore.gorm.internal.RefreshLockArguments
import org.grails.datastore.gorm.transactions.DefaultTransactionTemplateFactory
import org.grails.datastore.gorm.transactions.TransactionTemplateFactory
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.core.SessionCallback
import org.grails.datastore.mapping.core.SessionImplementor
import org.grails.datastore.mapping.core.StatelessDatastore
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.core.connections.ConnectionSources
import org.grails.datastore.mapping.core.connections.ConnectionSourcesProvider
import org.grails.datastore.mapping.core.impl.PendingInsert
import org.grails.datastore.mapping.engine.AssociationQueryExecutor
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings.MultiTenancyMode
import org.grails.datastore.mapping.multitenancy.MultiTenantCapableDatastore
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.BuildableCriteria
import org.grails.datastore.mapping.transactions.TransactionCapableDatastore

/**
 * Static methods for GORM
 *
 * @author Graeme Rocher
 */
@CompileDynamic
@Slf4j
class GormStaticApi<D> extends AbstractGormApi<D> implements GormAllOperations<D> {

    private static final TransactionTemplateFactory DEFAULT_TRANSACTION_TEMPLATE_FACTORY = new DefaultTransactionTemplateFactory()

    // Keep dynamic finder and query dispatch in the caller, without Groovy's per-call SAM proxy.
    @CompileStatic
    private static final class ClosureSessionCallback<T> implements SessionCallback<T> {
        private final Closure<T> callable

        ClosureSessionCallback(Closure<T> callable) {
            this.callable = callable
        }

        @Override
        T doInSession(Session session) {
            try {
                return callable.call(session)
            } catch (Throwable t) {
                Throwable failure = t instanceof GroovyRuntimeException
                        ? ScriptBytecodeAdapter.unwrap((GroovyRuntimeException) t)
                        : t
                if (failure instanceof RuntimeException) {
                    throw (RuntimeException) failure
                }
                if (failure instanceof Error) {
                    throw (Error) failure
                }
                throw new UndeclaredThrowableException(failure)
            }
        }
    }

    /**
     * Whether an API class overrides {@link GormStaticApi#inConnectionScope}, resolved once per class.
     */
    @CompileStatic
    private static final class ConnectionScopeOverride extends ClassValue<Boolean> {

        static final ConnectionScopeOverride INSTANCE = new ConnectionScopeOverride()

        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> current = type; current != GormStaticApi; current = current.superclass) {
                try {
                    current.getDeclaredMethod('inConnectionScope', Closure)
                    return true
                }
                catch (NoSuchMethodException ignored) {
                    // not declared here, look in the superclass
                }
            }
            return false
        }
    }

    /**
     * Whether a {@link MetaClass} class should be invoked through the sender-aware six-argument
     * {@link MetaClass#invokeMethod(Class, Object, String, Object[], boolean, boolean)} overload rather
     * than the three-argument {@link MetaClass#invokeMethod(Object, String, Object[])} overload,
     * matching Groovy's own invokedynamic call-site selection.
     */
    @CompileStatic
    private static final class SenderAwareMetaClassDispatch extends ClassValue<Boolean> {

        static final SenderAwareMetaClassDispatch INSTANCE = new SenderAwareMetaClassDispatch()

        @Override
        protected Boolean computeValue(Class<?> type) {
            if (MetaClassImpl.isAssignableFrom(type)) {
                return true
            }
            try {
                Class<?> threeArgDeclarer = type.getMethod('invokeMethod', Object, String, Object[]).declaringClass
                Class<?> sixArgDeclarer = type.getMethod(
                        'invokeMethod', Class, Object, String, Object[], boolean, boolean).declaringClass
                return threeArgDeclarer.isAssignableFrom(sixArgDeclarer)
            }
            catch (NoSuchMethodException ignored) {
                return true
            }
        }
    }

    protected final List<FinderMethod> finders

    /**
     * The multi-tenancy mode of the datastore this API was created for, resolved once at
     * construction time. Retained for source/binary compatibility with out-of-tree
     * {@code GormStaticApi} subclasses that reference this field directly.
     */
    protected final MultiTenancyMode multiTenancyMode

    @Deprecated
    GormStaticApi(Class<D> persistentClass, Datastore datastore, List<FinderMethod> finders) {
        this(persistentClass, datastore?.mappingContext, finders, datastore != null ? ({ datastore } as DatastoreResolver) : null, ConnectionSource.DEFAULT, null)
    }

    @Deprecated
    GormStaticApi(Class<D> persistentClass, Datastore datastore, List<FinderMethod> finders, PlatformTransactionManager transactionManager) {
        this(persistentClass, datastore?.mappingContext, finders, datastore != null ? ({ datastore } as DatastoreResolver) : null, ConnectionSource.DEFAULT, null)
    }

    GormStaticApi(Class<D> persistentClass, MappingContext mappingContext, List<FinderMethod> finders) {
        this(persistentClass, mappingContext, finders, null, ConnectionSource.DEFAULT, null)
    }

    GormStaticApi(Class<D> persistentClass, MappingContext mappingContext, List<FinderMethod> finders, String qualifier) {
        this(persistentClass, mappingContext, finders, null, qualifier, null)
    }

    GormStaticApi(Class<D> persistentClass, MappingContext mappingContext, List<FinderMethod> finders, DatastoreResolver resolver, String qualifier) {
        this(persistentClass, mappingContext, finders, resolver, qualifier, null)
    }

    GormStaticApi(Class<D> persistentClass, MappingContext mappingContext, List<FinderMethod> finders, DatastoreResolver resolver, String qualifier, GormRegistry registry) {
        super(persistentClass, mappingContext, resolver, qualifier, registry)
        this.finders = finders
        this.multiTenancyMode = resolveMultiTenancyMode(resolver)
    }

    /**
     * Resolves the multi-tenancy mode from the datastore this API is bound to. Safe to call at
     * construction time: every code path that constructs a {@code GormStaticApi} passes either
     * {@code null} or a resolver already bound to a concrete, already-registered datastore (see
     * {@code GormRegistry.createStaticApi}) — never a tenant-resolving resolver that could throw
     * before a tenant context is bound.
     */
    private static MultiTenancyMode resolveMultiTenancyMode(DatastoreResolver resolver) {
        Datastore ds = resolver?.resolve()
        if (ds instanceof ConnectionSourcesProvider) {
            def defaultConnectionSource = ((ConnectionSourcesProvider) ds).connectionSources.defaultConnectionSource
            return defaultConnectionSource.settings.multiTenancy.mode
        }
        return MultiTenancyMode.NONE
    }

    @Override
    PlatformTransactionManager getTransactionManager() {
        Datastore ds = getDatastore()
        if (ds instanceof TransactionCapableDatastore) {
            return ((TransactionCapableDatastore)ds).getTransactionManager()
        }
        return null
    }

    @Override
    protected <T1> T1 executeQualified(String qualifier, SessionCallback<T1> callback) {
        GormStaticApi<D> qualifiedApi = registry.findStaticApi(persistentClass, qualifier)
        if (qualifiedApi != null && qualifiedApi != this) {
            return (T1) qualifiedApi.execute(callback)
        }
        return DatastoreUtils.execute(getDatastore(), callback)
    }

    @Override
    PersistentEntity getGormPersistentEntity() {
        PersistentEntity entity = qualifier != null ? registry.apiResolver.findEntity(persistentClass, qualifier) : null
        if (entity == null) {
            entity = super.getGormPersistentEntity()
        }
        if (entity == null) {
            entity = registry.apiResolver.findEntity(persistentClass)
        }
        // Final fallback: resolve from the mapping context captured when this API was constructed.
        // Entity metadata is identical across tenants/connections (only the datastore/session differs),
        // so this stable reference is the most reliable source and avoids a null entity when runtime
        // registry resolution is disturbed by cross-spec state — e.g. a qualified API created by
        // withTenant(tenantId) for DISCRIMINATOR/SCHEMA multi-tenancy.
        if (entity == null && mappingContext != null) {
            entity = mappingContext.getPersistentEntity(persistentClass.name)
        }
        entity
    }

    @Override
    List<FinderMethod> getGormDynamicFinders() {
        return finders
    }

    /**
     * Returns the listener that sets the timestamp and auditor properties of an instance of the persistent class
     * saved from the calling code. Each datastore has a listener of its own, and so does each connection and each
     * tenant with a database or schema of its own, and a listener only handles the saves made through its own
     * datastore, so this is the listener of the datastore that such a save goes through.
     *
     * @return the listener that handles a save of the persistent class from the calling code
     * @throws IllegalStateException when that datastore has no such listener
     * @since 9.0
     */
    @Override
    AutoTimestampEventListener getAutoTimestampEventListener() {
        // An instance is saved through execute(), which routes a multi-tenant class to the datastore of a bound tenant,
        // so a session of that routing is asked for its datastore, rather than taking the one this API was made for.
        autoTimestampEventListenerOf(execute(new ClosureSessionCallback<Datastore>({ Session session -> session.datastore })))
    }

    /**
     * @param ds the datastore that saves the instances of the persistent class
     * @return the auto-timestamp listener of the datastore
     * @throws IllegalStateException when the datastore has no such listener
     * @since 9.0
     */
    protected AutoTimestampEventListener autoTimestampEventListenerOf(Datastore ds) {
        AutoTimestampEventListener listener = ds instanceof AutoTimestampingDatastore
                ? ((AutoTimestampingDatastore) ds).autoTimestampEventListener
                : null
        if (listener == null) {
            throw new IllegalStateException("The datastore [${ds}] of class [${persistentClass.name}] has no auto-timestamp event listener")
        }
        listener
    }

    GormStaticApi<D> forQualifier(String qualifier) {
        Datastore ds = getDatastore()
        DatastoreResolver resolver = new DatastoreResolver() {
            @Override Datastore resolve() { registry.apiResolver.findDatastore(persistentClass, qualifier) }
        }
        List<FinderMethod> qualifiedFinders = registry.createDynamicFinders(resolver, ds.mappingContext)
        createStaticApi(persistentClass, ds.mappingContext, qualifiedFinders, resolver, qualifier)
    }

    protected GormStaticApi<D> createStaticApi(Class<D> persistentClass, MappingContext mappingContext, List<FinderMethod> finders, DatastoreResolver resolver, String qualifier) {
        new GormStaticApi<D>(persistentClass, mappingContext, finders, resolver, qualifier, registry)
    }

    @Override
    Object methodMissing(String name, Object args) {
        Object[] argsArray = (args instanceof Object[]) ? (Object[]) args : ([args] as Object[])
        for (FinderMethod fm : finders) {
            if (fm.isMethodMatch(name)) {
                return execute(new ClosureSessionCallback<Object>({ Session session ->
                    fm.invoke(persistentClass, name, argsArray)
                }))
            }
        }
        throw new MissingMethodException(name, persistentClass, argsArray)
    }

    @Override
    Object propertyMissing(String name) {
        for (FinderMethod fm : finders) {
            if (fm.isMethodMatch(name)) {
                return { Object... args ->
                    Object[] finderArgs = args == null ? ([null] as Object[]) : args
                    execute(new ClosureSessionCallback<Object>({ Session session ->
                        fm.invoke(persistentClass, name, finderArgs)
                    }))
                }
            }
        }
        
        Datastore ds = getDatastore()
        if (ds instanceof ConnectionSourcesProvider) {
            ConnectionSources sources = ((ConnectionSourcesProvider) ds).connectionSources
            if (sources != null) {
                if (sources.getConnectionSource(name) != null) {
                    return registry.findStaticApi(persistentClass, name)
                }
                if (name.equalsIgnoreCase(ConnectionSource.DEFAULT) || name.equalsIgnoreCase(ConnectionSource.OLD_DEFAULT)) {
                    return registry.findStaticApi(persistentClass, ConnectionSource.DEFAULT)
                }
            }
        }
        // Fallback: the preferred/transactional datastore may be a single-datasource datastore
        // that doesn't expose the named qualifier in its connectionSources. Check the registry
        // directly so that entities mapped to multiple datasources (e.g. datasource 'ALL') can
        // still be accessed via the qualifier even when a single-datasource transaction is active.
        if (registry.getDatastoreByString(persistentClass.name, name) != null) {
            return registry.findStaticApi(persistentClass, name)
        }
        throw new MissingPropertyException(name, persistentClass)
    }

    @Override
    void propertyMissing(String name, Object val) {
        throw new MissingPropertyException(name, persistentClass)
    }

    // GormInstanceOperations delegation
    @Override
    def propertyMissing(D instance, String name) {
        registry.findInstanceApi(persistentClass, qualifier).propertyMissing(instance, name)
    }

    @Override
    boolean instanceOf(D instance, Class cls) {
        registry.findInstanceApi(persistentClass, qualifier).instanceOf(instance, cls)
    }

    @Override
    D lock(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).lock(instance)
    }

    @Override
    def <T1> T1 mutex(D instance, Closure<T1> callable) {
        registry.findInstanceApi(persistentClass, qualifier).mutex(instance, callable)
    }

    @Override
    D refresh(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).refresh(instance)
    }

    @Override
    D refresh(D instance, Map args) {
        registry.findInstanceApi(persistentClass, qualifier).refresh(instance, args)
    }

    @Override
    D save(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).save(instance)
    }

    @Override
    D insert(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).insert(instance)
    }

    @Override
    D insert(D instance, Map params) {
        registry.findInstanceApi(persistentClass, qualifier).insert(instance, params)
    }

    @Override
    D merge(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).merge(instance)
    }

    @Override
    D merge(D instance, Map params) {
        registry.findInstanceApi(persistentClass, qualifier).merge(instance, params)
    }

    @Override
    D save(D instance, boolean validate) {
        registry.findInstanceApi(persistentClass, qualifier).save(instance, validate)
    }

    @Override
    D save(D instance, Map params) {
        registry.findInstanceApi(persistentClass, qualifier).save(instance, params)
    }

    @Override
    Serializable ident(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).ident(instance)
    }

    @Override
    D attach(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).attach(instance)
    }

    @Override
    boolean isAttached(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).isAttached(instance)
    }

    @Override
    void discard(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).discard(instance)
    }

    @Override
    void delete(D instance) {
        registry.findInstanceApi(persistentClass, qualifier).delete(instance)
    }

    @Override
    void delete(D instance, Map params) {
        registry.findInstanceApi(persistentClass, qualifier).delete(instance, params)
    }

    // GormStaticOperations
    @Override
    D get(Serializable id) {
        execute(new ClosureSessionCallback<D>({ Session session ->
            if (id != null && isRetrievedByQuery(session)) {
                return retrieveAllByQuery(session, [id], false)[0]
            }
            session.retrieve(persistentClass, id)
        }))
    }

    @Override
    D read(Serializable id) {
        get(id)
    }

    @Override
    D load(Serializable id) {
        execute(new ClosureSessionCallback<D>({ Session session ->
            if (id != null && isRetrievedByQuery(session)) {
                return proxyByQuery(session, id)
            }
            session.proxy(persistentClass, id)
        }))
    }

    @Override
    D proxy(Serializable id) {
        load(id)
    }

    @Override
    List<D> getAll(Serializable... ids) {
        execute(new ClosureSessionCallback<List<D>>({ Session session ->
            if (isRetrievedByQuery(session)) {
                List<Serializable> keys = (List<Serializable>) ids.flatten()
                if (keys) {
                    return retrieveAllByQuery(session, keys, true)
                }
            }
            session.retrieveAll(persistentClass, ids)
        }))
    }

    /**
     * Passes the identifiers on to {@link #getAll(Serializable...)}, so that a subclass that overrides it handles
     * both.
     */
    @Override
    List<D> getAll(Iterable<Serializable> ids) {
        getAll(ids.toList() as Serializable[])
    }

    @Override
    List<D> getAll() {
        list()
    }

    /**
     * Whether instances are retrieved by id through a query. In {@link MultiTenancyMode#DISCRIMINATOR} mode the
     * multi-tenant event listener restricts a query to the current tenant, but a lookup by key bypasses it, so the
     * instances of a multi-tenant entity are retrieved through a query instead. Inside
     * {@link Tenants#withoutId(groovy.lang.Closure)} a lookup by id is not restricted to a tenant and stays a lookup by
     * key. This is decided inside the session callback, as the listener decides it, so that a tenant that a qualifier
     * binds for the callback, as {@code withTenant(tenantId).get(id)} binds it, restricts the lookup inside
     * {@code withoutId} as well. Protected rather than private because the session callbacks of this class call it.
     *
     * @param session The session
     * @return Whether instances are retrieved by id through a query
     */
    protected boolean isRetrievedByQuery(Session session) {
        if (multiTenancyMode != MultiTenancyMode.DISCRIMINATOR) {
            return false
        }
        PersistentEntity entity = getGormPersistentEntity()
        if (entity?.isMultiTenant() != true || entity.identity == null || entity.tenantId == null) {
            return false
        }
        return !Tenants.isWithoutId(session.datastore)
    }

    /**
     * The current tenant id of the datastore this API is bound to. Protected rather than private because the session
     * callbacks of this class call it, and a call from a closure does not reach a private method when the API is a
     * subclass instance.
     *
     * @return The current tenant id
     * @throws org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException if there is no current tenant
     */
    protected Serializable currentTenantId() {
        Datastore ds = getDatastore()
        ds instanceof MultiTenantCapableDatastore
                ? Tenants.currentId((MultiTenantCapableDatastore) ds)
                : Tenants.currentId(ds.getClass())
    }

    /**
     * Retrieves the instances for the given identifiers through a query, which the multi-tenant event listener
     * restricts to the current tenant. Protected rather than private because the session callbacks of this class call
     * it.
     *
     * @param session The session
     * @param ids The identifiers
     * @param strict Whether an identifier that cannot be converted to the type of the identity throws
     * @return The instances in the order of the identifiers, with {@code null} for an identifier no instance was found for
     */
    protected List<D> retrieveAllByQuery(Session session, Collection<Serializable> ids, boolean strict) {
        findAllByKeys(session, ids.collect { Serializable id -> convertIdentifier(session, id, strict) })
    }

    /**
     * Finds the instances of the current tenant for the given keys. An instance the session already holds is returned
     * without a query, as the lookup by key returns it, and the others are queried without flushing the session.
     * Protected rather than private because the session callbacks of this class call it.
     *
     * @param session The session
     * @param keys The keys, already converted to the type of the identity
     * @return The instances in the order of the keys, with {@code null} for a key no instance was found for
     * @throws org.grails.datastore.mapping.multitenancy.exceptions.TenantNotFoundException if there is no current tenant
     */
    protected List<D> findAllByKeys(Session session, List<Serializable> keys) {
        Map<Object, Object> found = [:]
        Set<Serializable> missing = new LinkedHashSet<>()
        if (keys.any { Serializable key -> key != null }) {
            Serializable tenantId = currentTenantId()
            for (Serializable key in keys) {
                if (key == null || found.containsKey(key) || missing.contains(key)) {
                    continue
                }
                Object cached = findCachedInstance(session, key, tenantId)
                if (cached != null) {
                    found.put(key, cached)
                }
                else {
                    missing.add(key)
                }
            }
        }
        if (missing) {
            PersistentEntity entity = getGormPersistentEntity()
            FlushModeType flushMode = session.flushMode
            session.flushMode = FlushModeType.COMMIT
            try {
                Query query = session.createQuery(persistentClass)
                if (missing.size() == 1) {
                    query.idEq(missing.first())
                }
                else {
                    query.in(entity.identity.name, missing.toList())
                }
                for (Object instance in query.list()) {
                    found.put(entity.reflector.getIdentifier(instance), instance)
                }
            }
            finally {
                session.flushMode = flushMode
            }
        }
        (List<D>) keys.collect { Serializable key -> key == null ? null : found.get(key) }
    }

    /**
     * Returns the instance the session holds for the given key if it belongs to the given tenant. An instance that is
     * waiting to be inserted and has no tenant id yet belongs to it as well, because the multi-tenant event listener
     * assigns the current tenant when it inserts the instance. Protected rather than private because the session
     * callbacks of this class call it.
     *
     * @param session The session
     * @param key The key, already converted to the type of the identity
     * @param tenantId The current tenant id
     * @return The instance, or {@code null} if the session holds none for the key or it belongs to another tenant
     */
    protected Object findCachedInstance(Session session, Serializable key, Serializable tenantId) {
        if (!(session instanceof SessionImplementor)) {
            return null
        }
        SessionImplementor implementor = (SessionImplementor) session
        Object instance = implementor.getCachedInstance(persistentClass, key)
        if (instance == null) {
            return null
        }
        PersistentEntity entity = getGormPersistentEntity()
        Object instanceTenantId = entity.reflector.getProperty(instance, entity.tenantId.name)
        if (instanceTenantId == null) {
            return isPendingInsert(implementor, instance) ? instance : null
        }
        return isSameTenant(session, instanceTenantId, tenantId) ? instance : null
    }

    private static boolean isPendingInsert(SessionImplementor session, Object instance) {
        session.pendingInserts.values().any { Collection<PendingInsert> inserts ->
            inserts.any { PendingInsert insert -> insert.object.is(instance) }
        }
    }

    private static boolean isSameTenant(Session session, Object instanceTenantId, Serializable tenantId) {
        if (instanceTenantId == tenantId) {
            return true
        }
        ConversionService conversionService = session.mappingContext.conversionService
        Class tenantIdType = instanceTenantId.getClass()
        if (!conversionService.canConvert(tenantId.getClass(), tenantIdType)) {
            return false
        }
        try {
            return instanceTenantId == conversionService.convert(tenantId, tenantIdType)
        }
        catch (ConversionFailedException ignored) {
            return false
        }
    }

    /**
     * Returns the instance the session holds for the given id if it belongs to the current tenant, and otherwise a
     * proxy that is initialized through a query by id, which the multi-tenant event listener restricts to the tenant
     * that is current when the proxy is initialized. A proxy for an instance of another tenant then fails to
     * initialize, as a proxy for an instance that does not exist does. A proxy initialized inside
     * {@link Tenants#withoutId(groovy.lang.Closure)} looks the instance up by key, so it is not restricted to a tenant.
     * Protected rather than private because the session callbacks of this class call it.
     *
     * @param session The session
     * @param id The identifier
     * @return The instance or the proxy
     */
    protected D proxyByQuery(Session session, Serializable id) {
        Serializable key = convertIdentifier(session, id, true)
        Object cached = findCachedInstance(session, key, currentTenantId())
        if (cached != null) {
            return (D) cached
        }
        try {
            return (D) session.mappingContext.proxyFactory.createProxy(session, new IdQueryExecutor(this, session), key)
        }
        catch (UnsupportedOperationException ignored) {
            // a proxy factory that cannot initialize a proxy through a query gets the instance itself
            return findAllByKeys(session, [key])[0]
        }
    }

    /**
     * Converts an identifier to the type of the identity as the lookup by key converts it: {@code getAll} and
     * {@code load} throw for an identifier that cannot be converted, and {@code get} finds no instance for it.
     * Protected rather than private because the session callbacks of this class call it.
     *
     * @param session The session
     * @param id The identifier
     * @param strict Whether an identifier that cannot be converted throws
     * @return The converted identifier, or {@code null} for an identifier that cannot be converted if not strict
     */
    protected Serializable convertIdentifier(Session session, Serializable id, boolean strict) {
        Class identityType = getGormPersistentEntity().identity.type
        if (id == null || identityType.isInstance(id)) {
            return id
        }
        ConversionService conversionService = session.mappingContext.conversionService
        if (strict) {
            return (Serializable) conversionService.convert(id, identityType)
        }
        if (!conversionService.canConvert(id.getClass(), identityType)) {
            return null
        }
        try {
            return (Serializable) conversionService.convert(id, identityType)
        }
        catch (ConversionFailedException ignored) {
            return null
        }
    }

    @Override
    List<D> list() {
        list(Collections.emptyMap())
    }

    @Override
    List<D> list(Map params) {
        execute(new ClosureSessionCallback<List<D>>({ Session session ->
            org.grails.datastore.mapping.query.Query q = session.createQuery(persistentClass)
            org.grails.datastore.gorm.finders.DynamicFinder.populateArgumentsForCriteria(persistentClass, q, params)
            if (params?.containsKey('max')) {
                return new grails.gorm.PagedResultList(q)
            }
            q.list()
        }))
    }

    @Override
    Long count() {
        // Capture the @Slf4j logger before entering the SessionCallback. With
        // invokedynamic off (Grails 8 default), log.debug(...) inside that
        // closure is dispatched through methodMissing as a dynamic finder on
        // the persistent class (MissingMethodException: debug).
        def logger = log
        logger.debug('GormStaticApi.count() called for {}', persistentClass.name)
        Long result = execute(new ClosureSessionCallback<Long>({ Session session ->
            def query = session.createQuery(persistentClass)
            query.projections().count()
            def res = query.singleResult()
            logger.debug('Query singleResult returned {}', res)
            res instanceof Number ? ((Number)res).longValue() : 0L
        }))
        logger.debug('count() result is {}', result)
        return result
    }

    @Override
    Long getCount() {
        count()
    }

    @Override
    boolean exists(Serializable id) {
        get(id) != null
    }

    @Override
    D first() {
        first([:])
    }

    @Override
    D first(String propertyName) {
        first(sort: propertyName)
    }

    @Override
    D first(Map params) {
        Map queryParams = new LinkedHashMap(params ?: [:])
        if (!queryParams.containsKey('sort')) {
            String idPropertyName = getGormPersistentEntity()?.identity?.name
            if (idPropertyName) {
                queryParams.sort = idPropertyName
            }
        }
        if (queryParams.containsKey('sort')) {
            queryParams.max = 1
            queryParams.order = queryParams.order ?: 'asc'
            List<D> resultList = list(queryParams)
            return resultList ? resultList[0] : null
        }
        // No identifier or explicit sort to order by (e.g. a composite-key entity) — take the
        // first element of the naturally-ordered result instead of forcing a database-level
        // LIMIT with no ORDER BY, which would return an arbitrary row.
        List<D> resultList = list(queryParams)
        resultList ? resultList[0] : null
    }

    @Override
    D last() {
        last([:])
    }

    @Override
    D last(String propertyName) {
        last(sort: propertyName, order: 'desc')
    }

    @Override
    D last(Map params) {
        Map queryParams = new LinkedHashMap(params ?: [:])
        if (!queryParams.containsKey('sort')) {
            String idPropertyName = getGormPersistentEntity()?.identity?.name
            if (idPropertyName) {
                queryParams.sort = idPropertyName
            }
        }
        if (queryParams.containsKey('sort')) {
            queryParams.max = 1
            queryParams.order = queryParams.order ?: 'desc'
            List<D> resultList = list(queryParams)
            return resultList ? resultList[0] : null
        }
        // No identifier or explicit sort to order by (e.g. a composite-key entity) — take the
        // last element of the naturally-ordered result instead of forcing a database-level
        // LIMIT with no ORDER BY, which would return an arbitrary row.
        List<D> resultList = list(queryParams)
        resultList ? resultList[-1] : null
    }

    @Override
    BuildableCriteria createCriteria() {
        execute(new ClosureSessionCallback<BuildableCriteria>({ Session session ->
            new CriteriaBuilder(persistentClass, session)
        }))
    }

    @Override
    def <T1> T1 withCriteria(Closure<T1> callable) {
        createCriteria().list(callable)
    }

    @Override
    def <T1> T1 withCriteria(Map builderArgs, Closure callable) {
        createCriteria().list(builderArgs, callable)
    }

    @Override
    D lock(Serializable id) {
        execute(new ClosureSessionCallback<D>({ Session session ->
            session.lock(persistentClass, id)
        }))
    }

    @Override
    D lock(Map args, Serializable id) {
        if (RefreshLockArguments.lockTypeFrom(args) != LockModeType.PESSIMISTIC_WRITE) {
            throw new UnsupportedOperationException(RefreshLockArguments.UNSUPPORTED_TYPE)
        }
        if (!RefreshLockArguments.refreshRequested(args)) {
            return lock(id)
        }
        GormInstanceApi<D> instanceApi = registry.findInstanceApi(persistentClass, qualifier)
        // Reject an unsupported request before reading anything, as the type check above does. A datastore
        // that cannot reload under a lock cannot do so for any identifier, so the identifier is irrelevant
        // to the outcome.
        if (!instanceApi.supportsLockedRefresh()) {
            throw new UnsupportedOperationException(RefreshLockArguments.UNSUPPORTED)
        }
        // Resolve the managed instance first (no query when it is already in the session), then let the
        // instance api reload state and version under the lock instead of checking the loaded version.
        D instance = get(id)
        if (instance == null) {
            return null
        }
        instanceApi.refresh(instance, [(RefreshLockArguments.LOCK): true])
    }

    @Override
    boolean supportsLockedRefresh() {
        registry.findInstanceApi(persistentClass, qualifier).supportsLockedRefresh()
    }

    @Override
    grails.gorm.DetachedCriteria<D> where(Closure callable) {
        new grails.gorm.DetachedCriteria<D>(persistentClass).withConnection(qualifier).where(callable)
    }

    @Override
    grails.gorm.DetachedCriteria<D> whereLazy(Closure callable) {
        where(callable)
    }

    @Override
    grails.gorm.DetachedCriteria<D> whereAny(Closure callable) {
        new grails.gorm.DetachedCriteria<D>(persistentClass).or(callable)
    }

    @Override
    List<Serializable> saveAll(Iterable<?> objectsToSave) {
        requireTransactionForWrite(false)
        execute(new ClosureSessionCallback<List<Serializable>>({ Session session ->
            session.persist(objectsToSave)
        }))
    }

    @Override
    List<Serializable> saveAll(Object... objectsToSave) {
        saveAll(Arrays.asList(objectsToSave))
    }

    @Override
    Number deleteAll() {
        deleteAll(Collections.emptyMap())
    }

    @Override
    Number deleteAll(Map params) {
        execute(new ClosureSessionCallback<Number>({ Session session ->
            Number deleted = session.deleteAll(new DetachedCriteria(persistentClass))
            if (params?.flush) {
                session.flush()
            }
            return deleted
        }))
    }

    @Override
    void deleteAll(Iterable objectsToDelete) {
        requireTransactionForWrite(false)
        execute(new ClosureSessionCallback<Void>({ Session session ->
            for (obj in objectsToDelete) {
                session.delete(obj)
            }
        }))
    }

    @Override
    void deleteAll(Object... objectsToDelete) {
        deleteAll(Arrays.asList(objectsToDelete))
    }

    @Override
    void deleteAll(Map params, Iterable objectsToDelete) {
        requireTransactionForWrite(params?.flush as boolean)
        execute(new ClosureSessionCallback<Void>({ Session session ->
            for (obj in objectsToDelete) {
                session.delete(obj)
            }
            if (params?.flush) {
                session.flush()
            }
        }))
    }

    @Override
    void deleteAll(Map params, Object... objectsToDelete) {
        deleteAll(params, Arrays.asList(objectsToDelete))
    }

    @Override
    D create() {
        persistentClass.newInstance()
    }

    @Override
    List<D> findAll() {
        list()
    }

    @Override
    List<D> findAll(Map params) {
        list(params)
    }

    @Override
    List<D> findAll(D example) {
        findAll(example, Collections.emptyMap())
    }

    @Override
    List<D> findAll(D example, Map args) {
        findAllWhere(createQueryMapForExample(example), args)
    }

    @Override
    List<D> findAll(Closure callable) {
        where(callable).list()
    }

    @Override
    List<D> findAll(Map args, Closure callable) {
        where(callable).list(args)
    }

    @Override
    D find(D example) {
        find(example, Collections.emptyMap())
    }

    @Override
    D find(D example, Map args) {
        findWhere(createQueryMapForExample(example), args)
    }

    protected Map createQueryMapForExample(D example) {
        def pe = getGormPersistentEntity()
        Map queryMap = [:]
        def identity = pe.identity
        if (identity != null) {
            def id = org.codehaus.groovy.runtime.InvokerHelper.getProperty(example, identity.name)
            if (id != null) {
                queryMap.put(identity.name, id)
                return queryMap
            }
        }
        for (prop in pe.persistentProperties) {
            if (prop instanceof org.grails.datastore.mapping.model.types.Simple || prop instanceof org.grails.datastore.mapping.model.types.Basic) {
                def val = org.codehaus.groovy.runtime.InvokerHelper.getProperty(example, prop.name)
                if (val != null) {
                    queryMap.put(prop.name, val)
                }
            }
        }
        return queryMap
    }

    @Override
    D find(Closure callable) {
        where(callable).find()
    }

    @Override
    D findWhere(Map queryMap) {
        findWhere(queryMap, [:])
    }

    @Override
    D findWhere(Map queryMap, Map args) {
        where {
            for (entry in queryMap) {
                eq(entry.key.toString(), entry.value)
            }
        }.find(args)
    }

    @Override
    List<D> findAllWhere(Map queryMap) {
        findAllWhere(queryMap, [:])
    }

    @Override
    List<D> findAllWhere(Map queryMap, Map args) {
        where {
            for (entry in queryMap) {
                eq(entry.key.toString(), entry.value)
            }
        }.list(args)
    }

    @Override
    D findOrCreateWhere(Map queryMap) {
        D instance = findWhere(queryMap)
        if (instance == null) {
            instance = persistentClass.newInstance(queryMap)
        }
        return instance
    }

    @Override
    D findOrSaveWhere(Map queryMap) {
        D instance = findWhere(queryMap)
        if (instance == null) {
            instance = persistentClass.newInstance(queryMap)
            ((GormEntity<D>)instance).save(flush: true)
        }
        return instance
    }

    /**
     * Runs the callable with the entity's unqualified operations routed to this API's connection, when this API
     * belongs to a named connection, as {@code Book.moreBooks} does. Inside
     * {@code Book.moreBooks.withTransaction { }} a {@code book.save()} or a {@code Book.list()} then reaches
     * {@code moreBooks}, whose session and transaction are the ones open, rather than the default connection.
     * The default connection's API undoes an enclosing block for another connection in the same way. A qualifier
     * that names no connection, such as a DISCRIMINATOR tenant id, is left alone.
     *
     * @param callable What to run
     * @return What the callable returns
     */
    protected <T1> T1 inConnectionScope(Closure<T1> callable) {
        String currentQualifier = getQualifier()
        if (currentQualifier == null || ConnectionSource.DEFAULT == currentQualifier) {
            return GormRegistry.withConnectionScope(persistentClass, ConnectionSource.DEFAULT, callable)
        }
        if (!ConnectionSourceNameResolver.isConnectionSourceName(getDatastore(), currentQualifier)) {
            return callable.call()
        }
        return GormRegistry.withConnectionScope(persistentClass, currentQualifier, callable)
    }

    @Override
    @CompileStatic
    def <T1> T1 withSession(Closure<T1> callable) {
        String currentQualifier = getQualifier()
        if ((currentQualifier == null || ConnectionSource.DEFAULT == currentQualifier) &&
                !GormRegistry.insideConnectionScope() && usesDefaultConnectionScope()) {
            return execute(new ClosureSessionCallback<T1>(callable))
        }
        return withScopedSession(createExecuteClosure(callable))
    }

    // Dynamically dispatched, as in the other scoped methods, so that inConnectionScope can also be
    // replaced through the metaclass, a GroovyInterceptable implementation, or a category.
    private <T1> T1 withScopedSession(Closure<T1> scopedCallable) {
        inConnectionScope(scopedCallable)
    }

    @CompileStatic
    private <T1> Closure<T1> createExecuteClosure(Closure<T1> callable) {
        return {
            SessionCallback<T1> callback = new ClosureSessionCallback<T1>(callable)
            return usesStockDispatch() ? execute(callback) : dispatchExecute(callback)
        }
    }

    /**
     * @return whether a call to {@link #inConnectionScope} is known to reach the implementation of this class, which
     * has nothing to do for the default connection outside every scope, so that the call can be left out
     */
    @CompileStatic
    private boolean usesDefaultConnectionScope() {
        !ConnectionScopeOverride.INSTANCE.get(getClass()) && usesStockDispatch()
    }

    /**
     * @return whether dynamic Groovy dispatch on {@code this} cannot redirect method calls through a custom
     * metaclass, {@link GroovyInterceptable}, or an active category
     */
    @CompileStatic
    private boolean usesStockDispatch() {
        // InvokerHelper, as a statically compiled getMetaClass() call always answers a HandleMetaClass wrapper
        InvokerHelper.getMetaClass(this).getClass() == MetaClassImpl &&
                !(this instanceof GroovyInterceptable) &&
                !GroovyCategorySupport.hasCategoryInCurrentThread()
    }

    @Override
    @CompileStatic
    def <T1> T1 withDatastoreSession(Closure<T1> callable) {
        // Always execute the callback with the GORM datastore Session. This must NOT delegate to
        // withSession(): persistence adapters (e.g. Hibernate) override withSession() to expose the
        // native session (a raw org.hibernate.Session), whereas withDatastoreSession() must hand
        // back the GORM Session that callers such as DetachedCriteria rely on.
        SessionCallback<T1> callback = new ClosureSessionCallback<T1>(callable)
        if (usesStockDispatch()) {
            return execute(callback)
        }
        return dispatchExecute(callback)
    }

    // Dispatched dynamically so that an execute(SessionCallback) replaced on the metaclass
    // (including on a GormStaticApi subclass), intercepted by a custom MetaClass (3-arg or 6-arg
    // invokeMethod) or GroovyInterceptable, or supplied by a category is honored.
    @CompileStatic
    private <T1> T1 dispatchExecute(SessionCallback<T1> callback) {
        Object[] args = [callback] as Object[]
        if (this instanceof GroovyInterceptable) {
            return (T1) ((GroovyInterceptable) this).invokeMethod('execute', args)
        }
        MetaClass mc = InvokerHelper.getMetaClass(this)
        if (SenderAwareMetaClassDispatch.INSTANCE.get(mc.getClass())) {
            return (T1) mc.invokeMethod(getClass(), this, 'execute', args, false, false)
        }
        return (T1) mc.invokeMethod(this, 'execute', args)
    }

    @Override
    def <T1> T1 withTransaction(Closure<T1> callable) {
        inConnectionScope {
            createTransactionTemplate().execute(callable)
        }
    }

    @Override
    def <T1> T1 withNewTransaction(Closure<T1> callable) {
        DefaultTransactionDefinition definition = new DefaultTransactionDefinition()
        definition.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW)
        withTransaction(definition, callable)
    }

    @Override
    def <T1> T1 withTransaction(Map transactionProperties, Closure<T1> callable) {
        DefaultTransactionDefinition definition = new DefaultTransactionDefinition()
        transactionProperties.each { k, v ->
            if (v instanceof CharSequence && !(v instanceof String)) {
                v = v.toString()
            }
            try {
                definition[k as String] = v
            } catch (MissingPropertyException mpe) {
                throw new IllegalArgumentException("[${k}] is not a valid transaction property.")
            }
        }
        withTransaction(definition, callable)
    }

    @Override
    def <T1> T1 withNewTransaction(Map transactionProperties, Closure<T1> callable) {
        DefaultTransactionDefinition definition = new DefaultTransactionDefinition()
        transactionProperties.each { k, v ->
            if (v instanceof CharSequence && !(v instanceof String)) {
                v = v.toString()
            }
            try {
                definition[k as String] = v
            } catch (MissingPropertyException mpe) {
                throw new IllegalArgumentException("[${k}] is not a valid transaction property.")
            }
        }
        definition.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW)
        withTransaction(definition, callable)
    }

    @Override
    def <T1> T1 withTransaction(org.springframework.transaction.TransactionDefinition definition, Closure<T1> callable) {
        inConnectionScope {
            createTransactionTemplate(definition).execute(callable)
        }
    }

    protected GrailsTransactionTemplate createTransactionTemplate() {
        getTransactionTemplateFactory().createTransactionTemplate(getTransactionManager())
    }

    protected GrailsTransactionTemplate createTransactionTemplate(org.springframework.transaction.TransactionDefinition definition) {
        getTransactionTemplateFactory().createTransactionTemplate(getTransactionManager(), definition)
    }

    protected TransactionTemplateFactory getTransactionTemplateFactory() {
        DEFAULT_TRANSACTION_TEMPLATE_FACTORY
    }

    @Override
    def <T1> T1 withNewSession(Closure<T1> callable) {
        Datastore ds = getDatastore()
        inConnectionScope {
            DatastoreUtils.executeWithNewSession(ds, new ClosureSessionCallback<T1>(callable))
        }
    }

    @Override
    def <T1> T1 withStatelessSession(Closure<T1> callable) {
        Datastore ds = getDatastore()
        if (ds instanceof StatelessDatastore) {
            Session session = DatastoreUtils.bindNewSession(ds.connectStateless())
            try {
                return inConnectionScope { callable.call(session) }
            }
            finally {
                DatastoreUtils.unbindSession(session)
            }
        }
        else {
            throw new UnsupportedOperationException('Stateless sessions not supported by implementation')
        }
    }

    @Override
    List executeQuery(CharSequence query) {
        executeQuery(query, Collections.emptyMap(), Collections.emptyMap())
    }

    @Override
    List executeQuery(CharSequence query, Map args) {
        executeQuery(query, args, args)
    }

    @Override
    List executeQuery(CharSequence query, Map params, Map args) {
        unsupported('executeQuery')
        return null
    }

    @Override
    List executeQuery(CharSequence query, Collection params) {
        executeQuery(query, params, Collections.emptyMap())
    }

    @Override
    List executeQuery(CharSequence query, Object... params) {
        executeQuery(query, params.toList(), Collections.emptyMap())
    }

    @Override
    List executeQuery(CharSequence query, Collection params, Map args) {
        unsupported('executeQuery')
        return null
    }

    @Override
    Integer executeUpdate(CharSequence query) {
        executeUpdate(query, Collections.emptyMap(), Collections.emptyMap())
    }

    @Override
    Integer executeUpdate(CharSequence query, Map args) {
        executeUpdate(query, args, args)
    }

    @Override
    Integer executeUpdate(CharSequence query, Map params, Map args) {
        unsupported('executeUpdate')
        return null
    }

    @Override
    Integer executeUpdate(CharSequence query, Collection params) {
        executeUpdate(query, params, Collections.emptyMap())
    }

    @Override
    Integer executeUpdate(CharSequence query, Object... params) {
        executeUpdate(query, params.toList(), Collections.emptyMap())
    }

    @Override
    Integer executeUpdate(CharSequence query, Collection params, Map args) {
        unsupported('executeUpdate')
        return null
    }

    @Override
    D find(CharSequence query) {
        find(query, Collections.emptyMap())
    }

    @Override
    D find(CharSequence query, Map params) {
        find(query, params, params)
    }

    @Override
    D find(CharSequence query, Map params, Map args) {
        unsupported('find')
        return null
    }

    @Override
    D find(CharSequence query, Collection params) {
        find(query, params, Collections.emptyMap())
    }

    @Override
    D find(CharSequence query, Object[] params) {
        find(query, params.toList(), Collections.emptyMap())
    }

    @Override
    D find(CharSequence query, Collection params, Map args) {
        unsupported('find')
        return null
    }

    @Override
    List<D> findAll(CharSequence query) {
        findAll(query, Collections.emptyMap(), Collections.emptyMap())
    }

    @Override
    List<D> findAll(CharSequence query, Map params) {
        findAll(query, params, params)
    }

    @Override
    List<D> findAll(CharSequence query, Map params, Map args) {
        unsupported('findAll')
        return null
    }

    @Override
    List<D> findAll(CharSequence query, Collection params) {
        findAll(query, params, Collections.emptyMap())
    }

    @Override
    List<D> findAll(CharSequence query, Object[] params) {
        findAll(query, params.toList(), Collections.emptyMap())
    }

    @Override
    List<D> findAll(CharSequence query, Collection params, Map args) {
        unsupported('findAll')
        return null
    }

    protected void unsupported(method) {
        throw new UnsupportedOperationException("String-based queries like [$method] are currently not supported in this implementation of GORM. Use criteria instead.")
    }

    @Override
    grails.gorm.api.GormAllOperations<D> withTenant(Serializable tenantId) {
        return (grails.gorm.api.GormAllOperations<D>) forQualifier(tenantId.toString())
    }

    @Override
    def <T1> T1 withTenant(Serializable tenantId, Closure<T1> callable) {
        withId(tenantId, callable)
    }

    @Override
    grails.gorm.api.GormAllOperations<D> eachTenant(Closure callable) {
        Datastore ds = registry.getDatastore(persistentClass.name, ConnectionSource.DEFAULT)
        if (ds instanceof MultiTenantCapableDatastore) {
            Tenants.eachTenant((MultiTenantCapableDatastore) ds, callable)
            return this
        }
        throw new UnsupportedOperationException("eachTenant not supported for datastore: ${ds?.class?.simpleName}")
    }

    def <T1> T1 withTenantTransaction(Serializable tenantId, Closure<T1> callable) {
        withId(tenantId, callable)
    }

    def <T1> T1 withTenantTransaction(Serializable tenantId, org.springframework.transaction.TransactionDefinition definition, Closure<T1> callable) {
        withId(tenantId, callable)
    }

    def <T1> T1 withId(Serializable tenantId, Closure<T1> callable) {
        // For multi-tenancy, always resolve via the DEFAULT (root/parent) datastore.
        // Resolving the tenant-specific datastore and then calling withNewSession() on it
        // would fail because child datastores have empty datastoresByConnectionSource maps.
        Datastore defaultDs = registry.getDatastore(persistentClass.name, ConnectionSource.DEFAULT)
        if (defaultDs instanceof MultiTenantCapableDatastore) {
            return (T1) Tenants.withId((MultiTenantCapableDatastore) defaultDs, tenantId, callable)
        }
        // Non-multi-tenant path: resolve the specific datastore for this connection/tenant key
        Datastore tenantDatastore = registry.apiResolver.findDatastore(persistentClass, tenantId.toString())
        return DatastoreUtils.execute(tenantDatastore, new ClosureSessionCallback<T1>(callable))
    }

    def <T1> T1 withoutId(Closure<T1> callable) {
        Datastore defaultDs = registry.getDatastore(persistentClass.name, ConnectionSource.DEFAULT)
        if (defaultDs instanceof MultiTenantCapableDatastore) {
            MultiTenantCapableDatastore multiTenantDs = (MultiTenantCapableDatastore) defaultDs
            // Bound rather than entered through Tenants.withoutId, which passes a closure with parameters the session
            // only, so that the closure gets the tenant id and the session, as it does with withId.
            return (T1) CurrentTenantHolder.withoutTenant(multiTenantDs) {
                Tenants.withCurrent(multiTenantDs, callable)
            }
        }
        withId(ConnectionSource.DEFAULT, callable)
    }

    /**
     * Runs the callable in a new session for the tenant, with the tenant bound, so that the calls it makes on the
     * class reach the tenant named here rather than the one that resolving would find.
     *
     * @param tenantId The tenant
     * @param callable What to run
     * @return What the callable returns
     */
    def <T1> T1 withNewSession(Serializable tenantId, Closure<T1> callable) {
        DatastoreResolver resolver = new DatastoreResolver() {
            @Override Datastore resolve() { registry.apiResolver.findDatastore(persistentClass, tenantId.toString()) }
        }
        Datastore tenantDatastore = resolver.resolve()
        Closure<T1> inNewSession = { Serializable boundTenantId ->
            DatastoreUtils.executeWithNewSession(tenantDatastore, new ClosureSessionCallback<T1>(callable))
        }
        Datastore defaultDatastore = registry.getDatastore(persistentClass.name, ConnectionSource.DEFAULT)
        if (defaultDatastore instanceof MultiTenantCapableDatastore) {
            // Bound rather than entered through Tenants.withId, which would open a session of its own for the
            // tenant in the modes that give it a connection, leaving the one opened here unused.
            return (T1) CurrentTenantHolder.withTenant(defaultDatastore, tenantId, inNewSession)
        }
        return inNewSession.call(tenantId)
    }

    /**
     * Finds an instance by id for a proxy created by {@link GormStaticApi#load(Serializable)}, as
     * {@link GormStaticApi#get(Serializable)} finds it. Inside {@link Tenants#withoutId(groovy.lang.Closure)} the
     * instance is looked up by key instead, as {@code load} looks it up there.
     */
    private static class IdQueryExecutor implements AssociationQueryExecutor<Serializable, Object> {

        private final GormStaticApi<?> api
        private final Session session

        IdQueryExecutor(GormStaticApi<?> api, Session session) {
            this.api = api
            this.session = session
        }

        @Override
        List<Object> query(Serializable id) {
            Object instance = Tenants.isWithoutId(session.datastore)
                    ? session.retrieve(api.gormPersistentEntity.javaClass, id)
                    : api.findAllByKeys(session, [id])[0]
            instance == null ? [] : [instance]
        }

        @Override
        PersistentEntity getIndexedEntity() {
            api.gormPersistentEntity
        }

        @Override
        boolean doesReturnKeys() {
            false
        }
    }
}
