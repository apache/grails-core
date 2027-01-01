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
/*
 * Copyright 2013 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.grails.orm.hibernate

import java.lang.reflect.Method
import java.lang.reflect.Modifier

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.grails.datastore.mapping.query.Query as GormQuery

import jakarta.persistence.FetchType
import jakarta.persistence.FlushModeType
import jakarta.persistence.LockModeType
import jakarta.persistence.TransactionRequiredException
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Expression
import jakarta.persistence.criteria.JoinType
import jakarta.persistence.criteria.Root

import org.hibernate.FlushMode
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.engine.spi.EntityKey
import org.hibernate.engine.spi.PersistenceContext
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.jpa.AvailableHints
import org.hibernate.jpa.LegacySpecHints
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.query.QueryFlushMode

import org.springframework.context.ApplicationEventPublisher
import org.springframework.core.convert.ConversionService
import org.springframework.transaction.PlatformTransactionManager

import grails.orm.HibernateCriteriaBuilder
import grails.gorm.DetachedCriteria
import org.grails.datastore.gorm.GormStaticApi
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.finders.DynamicFinder
import org.grails.datastore.gorm.finders.FinderMethod
import org.grails.datastore.gorm.internal.RefreshLockArguments
import org.grails.datastore.mapping.core.Session as DatastoreSession
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.proxy.ProxyHandler
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.model.types.ToMany
import org.grails.datastore.mapping.query.api.BuildableCriteria as GrailsCriteria
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.orm.hibernate.cfg.HibernateMappingContext
import org.grails.orm.hibernate.cfg.Mapping
import org.grails.orm.hibernate.cfg.SortConfig
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty
import org.grails.orm.hibernate.query.GrailsQueryFlushMode
import org.grails.orm.hibernate.query.HibernateHqlQueryCreator
import org.grails.orm.hibernate.query.HibernatePagedResultList
import org.grails.orm.hibernate.query.MutationHqlQuery
import org.grails.orm.hibernate.query.HibernateQuery
import org.grails.orm.hibernate.query.HibernateQueryArgument
import org.grails.orm.hibernate.query.HqlListQueryBuilder
import org.grails.orm.hibernate.query.HqlQueryContext
import org.grails.orm.hibernate.query.HqlQueryMethods
import org.grails.orm.hibernate.support.HibernateRuntimeUtils

/**
 * The implementation of the GORM static method contract for Hibernate
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@Slf4j
@CompileStatic
class HibernateGormStaticApi<D> extends GormStaticApi<D> {

    private static final int OVERRIDE_LEGACY_PRE = 1 << 0
    private static final int OVERRIDE_LEGACY_POST = 1 << 1
    private static final int OVERRIDE_QUERY_PRE = 1 << 2
    private static final int OVERRIDE_QUERY_POST = 1 << 3

    private static final ClassValue<Integer> QUERY_EVENT_OVERRIDES = new ClassValue<Integer>() {
        @Override
        protected Integer computeValue(Class<?> type) {
            int flags = 0
            for (Class<?> current = type; current != null && current != HibernateGormStaticApi; current = current.superclass) {
                for (Method method : current.declaredMethods) {
                    int modifiers = method.modifiers
                    if (Modifier.isStatic(modifiers) || Modifier.isPrivate(modifiers) ||
                            method.returnType != Void.TYPE || method.isBridge() || method.isSynthetic()) {
                        continue
                    }
                    String name = method.name
                    if ('firePreQueryEvent' == name) {
                        Class<?>[] parameterTypes = method.parameterTypes
                        if (parameterTypes.length == 0) {
                            flags |= OVERRIDE_LEGACY_PRE
                        }
                        else if (parameterTypes.length == 1 && parameterTypes[0] == GormQuery) {
                            flags |= OVERRIDE_QUERY_PRE
                        }
                    }
                    else if ('firePostQueryEvent' == name) {
                        Class<?>[] parameterTypes = method.parameterTypes
                        if (parameterTypes.length == 1 && parameterTypes[0] == Object) {
                            flags |= OVERRIDE_LEGACY_POST
                        }
                        else if (parameterTypes.length == 2 && parameterTypes[0] == GormQuery && parameterTypes[1] == Object) {
                            flags |= OVERRIDE_QUERY_POST
                        }
                    }
                }
            }
            return Integer.valueOf(flags)
        }
    }

    private static final ThreadLocal<ActiveEventQuery> ACTIVE_EVENT_QUERY = new ThreadLocal<>()

    private static final class ActiveEventQuery {
        final HibernateGormStaticApi<?> api
        final GormQuery query

        ActiveEventQuery(HibernateGormStaticApi<?> api, GormQuery query) {
            this.api = api
            this.query = query
        }
    }

    protected GrailsHibernateTemplate hibernateTemplate
    protected ConversionService conversionService
    protected final HibernateSession hibernateSession
    protected ProxyHandler proxyHandler
    protected SessionFactory sessionFactory
    protected Class identityType
    protected ClassLoader classLoader
    protected String qualifier
    private HibernateGormInstanceApi<D> instanceApi
    private final String readByIdHql
    private final int queryEventOverrides

    HibernateGormStaticApi(Class<D> persistentClass, HibernateDatastore datastore, List<FinderMethod> finders,
                           ClassLoader classLoader, PlatformTransactionManager transactionManager, String qualifier = null) {
        super(persistentClass, datastore, finders, transactionManager)
        this.hibernateTemplate = (GrailsHibernateTemplate) datastore.getHibernateTemplate()
        this.conversionService = datastore.mappingContext.conversionService
        this.proxyHandler = datastore.mappingContext.proxyHandler
        this.hibernateSession = new HibernateSession(
                (HibernateDatastore) datastore,
                hibernateTemplate.getSessionFactory()
        )
        this.classLoader = classLoader
        this.sessionFactory = datastore.getSessionFactory()
        this.identityType = persistentEntity.identity?.type
        this.readByIdHql = "from ${persistentEntity.name} where ${persistentEntity.identity?.name} = :id"
        this.instanceApi = new HibernateGormInstanceApi<>(persistentClass, datastore, classLoader)
        this.qualifier = qualifier
        this.queryEventOverrides = getClass() == HibernateGormStaticApi ? 0 : QUERY_EVENT_OVERRIDES.get(getClass()).intValue()
    }

    GrailsHibernateTemplate getHibernateTemplate() {
        return hibernateTemplate as GrailsHibernateTemplate
    }

    String getQualifier() {
        if (qualifier != null) return qualifier
        def dsNames = persistentEntity.mapping.mappedForm.datasources
        if (dsNames) {
            String first = dsNames[0]
            if (first != ConnectionSource.DEFAULT && first != 'ALL') {
                return first
            }
        }
        null
    }

    GormStaticApi<D> getApi(String qualifier) {
        (GormStaticApi<D>) HibernateGormEnhancer.findStaticApi(persistentClass, qualifier)
    }

    /**
     * Hibernate saves an instance through the datastore this API is bound to, inside a tenant block as well, so this
     * is that datastore's listener.
     */
    @Override
    AutoTimestampEventListener getAutoTimestampEventListener() {
        autoTimestampEventListenerOf(getDatastore())
    }

    @Override
    DetachedCriteria<D> where(Closure callable) {
        new HibernateDetachedCriteria<D>(persistentClass).build((Closure) callable)
    }

    @Override
    DetachedCriteria<D> whereLazy(Closure callable) {
        new HibernateDetachedCriteria<D>(persistentClass).buildLazy((Closure) callable)
    }

    @Override
    DetachedCriteria<D> whereAny(Closure callable) {
        (DetachedCriteria<D>) new HibernateDetachedCriteria<D>(persistentClass).or((Closure) callable)
    }

    @Override
    D merge(D d) {
        instanceApi.merge(d)
    }

    @Override
    <T> T withNewSession(Closure<T> callable) {
        inConnectionScope {
            if (persistentEntity.isMultiTenant()) {
                return ((HibernateDatastore) datastore).withNewSession(callable)
            }
            String q = getQualifier()
            if (q != null && q != ConnectionSource.DEFAULT) {
                return ((HibernateDatastore) datastore).withNewSession(q, callable)
            }
            ((HibernateDatastore) datastore).withNewSession(callable)
        }
    }

    @Override
    <T> T withSession(Closure<T> callable) {
        inConnectionScope {
            if (persistentEntity.isMultiTenant()) {
                return ((HibernateDatastore) datastore).withSession(callable)
            }
            String q = getQualifier()
            if (q != null && q != ConnectionSource.DEFAULT) {
                return ((HibernateDatastore) datastore).withSession(q, callable)
            }
            ((HibernateDatastore) datastore).withSession(callable)
        }
    }

    @Override
    D lock(Serializable id) {
        if (!persistentEntity.isMultiTenant()) {
            return super.lock(id)
        }
        // Hibernate's tenant filter does not apply to a load by identifier, so a multi-tenant row is loaded
        // through a query the way get(id) does, rather than handed to whichever tenant asks for the id.
        Serializable identifier = convertIdentifier(id)
        if (identifier == null) {
            return null
        }
        (D) hibernateTemplate.execute { Session session ->
            lockedLoad(session, identifier, LockModeType.PESSIMISTIC_WRITE)
        }
    }

    @Override
    D lock(Map args, Serializable id) {
        LockModeType lockMode = RefreshLockArguments.lockTypeFrom(args)
        boolean refresh = RefreshLockArguments.refreshRequested(args)
        if (!refresh && !RefreshLockArguments.typeRequested(args)) {
            // Nothing was asked for that lock(id) does not already do, so keep its behaviour exactly,
            // including what it does without a transaction. A call that names a type does not take this
            // route even when it names the default one, because it is one of the forms documented to
            // require a transaction.
            return lock(id)
        }
        (D) hibernateTemplate.execute { Session session ->
            if (!session.getTransaction().isActive()) {
                throw new TransactionRequiredException(RefreshLockArguments.TRANSACTION_REQUIRED)
            }
            Serializable identifier = convertIdentifier(id)
            if (identifier == null) {
                return null
            }
            if (!refresh) {
                return lockedLoad(session, identifier, lockMode)
            }
            // Stay on this connection's session: the generic implementation resolves the instance api
            // through the registry, which yields the default connection for a named-connection static api.
            Object managed = findManagedInstance(session, identifier)
            if (managed == null) {
                // Not loaded yet, so a single locked load is enough.
                return lockedLoad(session, identifier, lockMode)
            }
            instanceApi.refresh((D) managed, [(RefreshLockArguments.LOCK): lockMode])
        }
    }

    /**
     * Loads and locks the row for the given identifier.
     * <p>
     * A multi-tenant entity is loaded through a query, as {@code get} does, because Hibernate's tenant filter
     * does not apply to a load by identifier and would otherwise hand out another tenant's row.
     */
    private D lockedLoad(Session session, Serializable identifier, LockModeType lockMode) {
        if (!persistentEntity.isMultiTenant()) {
            return session.find(persistentClass, identifier, lockMode)
        }
        // One statement fetches and locks the row. Locking it after a separate query would version-check a row
        // this transaction does not hold yet, so a writer that committed in between would fail the call - the
        // outcome a locked reload exists to avoid.
        CriteriaBuilder criteriaBuilder = session.criteriaBuilder
        CriteriaQuery criteriaQuery = criteriaBuilder.createQuery(persistentEntity.javaClass)
        Root queryRoot = criteriaQuery.from(persistentEntity.javaClass)
        criteriaQuery = criteriaQuery.where(
                criteriaBuilder.equal((Expression<?>) queryRoot.get(persistentEntity.identity.name), identifier)
        )
        (D) session.createQuery(criteriaQuery).setLockMode(lockMode).uniqueResult()
    }

    private Object findManagedInstance(Session session, Serializable id) {
        SessionImplementor sessionImplementor = session.unwrap(SessionImplementor)
        EntityPersister persister = sessionImplementor.factory.mappingMetamodel.getEntityDescriptor(persistentClass)
        EntityKey key = sessionImplementor.generateEntityKey(id, persister)
        PersistenceContext persistenceContext = sessionImplementor.persistenceContextInternal
        Object entity = persistenceContext.getEntity(key)
        if (entity == null) {
            return null
        }
        if (persistenceContext.getEntry(entity)?.status?.isDeletedOrGone()) {
            // A deleted entity is no longer attached for refresh purposes; fall back to the locked load,
            // which reports the row as gone the same way lock(id) does.
            return null
        }
        // Return the proxy when the caller holds one, so the result is the instance already in use.
        persistenceContext.getProxy(key) ?: entity
    }

    D get(Serializable id) {
        if (id == null) {
            return null
        }

        id = convertIdentifier(id)

        if (id == null) {
            return null
        }

        if (persistentEntity.isMultiTenant()) {
            // for multi-tenant entities we process get(..) via a query
            (D) hibernateTemplate.execute { Session session ->
                new HibernateQuery(hibernateSession, (GrailsHibernatePersistentEntity) persistentEntity).idEq(id).singleResult()
            }
        } else {
            // for non multi-tenant entities we process get(..) via the second level cache
            (D) proxyHandler.unwrap(
                    hibernateTemplate.execute { Session session -> session.find(persistentEntity.javaClass, id) })
        }
    }

    D read(Serializable id) {
        if (id == null) {
            return null
        }
        id = convertIdentifier(id)

        if (id == null) {
            return null
        }

        // Keep a query so tenant and application filters apply, even for an id already in the session.
        // Only the id varies. Bind it directly and let Hibernate inherit the transaction's flush mode.
        HibernateQuery eventQuery = null
        if (datastore.applicationEventPublisher != null || queryEventOverrides != 0) {
            // Both events carry one query, on a GORM session of its own: this API outlives a Hibernate session, so
            // what a listener stores in the GORM session of the API would be visible to every later read.
            HibernateSession eventSession = new HibernateSession((HibernateDatastore) datastore, sessionFactory)
            eventQuery = new HibernateQuery(eventSession, (GrailsHibernatePersistentEntity) persistentEntity)
            firePreQueryEvent(eventQuery)
        }
        GrailsHibernateTemplate.HibernateCallback<D> readById = (Session session) ->
                session.createQuery(readByIdHql, persistentClass)
                        .setParameter('id', id)
                        .setReadOnly(true)
                        .uniqueResult()
        D result = hibernateTemplate.execute(readById)
        if (eventQuery != null) {
            firePostQueryEvent(eventQuery, result)
        }
        return (D) proxyHandler.unwrap(result)
    }

    @Override
    D load(Serializable id) {
        if (persistentEntity.isMultiTenant()) {
            // Hibernate's tenant filter does not apply to a load by identifier, so a multi-tenant entity is loaded
            // through a query, as get(id) does, rather than handed to whichever tenant asks for the id
            return get(id)
        }
        id = convertIdentifier(id)
        if (id != null) {
            return (D) hibernateTemplate.load((Class) persistentClass, id)
        } else {
            return null
        }
    }

    @Override
    D proxy(Serializable id) {
        if (persistentEntity.isMultiTenant()) {
            return get(id)
        }
        id = convertIdentifier(id)
        if (id != null) {
            // Use the configured MappingContext proxyFactory (e.g. GroovyProxyFactory) so proxies are created correctly
            def proxyFactory = datastore.getMappingContext().getProxyFactory()
            return (D) proxyFactory.createProxy(datastore.currentSession, (Class) persistentClass, id)
        } else {
            return null
        }
    }

    @Override
    List<D> getAll() {
        doListInternal("from ${persistentEntity.name}".toString(), [:], [], [:], false)
    }

    @Override
    Long count() {
        String entity = persistentEntity.name
        executeCountHqlQuery("select count(*) from $entity" as String, [:])
    }

    @Override
    boolean exists(Serializable id) {
        def converted = convertIdentifier(id)
        if (converted == null) return false
        String entity = persistentEntity.name
        String idName = persistentEntity.identity.name
        executeCountHqlQuery("select count(*) from $entity where $idName = :id" as String, [id: converted]) > 0
    }

    @Override
    D find(CharSequence query, Map namedParams, Map args) {
        doSingleInternal(query, namedParams, [], args, false)
    }

    @Override
    D find(CharSequence query, Collection positionalParams, Map args) {
        doSingleInternal(query, [:], positionalParams, args, false)
    }

    @Override
    List<D> findAll(CharSequence query, Map namedParams, Map args) {
        doListInternal(query, namedParams, [], args, false)
    }

    D findWithSql(CharSequence sql, Map args = Collections.emptyMap()) {
        doSingleInternal(sql, [:], [], args, true) as D
    }

    List<D> findAllWithSql(CharSequence sql, Map args = Collections.emptyMap()) {
        doListInternal(sql, [:], [], args, true)
    }

    // The single-argument CharSequence overloads accept a plain String (executed as written, as
    // on Hibernate 5) or a Groovy GString. A GString is never interpolated into the query text:
    // HqlQueryContext expands every ${value} into a bound named parameter (see
    // buildNamedParameterQueryFromGString), so the idiomatic Groovy form
    // executeQuery("from Foo where bar = ${userInput}") is injection-safe by binding, not escaping.
    @Override
    List<D> findAll(CharSequence query) {
        doListInternal(query, [:], [], [:], false)
    }

    @Override
    List executeQuery(CharSequence query) {
        doListInternal(query, [:], [], [:], false)
    }

    @Override
    Integer executeUpdate(CharSequence query) {
        doInternalExecuteUpdate(query, [:], [], [:])
    }

    @Override
    D find(CharSequence query) {
        doSingleInternal(query, [:], [], [:], false)
    }

    @Override
    D find(CharSequence query, Map params) {
        doSingleInternal(query, params, [], params, false)
    }

    @Override
    List<D> findAll(CharSequence query, Map params) {
        doListInternal(query, params, [], params, false)
    }

    @Override
    List executeQuery(CharSequence query, Map args) {
        doListInternal(query, args, [], args, false)
    }

    @Override
    Integer executeUpdate(CharSequence query, Map args) {
        doInternalExecuteUpdate(query, args, [], args)
    }

    @Override
    D findWhere(Map queryMap, Map args) {
        validateWhereSort(args)
        if (!queryMap) return null
        if (requestsJoinType(args) || requestsSort(args)) {
            return (D) withWhereCriteria(queryMap, buildFindWhereArgs(args)) { GormQuery query -> query.singleResult() }
        }
        executeSingleHqlQuery(prepareWhereHqlQuery(queryMap, buildFindWhereArgs(args)))
    }

    @Override
    List<D> findAllWhere(Map queryMap, Map args) {
        validateWhereSort(args)
        if (!queryMap) return null
        if (requestsJoinType(args) || requestsSort(args)) {
            // a plain list, as the HQL query returns. The criteria query takes a limit only when it is positive, and
            // max: 0 lists nothing, as Hibernate does for the HQL query of a call without a sort or a join type
            return new ArrayList<D>((List<D>) withWhereCriteria(queryMap, buildQuerySettings(args)) { GormQuery query ->
                query.getMax() == 0 ? Collections.emptyList() : query.list()
            })
        }
        executeListHqlQuery(prepareWhereHqlQuery(queryMap, buildQuerySettings(args)))
    }

    private void validateWhereSort(Map args) {
        if (args?.containsKey(HibernateQueryArgument.SORT.value())) {
            // These calls declare no aliases, including when an empty example returns before querying.
            new HqlListQueryBuilder((GrailsHibernatePersistentEntity) persistentEntity, [sort: args.sort]).buildListHql()
        }
    }

    /**
     * Whether the {@code fetch} argument requests a join type for an association, and not only a fetch mode. A
     * join type also decides which instances a query returns and counts, so such a query is run as a criteria
     * query, which applies it.
     */
    private static boolean requestsJoinType(Map args) {
        Object fetch = args?.get(DynamicFinder.ARGUMENT_FETCH)
        fetch instanceof Map && ((Map) fetch).values().any { Object value -> value instanceof JoinType }
    }

    /**
     * Whether the arguments sort the query. The HQL of {@code findWhere} and {@code findAllWhere} has no order, so
     * a sorted query is run as a criteria query, which sorts it and joins the associations of the sort with left
     * joins, as GORM for Hibernate 5 does.
     */
    private static boolean requestsSort(Map args) {
        args?.get(DynamicFinder.ARGUMENT_SORT) != null
    }

    /**
     * Runs the criteria of {@code findWhere} or {@code findAllWhere} as a detached criteria runs them, and applies
     * the {@code readOnly}, {@code flushMode}, {@code fetchSize} and {@code timeout} arguments and the read-only,
     * flush mode, fetch size and timeout hints, and rejects a negative {@code max} or {@code offset}, as the HQL
     * query of a call without a sort or a join type does. A detached criteria does not read them.
     */
    private Object withWhereCriteria(Map queryMap, Map<String, Object> args, Closure callable) {
        DetachedCriteria<D> criteria = whereCriteria(queryMap)
        if (requestsJoinType(args) && !requestsSort(args)) {
            // on the connection of this API, as the HQL query of a call without a join type runs: the session of the
            // datastore is that of the current tenant, also for a class that is not multi-tenant
            HibernateQuery query = new HibernateQuery(hibernateSession, (GrailsHibernatePersistentEntity) persistentEntity)
            applyTimeoutThatIsNotPositive(query, args)
            return runWhereCriteria(query, criteria, args, callable)
        }
        withDatastoreSession { DatastoreSession session ->
            runWhereCriteria(session.createQuery(persistentClass), criteria, args, callable)
        }
    }

    private Object runWhereCriteria(GormQuery query, DetachedCriteria<D> criteria, Map<String, Object> args, Closure callable) {
        DynamicFinder.applyDetachedCriteria(query, criteria)
        Map<String, Object> criteriaArguments = withoutLazyFetches(args)
        if (args.get(HibernateQueryArgument.SORT.value()) == null && args.containsKey(HibernateQueryArgument.ORDER.value())) {
            // the HQL query of a call without a sort does not order by anything, where a criteria query would
            // order by the identifier in the direction that it is given
            criteriaArguments = new LinkedHashMap<String, Object>(criteriaArguments)
            criteriaArguments.remove(HibernateQueryArgument.ORDER.value())
        }
        DynamicFinder.populateArgumentsForCriteria(persistentClass, query, criteriaArguments)
        if (query instanceof HibernateQuery) {
            // a sorted call hands the driver a fetchSize argument that is not positive in place of the fetch size hint,
            // also with a join type, as GORM for Hibernate 5 does, which reads no fetch size hint there
            Object fetchSizeArgument = args.get(HibernateQueryArgument.FETCH_SIZE.value())
            boolean handsFetchSizeArgument = requestsSort(args) && fetchSizeArgument != null &&
                    HqlQueryMethods.toInteger(fetchSizeArgument) <= 0
            applyQuerySettings((HibernateQuery) query, args, requestsJoinType(args) && !handsFetchSizeArgument)
            if (requestsJoinType(args)) {
                applyRemainingHints((HibernateQuery) query, args)
            }
        }
        // in the template, as the HQL query of an unsorted call runs, so that a session that the template makes
        // read-only loads read-only instances, and a Hibernate exception is translated
        hibernateTemplate.execute { Session templateSession -> callable.call(query) }
    }

    /**
     * The arguments without the {@code fetch} entries that leave a path to be loaded when it is read, which the HQL
     * query leaves out as well. The criteria query would select such a path, and so return the values of a property
     * that is not an association, or reject a path that names no property.
     */
    private static Map<String, Object> withoutLazyFetches(Map<String, Object> args) {
        Object fetch = args.get(DynamicFinder.ARGUMENT_FETCH)
        if (!(fetch instanceof Map)) {
            return args
        }
        Map<String, Object> arguments = new LinkedHashMap<>(args)
        arguments.put(DynamicFinder.ARGUMENT_FETCH, ((Map) fetch).findAll { Object path, Object mode ->
            mode instanceof JoinType || (mode instanceof FetchType ? mode : DynamicFinder.getFetchMode(mode)) == FetchType.EAGER
        })
        arguments
    }

    /**
     * Whether the HQL of {@code list} fetches a path for a value of the {@code fetch} argument: only for {@code join}
     * and {@code eager} as they are written here, and not in another case or as a GString.
     */
    private static boolean isListFetchMode(Object mode) {
        // a String only: the HQL of list does not take a GString for one
        mode instanceof String && (HibernateQueryArgument.JOIN.value() == mode || HibernateQueryArgument.EAGER.value() == mode)
    }

    /**
     * The arguments of a static {@code list} with the {@code fetch} entries that the HQL of {@code list} fetches, and
     * those with a join type, so that a list that runs as a criteria query fetches the same paths. A join type for a
     * path that names something else than associations, which the HQL of {@code list} ignored, is left out, so that
     * the list is the list without it.
     */
    private Map<String, Object> withListFetches(Map<String, Object> args) {
        Object fetch = args.get(DynamicFinder.ARGUMENT_FETCH)
        if (!(fetch instanceof Map)) {
            return args
        }
        Map<String, Object> arguments = new LinkedHashMap<>(args)
        arguments.put(DynamicFinder.ARGUMENT_FETCH, ((Map) fetch).findAll { Object path, Object mode ->
            mode instanceof JoinType && namesAssociations(path.toString()) || isListFetchMode(mode)
        })
        arguments
    }

    /**
     * Whether each name of a path is an association.
     */
    private boolean namesAssociations(String path) {
        PersistentEntity current = persistentEntity
        for (String token : path.split('\\.', -1)) {
            PersistentProperty property = current?.getPropertyByName(token)
            if (!(property instanceof Association)) {
                return false
            }
            current = ((Association) property).associatedEntity
        }
        true
    }

    private static void applyQuerySettings(HibernateQuery query, Map<String, Object> args, boolean handsHintedFetchSize) {
        // the criteria query leaves out a negative max or offset and lists every row, where Hibernate rejects it for
        // the HQL query of an unsorted call
        Object max = args.get(HibernateQueryArgument.MAX.value())
        if (max != null && HqlQueryMethods.toInteger(max) < 0) {
            throw new IllegalArgumentException('Max results cannot be negative')
        }
        Object offset = args.get(HibernateQueryArgument.OFFSET.value())
        if (offset != null && HqlQueryMethods.toInteger(offset) < 0) {
            throw new IllegalArgumentException('First result cannot be negative')
        }
        if (args.containsKey(HibernateQueryArgument.READ_ONLY.value())) {
            query.setReadOnly(HqlQueryMethods.toBoolean(args.get(HibernateQueryArgument.READ_ONLY.value())))
        }
        // the HQL query sets its hints after the arguments, so the read-only hint wins over readOnly there too
        if (args.containsKey(AvailableHints.HINT_READ_ONLY)) {
            query.setReadOnly(HqlQueryMethods.toBoolean(args.get(AvailableHints.HINT_READ_ONLY)))
        }
        if (args.containsKey(HibernateQueryArgument.FLUSH_MODE.value())) {
            query.setHibernateFlushMode(toFlushMode(args.get(HibernateQueryArgument.FLUSH_MODE.value())))
        }
        if (args.containsKey(HibernateQueryArgument.FETCH_SIZE.value())) {
            query.setFetchSize(HqlQueryMethods.toInteger(args.get(HibernateQueryArgument.FETCH_SIZE.value())))
        }
        if (args.containsKey(HibernateQueryArgument.TIMEOUT.value())) {
            query.setTimeout(HqlQueryMethods.toInteger(args.get(HibernateQueryArgument.TIMEOUT.value())))
        }
        // the HQL query hands Hibernate the hints after the arguments, so the hints that the criteria query has a
        // setting for win over the arguments here too, read as Hibernate reads them
        if (args.containsKey(AvailableHints.HINT_FLUSH_MODE)) {
            query.setHibernateFlushMode(hintFlushMode(args.get(AvailableHints.HINT_FLUSH_MODE)))
            // and handed to Hibernate as the hint as well, which flushes for AUTO in a session that does not flush
            // by itself, where the flush mode of a query would follow the session
            query.setHint(AvailableHints.HINT_FLUSH_MODE, args.get(AvailableHints.HINT_FLUSH_MODE))
        }
        if (args.containsKey(AvailableHints.HINT_FETCH_SIZE)) {
            query.setFetchSize(HqlQueryMethods.toInteger(args.get(AvailableHints.HINT_FETCH_SIZE)))
        }
        if (args.containsKey(AvailableHints.HINT_TIMEOUT)) {
            query.setTimeout(HqlQueryMethods.toInteger(args.get(AvailableHints.HINT_TIMEOUT)))
        }
        if (args.containsKey(AvailableHints.HINT_SPEC_QUERY_TIMEOUT)) {
            // in milliseconds, which Hibernate rounds to the seconds of the query timeout
            query.setTimeout((int) Math.round(HqlQueryMethods.toInteger(args.get(AvailableHints.HINT_SPEC_QUERY_TIMEOUT)) / 1000.0d))
        }
        // a sorted findWhere or findAllWhere without a join type hands the driver the fetchSize argument only, as GORM
        // for Hibernate 5 does, which reads no fetch size hint there, and so does one with a join type for a
        // fetchSize argument that is not positive
        Object fetchSize = handsHintedFetchSize && args.containsKey(AvailableHints.HINT_FETCH_SIZE) ?
                args.get(AvailableHints.HINT_FETCH_SIZE) : args.get(HibernateQueryArgument.FETCH_SIZE.value())
        if (fetchSize != null && HqlQueryMethods.toInteger(fetchSize) <= 0) {
            // the criteria query leaves out a fetch size that is not positive, where the HQL query hands it to the
            // driver, which reads some of them, such as the one that makes MySQL stream, and rejects the others
            query.setHint(AvailableHints.HINT_FETCH_SIZE, HqlQueryMethods.toInteger(fetchSize))
        }
    }

    /**
     * Hands Hibernate a timeout that is not positive, which the criteria query leaves out, as the HQL query of a call
     * without a join type does: a timeout of zero takes the place of the timeout that the session gives its queries.
     * The timeout is read as {@link #applyQuerySettings} reads it, the hints after the argument.
     */
    private static void applyTimeoutThatIsNotPositive(HibernateQuery query, Map<String, Object> args) {
        Integer timeout = null
        if (args.get(HibernateQueryArgument.TIMEOUT.value()) != null) {
            timeout = HqlQueryMethods.toInteger(args.get(HibernateQueryArgument.TIMEOUT.value()))
        }
        if (args.get(AvailableHints.HINT_TIMEOUT) != null) {
            timeout = HqlQueryMethods.toInteger(args.get(AvailableHints.HINT_TIMEOUT))
        }
        if (args.get(AvailableHints.HINT_SPEC_QUERY_TIMEOUT) != null) {
            timeout = (int) Math.round(HqlQueryMethods.toInteger(args.get(AvailableHints.HINT_SPEC_QUERY_TIMEOUT)) / 1000.0d)
        }
        if (timeout != null && timeout <= 0) {
            query.setHint(AvailableHints.HINT_TIMEOUT, timeout)
        }
    }

    private static final Set<String> HINTS_WITH_A_SETTING = [
            AvailableHints.HINT_READ_ONLY, AvailableHints.HINT_FLUSH_MODE, AvailableHints.HINT_FETCH_SIZE,
            AvailableHints.HINT_TIMEOUT, AvailableHints.HINT_SPEC_QUERY_TIMEOUT
    ] as Set<String>

    private static final Set<String> ENTITY_GRAPH_HINTS = [
            AvailableHints.HINT_SPEC_LOAD_GRAPH, AvailableHints.HINT_SPEC_FETCH_GRAPH,
            LegacySpecHints.HINT_JAVAEE_LOAD_GRAPH, LegacySpecHints.HINT_JAVAEE_FETCH_GRAPH
    ] as Set<String>

    /**
     * Hands the query the hints that it has no setting for, such as an entity graph, as the HQL query of
     * {@code findWhere} and {@code findAllWhere} without a join type does: a join type in the {@code fetch} argument
     * runs the call as a criteria query, which would otherwise drop them. A sorted call applies no entity graph, as
     * 8.0.x and GORM for Hibernate 5 apply none there.
     */
    private static void applyRemainingHints(HibernateQuery query, Map<String, Object> args) {
        Set<String> definedHints = AvailableHints.definedHints
        args.each { Object name, Object value ->
            if (name instanceof String && definedHints.contains(name) && !HINTS_WITH_A_SETTING.contains(name) &&
                    !(requestsSort(args) && ENTITY_GRAPH_HINTS.contains(name))) {
                query.setHint((String) name, value)
            }
        }
    }

    /**
     * The flush mode of the flush mode hint, read as Hibernate reads it for the HQL query.
     */
    private static FlushMode hintFlushMode(Object flushMode) {
        if (flushMode instanceof FlushMode) {
            return (FlushMode) flushMode
        }
        if (flushMode instanceof FlushModeType) {
            return FlushMode.fromJpaFlushMode((FlushModeType) flushMode)
        }
        return FlushMode.interpretExternalSetting(String.valueOf(flushMode))
    }

    /**
     * The flush mode whose query flush mode is the one that the HQL query reads from a {@code flushMode} argument.
     */
    private static FlushMode toFlushMode(Object flushMode) {
        switch (GrailsQueryFlushMode.mapToHibernateQueryFlushMode(flushMode)) {
            case QueryFlushMode.FLUSH:
                return FlushMode.ALWAYS
            case QueryFlushMode.NO_FLUSH:
                return FlushMode.MANUAL
            default:
                return FlushMode.AUTO
        }
    }

    private DetachedCriteria<D> whereCriteria(Map queryMap) {
        DetachedCriteria<D> criteria = new DetachedCriteria<D>(persistentClass)
        queryMap?.each { Object key, Object value ->
            String propertyName = validateWherePropertyName(key.toString())
            criteria = value == null ? criteria.isNull(propertyName) : criteria.eq(propertyName, value)
        }
        criteria
    }

    private GormQuery prepareWhereHqlQuery(Map queryMap, Map<String, Object> querySettings) {
        Map<String, Object> coercedMap = buildQuerySettings(queryMap)
        return prepareHqlQuery(
                buildWhereHql(coercedMap),
                false,
                false,
                buildWhereParams(coercedMap),
                Collections.emptyList(),
                querySettings
        )
    }

    private String buildWhereHql(Map<String, Object> queryMap) {
        String whereClause = queryMap.collect { String key, Object value ->
            String propertyName = validateWherePropertyName(key)
            value == null ? "$propertyName is null" : "$propertyName = :$propertyName"
        }.join(' and ')
        return "from ${persistentEntity.name} where $whereClause"
    }

    private String validateWherePropertyName(String propertyName) {
        PersistentProperty property = persistentEntity.getPropertyByName(propertyName)
        if (property == null || property.name != propertyName) {
            throw new IllegalArgumentException("Property [$propertyName] is not a valid property of ${persistentEntity.name}")
        }
        return propertyName
    }

    private static Map<String, Object> buildWhereParams(Map<String, Object> queryMap) {
        queryMap.findAll { String key, Object value -> value != null } as Map<String, Object>
    }

    private static Map<String, Object> buildFindWhereArgs(Map args) {
        Map<String, Object> queryArgs = buildQuerySettings(args)
        queryArgs[HibernateQueryArgument.MAX.value()] = 1
        return queryArgs
    }

    private static Map<String, Object> buildQuerySettings(Map args) {
        Map<String, Object> queryArgs = new LinkedHashMap<>()
        args?.each { Object key, Object value -> queryArgs[key.toString()] = value }
        return queryArgs
    }

    @Override
    List executeQuery(CharSequence query, Map namedParams, Map args) {
        doListInternal(query, namedParams, [], args, false)
    }

    @Override
    List executeQuery(CharSequence query, Collection positionalParams, Map args) {
        return doListInternal(query, [:], positionalParams, args, false)
    }

    @Override
    List<D> findAll(CharSequence query, Collection positionalParams, Map args) {
        doListInternal(query, [:], positionalParams, args, false)
    }

    private List<D> getAllInternal(List ids) {
        if (!ids) return []
        String idName = persistentEntity.identity.name
        String entity = persistentEntity.name
        Class<?> idType = persistentEntity.identity.type
        List convertedIds = ids.collect { HibernateRuntimeUtils.convertValueToType(it, idType, conversionService) }
        List<D> results = doListInternal("from $entity where $idName in (:ids)" as String, [ids: convertedIds], [], [:], false)
        Map<Object, D> byId = results.collectEntries { [(it[idName]): it] }
        convertedIds.collect { byId[it] }
    }

    @Override
    List<D> getAll(Serializable... ids) {
        getAllInternal(ids as List)
    }

    protected List<D> doListInternal(CharSequence hql,
                                   Map namedParams,
                                   Collection positionalParams,
                                   Map args
                                    , boolean isNative) {
        GormQuery hqlQuery = prepareHqlQuery(hql, isNative, false, namedParams, positionalParams, args)
        executeListHqlQuery(hqlQuery)
    }

    protected List<D> executeListHqlQuery(GormQuery hqlQuery) {
        firePreQueryEvent(hqlQuery)
        def ds = (List<D>) hqlQuery.list()
        firePostQueryEvent(hqlQuery, ds)
        return ds
    }

    @SuppressWarnings('GroovyAssignabilityCheck')
    private D doSingleInternal(CharSequence hql,
                               Map namedParams,
                               Collection positionalParams,
                               Map args, Map hints = [:], boolean isNative
    ) {
        GormQuery hqlQuery = prepareHqlQuery(hql, isNative, false, namedParams, positionalParams, args)
        executeSingleHqlQuery(hqlQuery)
    }

    @SuppressWarnings('GroovyAssignabilityCheck')
    private D executeSingleHqlQuery(GormQuery hqlQuery) {
        firePreQueryEvent(hqlQuery)
        def sm = hqlQuery.singleResult()
        firePostQueryEvent(hqlQuery, sm)
        return (D) sm
    }

    /**
     * Runs a count of this API, which has one row. The {@code max} and {@code offset} that a listener sets limit the
     * rows of a query, and would discard that row, so they do not apply to a count.
     */
    private Long executeCountHqlQuery(String hql, Map<String, Object> namedParams) {
        GormQuery hqlQuery = prepareHqlQuery(hql, false, false, namedParams, Collections.emptyList(), Collections.emptyMap())
        firePreQueryEvent(hqlQuery)
        hqlQuery.max(-1).offset(-1)
        Object count = hqlQuery.singleResult()
        firePostQueryEvent(hqlQuery, count)
        return count as Long
    }

    @Override
    Integer executeUpdate(CharSequence query, Map params, Map args) {
        doInternalExecuteUpdate(query, params, [], args)
    }

    @Override
    Integer executeUpdate(CharSequence query, Collection indexedParams, Map args) {
        doInternalExecuteUpdate(query, [:], indexedParams, args)
    }

    private Integer doInternalExecuteUpdate(CharSequence hql,
                                            Map namedParams,
                                            Collection positionalParams,
                                            Map args) {
        def hqlQuery = prepareHqlQuery(hql, false, true, namedParams, positionalParams, args)
        firePreQueryEvent(hqlQuery)
        def execute = ((MutationHqlQuery) hqlQuery).executeUpdate()
        firePostQueryEvent(hqlQuery, execute)
        return (Integer) execute
    }

    @SuppressWarnings('GroovyAssignabilityCheck')
    protected GormQuery prepareHqlQuery(CharSequence hql
                                        , boolean isNative
                                        , boolean isUpdate
                                        , Map<String, Object> namedParams
                                        , Collection<Object> positionalParams
                                        , Map<String, Object> querySettings
                                        , Map<String, Object> hints = [:]) {
        if (hints.isEmpty() && querySettings != null) {
            hints = definedHints(querySettings)
        }
        def ctx = HqlQueryContext.prepare(persistentEntity, hql, withStringKeys(namedParams), positionalParams, querySettings, hints, isNative, isUpdate)
        return HibernateHqlQueryCreator.createHqlQuery(
                (HibernateDatastore) datastore,
                sessionFactory,
                persistentEntity,
                ctx
        )
    }

    private static Map<String, Object> definedHints(Map<?, Object> querySettings) {
        Map<String, Object> hints = Collections.emptyMap()
        Set<String> definedHints = AvailableHints.definedHints
        for (Map.Entry<?, Object> setting : querySettings.entrySet()) {
            if (definedHints.contains(setting.key)) {
                if (hints.isEmpty()) {
                    hints = new LinkedHashMap<String, Object>()
                }
                hints.put((String) setting.key, setting.value)
            }
        }
        hints
    }

    /**
     * The parameters by the text of their names, which can be GStrings. A map that has only String names is returned
     * as it is, since the query context copies it.
     */
    private static Map<String, Object> withStringKeys(Map<?, Object> namedParams) {
        if (!namedParams) {
            return Collections.emptyMap()
        }
        for (Object name : namedParams.keySet()) {
            if (!(name instanceof String)) {
                Map<String, Object> coerced = new LinkedHashMap<>()
                for (Map.Entry<?, Object> parameter : namedParams.entrySet()) {
                    coerced.put(parameter.key.toString(), parameter.value)
                }
                return coerced
            }
        }
        (Map<String, Object>) namedParams
    }

    protected Serializable convertIdentifier(Serializable id) {
        def identity = persistentEntity.identity
        if (identity != null) {
            ConversionService conversionService = persistentEntity.mappingContext.conversionService
            if (id != null) {
                Class identityType = identity.type
                Class idInstanceType = id.getClass()
                if (identityType.isAssignableFrom(idInstanceType)) {
                    return id
                } else if (conversionService.canConvert(idInstanceType, identityType)) {
                    try {
                        return (Serializable) conversionService.convert(id, identityType)
                    }
                    catch (Throwable ignored) {
                        return null
                    }
                } else {
                    return null
                }
            }
        }
        return id
    }

    @Override
    List<D> list(Map params = Collections.emptyMap()) {
        if (requiresCriteriaFetch(params)) {
            return listAsCriteria(params)
        }
        HqlListQueryBuilder builder = new HqlListQueryBuilder((GrailsHibernatePersistentEntity) persistentEntity, params)
        String hql = builder.buildListHql()
        HqlQueryContext ctx = HqlQueryContext.prepare(persistentEntity, hql, Collections.emptyMap(), Collections.emptyList(), params, new HashMap<String, Object>(), false, false)
        GormQuery hqlQuery = HibernateHqlQueryCreator.createHqlQuery(
                (HibernateDatastore) datastore,
                sessionFactory,
                persistentEntity,
                ctx
        )
        firePreQueryEvent(hqlQuery)
        if (params.containsKey('max')) {
            return new HibernatePagedResultList(getHibernateTemplate(), persistentEntity, hqlQuery)
        }
        List<D> result = (List<D>) hqlQuery.list()
        firePostQueryEvent(hqlQuery, result)
        result
    }

    /**
     * Runs a static list as a criteria query, with the arguments as the HQL of {@code list} reads them: the default
     * sort of the mapping applies, with its own directions, when the arguments name no sort, and {@code max: 0}
     * lists no instance, where a criteria query takes it as no limit. The total of such an empty page counts what
     * the query would list. The query applies the {@code readOnly}, {@code flushMode}, {@code fetchSize} and
     * {@code timeout} arguments, and lists an instance once for each element of a collection that it sorts by, as the
     * HQL of {@code list} does; a detached criteria does neither.
     */
    private List<D> listAsCriteria(Map params) {
        Map arguments = new LinkedHashMap(params)
        // the HQL of list rejects an invalid direction also where a sort map or the sort of the mapping gives the
        // directions, which a criteria query reads instead
        Object order = arguments.get(HibernateQueryArgument.ORDER.value())
        DynamicFinder.normalizeDirection(order instanceof String ? (String) order : null)
        if (order != null && !(order instanceof String)) {
            // the HQL of list reads a String only as the direction, and sorts in ascending order for a GString
            arguments.remove(HibernateQueryArgument.ORDER.value())
        }
        Object sort = arguments.get(HibernateQueryArgument.SORT.value())
        if (sort != null && !(sort instanceof String) && !(sort instanceof Map)) {
            // the HQL of list reads a String or a Map only as the sort, and applies the sort of the mapping otherwise
            arguments.remove(HibernateQueryArgument.SORT.value())
        }
        if (arguments.get(HibernateQueryArgument.SORT.value()) == null) {
            Mapping mapping = ((HibernateMappingContext) persistentEntity.mappingContext).mappingCacheHolder.getMapping(persistentClass)
            // a single sort property of the mapping is a map of one entry as well
            Map namesAndDirections = ((SortConfig) mapping?.getSort())?.namesAndDirections
            if (namesAndDirections) {
                arguments.put(HibernateQueryArgument.SORT.value(), new LinkedHashMap(namesAndDirections))
            }
        }
        if (arguments.get(HibernateQueryArgument.SORT.value()) == null) {
            // the HQL of list checks a direction that comes without a sort and does not order by anything, where a
            // criteria query would order by the identifier
            arguments.remove(HibernateQueryArgument.ORDER.value())
        }
        // the HQL of list sorts without regard to case unless ignoreCase is false, also when it is null, and with
        // regard to case for a value that is not a Boolean, where a criteria query converts the value
        String ignoreCase = HibernateQueryArgument.IGNORE_CASE.value()
        if (arguments.containsKey(ignoreCase)) {
            Object value = arguments.get(ignoreCase)
            arguments.put(ignoreCase, value == null || (value instanceof Boolean && (Boolean) value))
        }
        Object max = arguments.get(HibernateQueryArgument.MAX.value())
        boolean listsNoInstance = max != null && conversionService.convert(max, Integer) == 0
        // on the connection of this API, as the HQL query of a list without a join type runs: the session of the
        // datastore is that of the current tenant, also for a class that is not multi-tenant
        HibernateQuery query = listsNoInstance ? queryListingNoInstance(hibernateSession) :
                fetchesCollection(withListFetches(arguments)) ? queryListingEachInstanceOnce(hibernateSession) :
                new HibernateQuery(hibernateSession, (GrailsHibernatePersistentEntity) persistentEntity)
        DynamicFinder.populateArgumentsForCriteria(persistentClass, query, withListFetches(arguments))
        applyQuerySettings(query, arguments, true)
        applyTimeoutThatIsNotPositive(query, arguments)
        query.setRowForEachElement(true)
        query.setSortedByUpperCase(true)
        // in the template, as the HQL query of a list without a join type runs, so that a session that the
        // template makes read-only loads read-only instances, and a Hibernate exception is translated
        (List<D>) hibernateTemplate.execute { Session templateSession ->
            // a page whenever the arguments name max, as with Hibernate 5, also for a null max, which limits nothing
            // the total, read after the list, is counted in the template, as the total of the HQL query of a list
            // without a join type is, so that the count flushes the session as the template does
            arguments.containsKey(HibernateQueryArgument.MAX.value()) ?
                    new HibernatePagedResultList(hibernateTemplate, (GrailsHibernatePersistentEntity) persistentEntity, query) :
                    query.list()
        }
    }

    /**
     * The query of a page of {@code max: 0}, which lists no instance, as the HQL of {@code list} does; the total of
     * the page counts what a copy of the query lists.
     */
    private HibernateQuery queryListingNoInstance(HibernateSession session) {
        GrailsHibernatePersistentEntity entity = (GrailsHibernatePersistentEntity) persistentEntity
        new HibernateQuery(session, entity) {
            @Override
            List list() {
                Collections.emptyList()
            }
        }
    }

    /**
     * The query of a static {@code list} that fetches a collection, which lists each instance once, as GORM for
     * Hibernate 5 does: also when the list loads a bag after the query next to a sort by another collection, whose
     * rows repeat an instance. The pages still go through those rows, and the total counts them. A {@code null} that a
     * right join lists for a row without an instance stays a row of its own.
     */
    private HibernateQuery queryListingEachInstanceOnce(HibernateSession session) {
        GrailsHibernatePersistentEntity entity = (GrailsHibernatePersistentEntity) persistentEntity
        new HibernateQuery(session, entity) {
            @Override
            List list(Session currentSession) {
                Set<Object> listed = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>())
                List<Object> instances = []
                for (Object row : super.list(currentSession)) {
                    if (row == null || listed.add(row)) {
                        instances.add(row)
                    }
                }
                instances
            }
        }
    }

    /**
     * Whether the {@code fetch} argument of a static {@code list} fetches a collection, also on a longer path through
     * one, with a join type or a fetch mode that the list fetches. A collection that is mapped to a column of its
     * owner, as a serializable one is, is read with its owner and has nothing to join, so its path fetches nothing, as
     * the criteria query leaves it out.
     */
    private boolean fetchesCollection(Map<String, Object> arguments) {
        Object fetch = arguments.get(HibernateQueryArgument.FETCH.value())
        if (!(fetch instanceof Map)) {
            return false
        }
        for (Object path : ((Map) fetch).keySet()) {
            PersistentEntity current = persistentEntity
            for (String token : path.toString().split('\\.', -1)) {
                PersistentProperty property = current?.getPropertyByName(token)
                if (!(property instanceof Association) || property instanceof Embedded) {
                    break
                }
                if (property instanceof ToMany && property instanceof HibernatePersistentProperty &&
                        !HibernateToManyProperty.isBoundAsCollection((HibernatePersistentProperty) property)) {
                    break
                }
                if (property instanceof ToMany) {
                    return true
                }
                current = ((Association) property).associatedEntity
            }
        }
        false
    }

    /**
     * Whether {@code list} runs as a criteria query: for a join type in the {@code fetch} argument, which only a
     * criteria query applies, and for a fetch of a nested path or of a bag that the query sorts. A {@code join} or
     * {@code eager} fetch mode for a path that does not consist of associations keeps the HQL of {@code list}, which
     * rejects it.
     */
    private boolean requiresCriteriaFetch(Map params) {
        Object fetch = params.get(HibernateQueryArgument.FETCH.value())
        if (!(fetch instanceof Map)) {
            return false
        }
        boolean criteriaFetch = requestsJoinType(params)
        for (Object item : ((Map) fetch).entrySet()) {
            Map.Entry entry = (Map.Entry) item
            if (!isListFetchMode(entry.value)) {
                continue
            }
            String path = entry.key.toString()
            boolean sortedBag = false
            PersistentEntity current = persistentEntity
            // a path that ends with a dot has an empty last name, which the HQL of list rejects as well
            for (String token : path.split('\\.', -1)) {
                PersistentProperty property = current?.getPropertyByName(token)
                if (!(property instanceof Association) || property instanceof Embedded) {
                    // the HQL of list rejects a path that does not consist of associations, as it did before, also
                    // next to a path that a criteria query would fetch or a join type
                    return false
                }
                sortedBag |= property instanceof ToMany && property.type == Collection && params.containsKey(HibernateQueryArgument.SORT.value())
                current = ((Association) property).associatedEntity
            }
            criteriaFetch |= path.contains('.') || sortedBag
        }
        criteriaFetch
    }

    @Override
    def propertyMissing(String name) {
        // Delegate to the base implementation, which resolves dynamic finder property
        // access to a finder closure before falling back to connection-source qualifier
        // lookup. Returning a qualifier API unconditionally would break finder calls that
        // Groovy resolves via the property channel (e.g. Entity.findByName(arg)).
        return super.propertyMissing(name)
    }

    @Override
    GrailsCriteria createCriteria() {
        return new HibernateCriteriaBuilder(persistentClass, sessionFactory, (HibernateDatastore) datastore)
    }

    protected void firePostQueryEvent(GormQuery query, Object result) {
        if ((queryEventOverrides & (OVERRIDE_LEGACY_POST | OVERRIDE_QUERY_POST)) == OVERRIDE_LEGACY_POST) {
            dispatchLegacyPostQueryEvent(query, result)
            return
        }
        publishPostQueryEvent(query, result)
    }

    /**
     * @deprecated Override {@link #firePostQueryEvent(org.grails.datastore.mapping.query.Query, Object)} instead so
     * listeners receive the executing query.
     */
    @Deprecated(since = '10.0', forRemoval = true)
    protected void firePostQueryEvent(Object result) {
        GormQuery query = activeOrFallbackEventQuery()
        if (query != null) {
            publishPostQueryEvent(query, result)
        }
    }

    protected void firePreQueryEvent(GormQuery query) {
        if ((queryEventOverrides & (OVERRIDE_LEGACY_PRE | OVERRIDE_QUERY_PRE)) == OVERRIDE_LEGACY_PRE) {
            dispatchLegacyPreQueryEvent(query)
            return
        }
        publishPreQueryEvent(query)
    }

    /**
     * @deprecated Override {@link #firePreQueryEvent(org.grails.datastore.mapping.query.Query)} instead so
     * listeners receive the executing query.
     */
    @Deprecated(since = '10.0', forRemoval = true)
    protected void firePreQueryEvent() {
        GormQuery query = activeOrFallbackEventQuery()
        if (query != null) {
            publishPreQueryEvent(query)
        }
    }

    private void dispatchLegacyPreQueryEvent(GormQuery query) {
        ActiveEventQuery previous = ACTIVE_EVENT_QUERY.get()
        ACTIVE_EVENT_QUERY.set(new ActiveEventQuery(this, query))
        try {
            firePreQueryEvent()
        }
        finally {
            restoreActiveEventQuery(previous)
        }
    }

    private void dispatchLegacyPostQueryEvent(GormQuery query, Object result) {
        ActiveEventQuery previous = ACTIVE_EVENT_QUERY.get()
        ACTIVE_EVENT_QUERY.set(new ActiveEventQuery(this, query))
        try {
            firePostQueryEvent(result)
        }
        finally {
            restoreActiveEventQuery(previous)
        }
    }

    private GormQuery activeOrFallbackEventQuery() {
        ActiveEventQuery active = ACTIVE_EVENT_QUERY.get()
        if (active != null && active.api.is(this)) {
            return active.query
        }
        if (datastore.applicationEventPublisher == null) {
            return null
        }
        HibernateSession eventSession = new HibernateSession((HibernateDatastore) datastore, sessionFactory)
        return new HibernateQuery(eventSession, (GrailsHibernatePersistentEntity) persistentEntity)
    }

    private static void restoreActiveEventQuery(ActiveEventQuery previous) {
        if (previous == null) {
            ACTIVE_EVENT_QUERY.remove()
        }
        else {
            ACTIVE_EVENT_QUERY.set(previous)
        }
    }

    private void publishPostQueryEvent(GormQuery query, Object result) {
        ApplicationEventPublisher publisher = datastore.applicationEventPublisher
        if (publisher != null) {
            List<?> list = result instanceof List ? (List<?>) result : Collections.singletonList(result)
            publisher.publishEvent(new PostQueryEvent(datastore, query, list))
        }
    }

    private void publishPreQueryEvent(GormQuery query) {
        ApplicationEventPublisher publisher = datastore.applicationEventPublisher
        if (publisher != null) {
            publisher.publishEvent(new PreQueryEvent(datastore, query))
        }
    }
}
