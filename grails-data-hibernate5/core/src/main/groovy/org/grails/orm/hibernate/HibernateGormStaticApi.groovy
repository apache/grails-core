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

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic

import jakarta.persistence.FlushModeType
import jakarta.persistence.LockModeType
import jakarta.persistence.TransactionRequiredException
import jakarta.persistence.criteria.CriteriaBuilder
import jakarta.persistence.criteria.CriteriaQuery
import jakarta.persistence.criteria.Expression
import jakarta.persistence.criteria.Root

import org.hibernate.Criteria
import org.hibernate.criterion.CriteriaSpecification
import org.hibernate.FlushMode
import org.hibernate.LockMode
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.engine.spi.EntityKey
import org.hibernate.engine.spi.PersistenceContext
import org.hibernate.engine.spi.SessionImplementor
import org.hibernate.engine.spi.Status
import org.hibernate.jpa.QueryHints
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.query.Query

import org.springframework.core.convert.ConversionService
import org.grails.orm.hibernate.support.hibernate5.SessionHolder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager

import grails.orm.HibernateCriteriaBuilder
import org.grails.datastore.gorm.finders.DynamicFinder
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.gorm.finders.FinderMethod
import org.grails.datastore.gorm.internal.RefreshLockArguments
import org.grails.datastore.mapping.query.api.BuildableCriteria as GrailsCriteria
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.orm.hibernate.exceptions.GrailsQueryException
import org.grails.orm.hibernate.cfg.GrailsHibernateUtil
import org.grails.orm.hibernate.query.GrailsHibernateQueryUtils
import org.grails.orm.hibernate.query.HibernateHqlQuery
import org.grails.orm.hibernate.query.HibernateQuery
import org.grails.orm.hibernate.query.PagedResultList

/**
 * The implementation of the GORM static method contract for Hibernate
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@CompileStatic
class HibernateGormStaticApi<D> extends AbstractHibernateGormStaticApi<D> {

    protected SessionFactory sessionFactory
    protected ConversionService conversionService
    protected Class identityType
    protected ClassLoader classLoader
    protected String qualifier
    private HibernateGormInstanceApi<D> instanceApi
    private int defaultFlushMode

    HibernateGormStaticApi(Class<D> persistentClass, HibernateDatastore datastore, List<FinderMethod> finders,
                ClassLoader classLoader, PlatformTransactionManager transactionManager, String qualifier = null) {
        super(persistentClass, datastore, finders, transactionManager)
        this.classLoader = classLoader
        this.qualifier = qualifier
        sessionFactory = datastore.getSessionFactory()
        conversionService = datastore.mappingContext.conversionService

        identityType = persistentEntity.identity?.type
        this.defaultFlushMode = datastore.getDefaultFlushMode()
        instanceApi = new HibernateGormInstanceApi<>(persistentClass, datastore, classLoader)
    }

    @Override
    GrailsHibernateTemplate getHibernateTemplate() {
        return (GrailsHibernateTemplate) super.getHibernateTemplate()
    }

    /**
     * The connection this api was created for. {@code AbstractGormApi} records {@code DEFAULT} for every api
     * built through the deprecated constructor this class uses, so the qualifier is kept here instead, and
     * an entity mapped to a single named datasource reports that one when no qualifier was given.
     */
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

    @Override
    List<D> list(Map params = Collections.emptyMap()) {
        hibernateTemplate.execute { Session session ->
            CriteriaBuilder criteriaBuilder = session.getCriteriaBuilder()
            CriteriaQuery criteriaQuery = criteriaBuilder.createQuery(persistentEntity.javaClass)
            Root queryRoot = criteriaQuery.from(persistentEntity.javaClass)
            List<String> deferred = GrailsHibernateQueryUtils.populateArgumentsForListQuery(
                    persistentEntity,
                    criteriaQuery,
                    queryRoot,
                    criteriaBuilder,
                    params,
                    datastore.mappingContext.conversionService,
                    true
            )
            Query query = session.createQuery(criteriaQuery)
            if (criteriaQuery.isDistinct()) {
                // a query that fetches a collection returns each instance once, without a distinct in the SQL,
                // which would compare every fetched column and reject an order by a column that it does not select
                query.setHint(QueryHints.HINT_PASS_DISTINCT_THROUGH, false)
                if (!deferred.isEmpty()) {
                    // Without a collection fetch Hibernate no longer deduplicates the joined rows.
                    query.setResultTransformer(CriteriaSpecification.DISTINCT_ROOT_ENTITY)
                }
            }

            GrailsHibernateQueryUtils.populateArgumentsForCriteria(
                    persistentEntity,
                    query,
                    params,
                    datastore.mappingContext.conversionService,
                    true
            )

            HibernateHqlQuery hibernateQuery = new HibernateHqlQuery(
                    new HibernateSession((HibernateDatastore) datastore, sessionFactory),
                    persistentEntity,
                    query
            )
            hibernateTemplate.applySettings(query)

            params = params ? new HashMap(params) : Collections.emptyMap()
            List<D> results
            if (params.containsKey(DynamicFinder.ARGUMENT_MAX)) {
                results = new PagedResultList(
                        hibernateTemplate,
                        persistentEntity,
                        hibernateQuery,
                        criteriaQuery,
                        queryRoot,
                        criteriaBuilder
                )
            }
            else {
                results = hibernateQuery.list()
            }
            GrailsHibernateUtil.initializeCollections(persistentEntity, results, deferred)
            return results
        }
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
        def builder = new HibernateCriteriaBuilder(persistentClass, sessionFactory)
        builder.datastore = (AbstractHibernateDatastore) datastore
        builder.conversionService = conversionService
        return builder
    }

    @Override
    D lock(Serializable id) {
        if (!persistentEntity.isMultiTenant()) {
            return (D) hibernateTemplate.lock((Class) persistentClass, convertIdentifier(id), LockMode.PESSIMISTIC_WRITE)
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
        CriteriaBuilder criteriaBuilder = session.getCriteriaBuilder()
        CriteriaQuery criteriaQuery = criteriaBuilder.createQuery(persistentEntity.javaClass)
        Root queryRoot = criteriaQuery.from(persistentEntity.javaClass)
        criteriaQuery = criteriaQuery.where(
                criteriaBuilder.equal((Expression<?>) queryRoot.get(persistentEntity.identity.name), identifier)
        )
        (D) proxyHandler.unwrap(session.createQuery(criteriaQuery).setLockMode(lockMode).uniqueResult())
    }

    private Object findManagedInstance(Session session, Serializable id) {
        SessionImplementor sessionImplementor = session.unwrap(SessionImplementor)
        EntityPersister persister = sessionImplementor.factory.metamodel.entityPersister(persistentClass)
        EntityKey key = sessionImplementor.generateEntityKey(id, persister)
        PersistenceContext persistenceContext = sessionImplementor.persistenceContextInternal
        Object entity = persistenceContext.getEntity(key)
        if (entity == null) {
            return null
        }
        Status status = persistenceContext.getEntry(entity)?.status
        if (status == Status.DELETED || status == Status.GONE) {
            // A deleted entity is no longer attached for refresh purposes; fall back to the locked load,
            // which reports the row as gone the same way lock(id) does.
            return null
        }
        // Return the proxy when the caller holds one, so the result is the instance already in use.
        persistenceContext.getProxy(key) ?: entity
    }

    @Override
    Integer executeUpdate(CharSequence query, Map params, Map args) {

        if (query instanceof GString) {
            params = new LinkedHashMap(params)
            query = buildNamedParameterQueryFromGString((GString) query, params)
        }

        def template = hibernateTemplate
        SessionFactory sessionFactory = this.sessionFactory
        return (Integer) template.execute { Session session ->
            Query q = (Query) session.createQuery(query.toString())
            template.applySettings(q)
            def sessionHolder = (SessionHolder) TransactionSynchronizationManager.getResource(sessionFactory)
            if (sessionHolder && sessionHolder.hasTimeout()) {
                q.timeout = sessionHolder.timeToLiveInSeconds
            }

            populateQueryArguments(q, params)
            populateQueryArguments(q, args)
            populateQueryWithNamedArguments(q, params)

            return withQueryEvents(q) {
                q.executeUpdate()
            }
        }
    }

    @Override
    Integer executeUpdate(CharSequence query, Collection params, Map args) {
        if (query instanceof GString) {
            throw new GrailsQueryException("Unsafe query [$query]. GORM cannot automatically escape a GString value when combined with ordinal parameters, so this query is potentially vulnerable to HQL injection attacks. Please embed the parameters within the GString so they can be safely escaped.")
        }

        def template = hibernateTemplate
        SessionFactory sessionFactory = this.sessionFactory

        return (Integer) template.execute { Session session ->
            Query q = (Query) session.createQuery(query.toString())
            template.applySettings(q)
            def sessionHolder = (SessionHolder) TransactionSynchronizationManager.getResource(sessionFactory)
            if (sessionHolder && sessionHolder.hasTimeout()) {
                q.timeout = sessionHolder.timeToLiveInSeconds
            }

            params.eachWithIndex { val, int i ->
                if (val instanceof CharSequence) {
                    q.setParameter(i, val.toString())
                }
                else {
                    q.setParameter(i, val)
                }
            }
            populateQueryArguments(q, args)
            return withQueryEvents(q) {
                q.executeUpdate()
            }
        }
    }

    protected <T> T withQueryEvents(Query query, Closure<T> callable) {
        HibernateDatastore hibernateDatastore = (HibernateDatastore) datastore

        def eventPublisher = hibernateDatastore.applicationEventPublisher

        def hqlQuery = new HibernateHqlQuery(new HibernateSession(hibernateDatastore, sessionFactory), persistentEntity, query)
        eventPublisher.publishEvent(new PreQueryEvent(hibernateDatastore, hqlQuery))

        def result = callable.call()

        eventPublisher.publishEvent(new PostQueryEvent(hibernateDatastore, hqlQuery, Collections.singletonList(result)))
        return result
    }

    @Override
    protected void firePostQueryEvent(Session session, Criteria criteria, Object result) {
        if (result instanceof List) {
            datastore.applicationEventPublisher.publishEvent(new PostQueryEvent(datastore, new HibernateQuery(criteria, persistentEntity), (List) result))
        }
        else {
            datastore.applicationEventPublisher.publishEvent(new PostQueryEvent(datastore, new HibernateQuery(criteria, persistentEntity), Collections.singletonList(result)))
        }
    }

    @Override
    protected void firePreQueryEvent(Session session, Criteria criteria) {
        HibernateQuery query = new HibernateQuery(criteria, persistentEntity)
        datastore.applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, query))
        // makes the joins that criteria a listener added need, since the query itself is not executed
        query.getHibernateCriteria()
    }

    @Override
    protected HibernateHqlQuery createHqlQuery(Session session, Query q) {
        HibernateSession hibernateSession = new HibernateSession((HibernateDatastore) datastore, sessionFactory)
        FlushMode hibernateMode = session.getHibernateFlushMode()
        switch (hibernateMode) {
            case FlushMode.AUTO:
                hibernateSession.setFlushMode(FlushModeType.AUTO)
                break
            case FlushMode.ALWAYS:
                hibernateSession.setFlushMode(FlushModeType.AUTO)
                break
            default:
                hibernateSession.setFlushMode(FlushModeType.COMMIT)

        }
        HibernateHqlQuery query = new HibernateHqlQuery(hibernateSession, persistentEntity, q)
        return query
    }

    @CompileDynamic
    protected void setResultTransformer(Criteria c) {
        c.resultTransformer = Criteria.DISTINCT_ROOT_ENTITY
    }
}
