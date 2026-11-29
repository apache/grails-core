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
package org.grails.orm.hibernate;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.persistence.FlushModeType;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.JoinType;

import org.hibernate.FlushMode;
import org.hibernate.HibernateException;
import org.hibernate.LockMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.query.MutationQuery;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.convert.ConversionService;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.gorm.timestamp.DefaultTimestampProvider;
import org.grails.datastore.mapping.core.AbstractAttributeStoringSession;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.engine.Persister;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.config.GormProperties;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.ToOne;
import org.grails.datastore.mapping.proxy.ProxyHandler;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.QueryAliasAwareSession;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.datastore.mapping.query.event.PostQueryEvent;
import org.grails.datastore.mapping.query.event.PreQueryEvent;
import org.grails.datastore.mapping.query.jpa.JpaQueryBuilder;
import org.grails.datastore.mapping.query.jpa.JpaQueryInfo;
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher;
import org.grails.datastore.mapping.transactions.Transaction;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentEntity;
import org.grails.orm.hibernate.proxy.HibernateProxyHandler;
import org.grails.orm.hibernate.query.HibernateHqlQueryCreator;
import org.grails.orm.hibernate.query.HibernateQuery;
import org.grails.orm.hibernate.query.HqlQueryContext;
import org.grails.orm.hibernate.query.MutationHqlQuery;
import org.grails.orm.hibernate.query.SqlRestriction;
import org.grails.orm.hibernate.query.SqlRestrictionHqlRenderer;

/**
 * Session implementation that wraps a Hibernate {@link org.hibernate.Session}.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings({"rawtypes", "PMD.DataflowAnomalyAnalysis", "PMD.AvoidDuplicateLiterals"})
public class HibernateSession extends AbstractAttributeStoringSession implements QueryAliasAwareSession {

    static {
        // A bulk delete or update is written as HQL by JpaQueryBuilder, which does not know SqlRestriction.
        JpaQueryBuilder.registerHqlRenderer(SqlRestriction.class, new SqlRestrictionHqlRenderer());
    }

    /** The datastore. */
    protected HibernateDatastore datastore;

    /** The connected. */
    protected boolean connected = true;

    /** The hibernate template. */
    protected IHibernateTemplate hibernateTemplate;

    ProxyHandler proxyHandler = new HibernateProxyHandler();
    DefaultTimestampProvider timestampProvider;

    public HibernateSession(HibernateDatastore hibernateDatastore, SessionFactory sessionFactory) {
        datastore = hibernateDatastore;
        hibernateTemplate = (IHibernateTemplate) hibernateDatastore.getHibernateTemplate();
    }

    @Override
    public boolean isSchemaless() {
        return false;
    }

    @Override
    public Serializable insert(Object o) {
        return persist(o);
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public void disconnect() {
        connected = false; // don't actually do any disconnection here. This will be handled by OSVI
    }

    @Override
    public Transaction beginTransaction() {
        throw new UnsupportedOperationException("Use HibernatePlatformTransactionManager instead");
    }

    @Override
    public Transaction beginTransaction(TransactionDefinition definition) {
        throw new UnsupportedOperationException("Use HibernatePlatformTransactionManager instead");
    }

    @Override
    public MappingContext getMappingContext() {
        return getDatastore().getMappingContext();
    }

    @Override
    public Serializable persist(Object o) {
        hibernateTemplate.persist(o);
        try {
            MappingContext ctx = getDatastore().getMappingContext();
            GrailsHibernatePersistentEntity pe = (GrailsHibernatePersistentEntity)
                    ctx.getPersistentEntity(o.getClass().getName());
            if (pe != null) {
                return ctx.getEntityReflector(pe).getIdentifier(o);
            }
        } catch (Exception ignored) {
            // ignore and return null when identifier cannot be obtained
        }
        return null;
    }

    @Override
    public Object merge(Object o) {
        return hibernateTemplate.merge(o);
    }

    @Override
    public void refresh(Object o) {
        hibernateTemplate.refresh(o);
    }

    @Override
    public void attach(Object o) {
        ((GrailsHibernateTemplate) hibernateTemplate).execute(session -> {
            HibernateAttachSupport.attach(o, session);
            return null;
        });
    }

    @Override
    public void flush() {
        hibernateTemplate.flush();
    }

    @Override
    public void clear() {
        hibernateTemplate.clear();
    }

    @Override
    public void clear(Object o) {
        hibernateTemplate.evict(o);
    }

    @Override
    public boolean contains(Object o) {
        return hibernateTemplate.contains(o);
    }

    @Override
    public void lock(Object o) {
        hibernateTemplate.lock(o, LockMode.PESSIMISTIC_WRITE);
    }

    @Override
    public void unlock(Object o) {
        // do nothing
    }

    /**
     * @deprecated persist method needs to be changed to void
     * @param objects The Objects
     * @return the result
     */
    @Deprecated
    @Override
    public List<Serializable> persist(Iterable objects) {
        List<Serializable> ids = new ArrayList<>();
        for (Object object : objects) {
            Serializable id = persist(object);
            ids.add(id);
        }
        return ids;
    }

    @Override
    public <T> T retrieve(Class<T> type, Serializable key) {
        return getHibernateTemplate().execute(session -> session.find(type, key));
    }

    @Override
    public <T> T proxy(Class<T> type, Serializable key) {
        return hibernateTemplate.load(type, key);
    }

    @Override
    public <T> T lock(Class<T> type, Serializable key) {
        return getHibernateTemplate().execute(session -> session.find(type, key, LockModeType.PESSIMISTIC_WRITE));
    }

    @Override
    public void delete(Iterable objects) {
        Collection list = getIterableAsCollection(objects);
        hibernateTemplate.deleteAll(list);
    }

    protected Collection<?> getIterableAsCollection(Iterable<?> objects) {
        if (objects instanceof Collection<?> coll) {
            return coll;
        }
        List<Object> list = new ArrayList<>();
        for (Object object : objects) {
            list.add(object);
        }
        return list;
    }

    @Override
    public void delete(Object obj) {
        hibernateTemplate.remove(obj);
    }

    @Override
    public List retrieveAll(Class type, Serializable... keys) {
        return retrieveAll(type, Arrays.asList(keys));
    }

    @Override
    public Persister getPersister(Object o) {
        return null;
    }

    @Override
    public Transaction getTransaction() {
        throw new UnsupportedOperationException("Use HibernatePlatformTransactionManager instead");
    }

    @Override
    public boolean hasTransaction() {
        Object resource = TransactionSynchronizationManager.getResource(hibernateTemplate.getSessionFactory());
        return resource != null;
    }

    @Override
    public Datastore getDatastore() {
        return datastore;
    }

    @Override
    public boolean isDirty(Object o) {
        // not used, Hibernate manages dirty checking itself
        return true;
    }

    @Override
    public Object getNativeInterface() {
        return hibernateTemplate;
    }

    @Override
    public void setSynchronizedWithTransaction(boolean synchronizedWithTransaction) {
        // no-op
    }

    @Override
    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    public Serializable getObjectIdentifier(Object instance) {
        if (instance == null) return null;
        if (proxyHandler.isProxy(instance)) {
            return (Serializable)
                    ((HibernateProxy) instance).getHibernateLazyInitializer().getIdentifier();
        }
        Class<?> type = instance.getClass();
        ClassPropertyFetcher cpf = ClassPropertyFetcher.forClass(type);
        final GrailsHibernatePersistentEntity persistentEntity = (GrailsHibernatePersistentEntity) getMappingContext().getPersistentEntity(type.getName());
        if (persistentEntity != null) {
            return (Serializable) cpf.getPropertyValue(
                    instance, persistentEntity.getIdentity().getName());
        }
        return null;
    }

    /**
     * Deletes all objects matching the given criteria.
     *
     * @param criteria The criteria
     * @return The total number of records deleted
     */
    @Override
    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    public long deleteAll(final QueryableCriteria criteria) {
        rejectPagination(criteria, "deleteAll()");
        return getHibernateTemplate().execute((GrailsHibernateTemplate.HibernateCallback<Integer>) session -> {
            JpaQueryBuilder builder = new JpaQueryBuilder(requireFetchJoins(criteria));
            builder.setConversionService(getMappingContext().getConversionService());
            builder.setHibernateCompatible(true);
            JpaQueryInfo jpaQueryInfo = builder.buildDelete();

            var query = createMutationQuery(session, jpaQueryInfo);

            HqlQueryContext ctx = HqlQueryContext.prepare(criteria.getPersistentEntity(), jpaQueryInfo.getQuery(), null, null, null, new HashMap<>(), false, true);
            MutationHqlQuery hqlQuery = (MutationHqlQuery) HibernateHqlQueryCreator.createHqlQuery((HibernateDatastore) getDatastore(), hibernateTemplate.getSessionFactory(), criteria.getPersistentEntity(), ctx);
            ApplicationEventPublisher applicationEventPublisher = datastore.getApplicationEventPublisher();
            applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, hqlQuery));
            int result = query.executeUpdate();
            applicationEventPublisher.publishEvent(
                    new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result)));
            return result;
        });
    }

    /**
     * A bulk {@code delete} or {@code update} statement has no {@code LIMIT} or {@code OFFSET}, so a
     * criteria that carries {@code max} or {@code offset} would write to every matching row. Refuse it.
     */
    private static void rejectPagination(QueryableCriteria<?> criteria, String operation) {
        Integer max = criteria.getDefaultMax();
        Integer offset = criteria.getDefaultOffset();
        if (max == null && offset == null) {
            return;
        }
        StringBuilder unsupported = new StringBuilder();
        if (max != null) {
            unsupported.append("max(").append(max).append(')');
        }
        if (offset != null) {
            if (!unsupported.isEmpty()) {
                unsupported.append(", ");
            }
            unsupported.append("offset(").append(offset).append(')');
        }
        throw new InvalidDataAccessResourceUsageException(operation + " cannot limit the rows it writes to, " +
                "so it does not support " + unsupported + "; remove it or select the ids first");
    }

    /**
     * A read fetches an association that has a requested inner join with the entity, which leaves out a row without
     * it, whether or not a criterion names the association. A bulk statement cannot fetch, so it requires the
     * association with a criterion.
     */
    private static QueryableCriteria<?> requireFetchJoins(QueryableCriteria<?> criteria) {
        QueryableCriteria<?> materialized = criteria.materializeLazyCriteria();
        if (!(materialized instanceof DetachedCriteria<?> detached) || !detached.getJoinTypes().containsValue(JoinType.INNER)) {
            return materialized;
        }
        DetachedCriteria<?> required = (DetachedCriteria<?>) detached.clone();
        detached.getJoinTypes().forEach((path, joinType) -> {
            PersistentProperty property = detached.getPersistentEntity().getPropertyByName(path);
            if (joinType == JoinType.INNER && property instanceof Association<?> association && !(association instanceof Embedded)) {
                required.add(association instanceof ToOne ? new Query.IsNotNull(path) : new Query.IsNotEmpty(path));
            }
        });
        return required;
    }

    private MutationQuery createMutationQuery(Session session, JpaQueryInfo jpaQueryInfo) {
        org.hibernate.query.MutationQuery query = session.createMutationQuery(jpaQueryInfo.getQuery());

        List<?> parameters = jpaQueryInfo.getParameters();
        if (parameters != null) {
            for (int i = 0; i < parameters.size(); i++) {
                query.setParameter(JpaQueryBuilder.PARAMETER_NAME_PREFIX + (i + 1), parameters.get(i));
            }
        }
        return query;
    }

    /**
     * Updates all objects matching the given criteria and property values.
     *
     * @param criteria The criteria
     * @param properties The properties
     * @return The total number of records updated
     */
    @Override
    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    public long updateAll(final QueryableCriteria criteria, final Map<String, Object> properties) {
        rejectPagination(criteria, "updateAll()");
        return getHibernateTemplate().execute((GrailsHibernateTemplate.HibernateCallback<Integer>) session -> {
            JpaQueryBuilder builder = new JpaQueryBuilder(requireFetchJoins(criteria));
            builder.setConversionService(getMappingContext().getConversionService());
            builder.setHibernateCompatible(true);
            GrailsHibernatePersistentEntity targetEntity = (GrailsHibernatePersistentEntity) criteria.getPersistentEntity();
            PersistentProperty lastUpdated = targetEntity.getPropertyByName(GormProperties.LAST_UPDATED);
            if (lastUpdated != null && ((HibernatePersistentEntity) targetEntity).getMapping().getMappedForm().isAutoTimestamp()) {
                if (timestampProvider == null) {
                    timestampProvider = new DefaultTimestampProvider();
                }
                Class<?> type = lastUpdated.getType();
                properties.put(GormProperties.LAST_UPDATED, timestampProvider.createTimestamp(type));
            }

            JpaQueryInfo jpaQueryInfo = builder.buildUpdate(properties);

            var query = createMutationQuery(session, jpaQueryInfo);

            HqlQueryContext ctx = HqlQueryContext.prepare(targetEntity, jpaQueryInfo.getQuery(), null, null, null, new HashMap<>(), false, true);
            MutationHqlQuery hqlQuery = (MutationHqlQuery) HibernateHqlQueryCreator.createHqlQuery((HibernateDatastore) getDatastore(), hibernateTemplate.getSessionFactory(), targetEntity, ctx);
            ApplicationEventPublisher applicationEventPublisher = datastore.getApplicationEventPublisher();
            applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, hqlQuery));
            int result = query.executeUpdate();
            applicationEventPublisher.publishEvent(
                    new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result)));
            return result;
        });
    }

    @Override
    @SuppressWarnings({"PMD.DataflowAnomalyAnalysis"})
    public List retrieveAll(final Class type, final Iterable keys) {
        final GrailsHibernatePersistentEntity persistentEntity = (GrailsHibernatePersistentEntity) getMappingContext().getPersistentEntity(type.getName());
        final String entityName = persistentEntity.getName();
        final String idName = persistentEntity.getIdentity().getName();
        final String hql = "from " + entityName + " as e where e." + idName + " in (:keys)";
        final Class idType = persistentEntity.getIdentity().getType();
        final ConversionService conversionService = getMappingContext().getConversionService();

        // Convert each requested id to the entity's identifier type, preserving order and
        // duplicates. getAll() must return entities in the supplied id order with a null slot
        // for any id that does not resolve to a row, so order is driven by the request rather
        // than the database.
        final List<Serializable> requestedIds = new ArrayList<>();
        for (Object key : keys) {
            requestedIds.add(convertToIdentifierType(key, idType, conversionService));
        }

        return getHibernateTemplate().execute(session -> {
            // Query only the distinct, non-null ids; a missing id simply yields no row.
            final Set<Serializable> distinctIds = new LinkedHashSet<>();
            for (Serializable requestedId : requestedIds) {
                if (requestedId != null) {
                    distinctIds.add(requestedId);
                }
            }

            // Keyed by the identifier's string form rather than its typed value:
            // convertToIdentifierType falls back to the raw, unconverted key when the
            // ConversionService can't convert it, so a requestedId that Hibernate itself
            // coerced during the query would not equal the typed identifier returned by
            // session.getIdentifier(). Normalizing both sides to String avoids that mismatch.
            final Map<String, Object> entitiesById = new HashMap<>();
            if (!distinctIds.isEmpty()) {
                HqlQueryContext queryContext = HqlQueryContext.prepare(
                    persistentEntity,
                    hql,
                    Map.of("keys", distinctIds),
                    null,
                    null,
                    new HashMap<>(),
                    false,
                    false,
                    type
                );

                final List results = HibernateHqlQueryCreator.createHqlQuery(
                    (HibernateDatastore) getDatastore(),
                    getHibernateTemplate().getSessionFactory(),
                    persistentEntity,
                    queryContext
                ).list();
                for (Object entity : results) {
                    entitiesById.put(String.valueOf(session.getIdentifier(entity)), entity);
                }
            }

            // Reassemble in the requested order, leaving a null slot for missing ids.
            final List ordered = new ArrayList<>(requestedIds.size());
            for (Serializable requestedId : requestedIds) {
                ordered.add(requestedId == null ? null : entitiesById.get(String.valueOf(requestedId)));
            }
            return ordered;
        });
    }

    private Serializable convertToIdentifierType(Object key, Class idType, ConversionService conversionService) {
        if (key == null || idType.isInstance(key)) {
            return (Serializable) key;
        }
        if (conversionService != null && conversionService.canConvert(key.getClass(), idType)) {
            return (Serializable) conversionService.convert(key, idType);
        }
        return (Serializable) key;
    }

    @Override
    public Query createQuery(Class type) {
        return createQuery(type, null);
    }

    @Override
    public Query createQuery(Class type, String alias) {
        HibernateQuery query = new HibernateQuery(this, (GrailsHibernatePersistentEntity) getMappingContext().getPersistentEntity(type.getName()));
        if (alias != null) {
            query.getDetachedCriteria().setAlias(alias);
        }
        return query;
    }

    public GrailsHibernateTemplate getHibernateTemplate() {
        return (GrailsHibernateTemplate) getNativeInterface();
    }

    /**
     * Returns the flush mode of the Hibernate session bound to the current thread, or the default flush mode of
     * the datastore when no session is bound. {@link FlushMode#MANUAL} is returned as {@link FlushModeType#COMMIT}
     * and {@link FlushMode#ALWAYS} as {@link FlushModeType#AUTO}.
     */
    @Override
    public FlushModeType getFlushMode() {
        Session session = getCurrentNativeSession();
        if (session != null) {
            return session.getFlushMode();
        }
        FlushMode defaultFlushMode = ((HibernateDatastore) getDatastore()).getDefaultFlushMode();
        return defaultFlushMode == FlushMode.COMMIT || defaultFlushMode == FlushMode.MANUAL ?
                FlushModeType.COMMIT : FlushModeType.AUTO;
    }

    /**
     * Sets the flush mode of the Hibernate session bound to the current thread. Other sessions and the default
     * flush mode of the datastore are not changed.
     *
     * @throws IllegalStateException if no Hibernate session is bound to the current thread
     */
    @Override
    public void setFlushMode(FlushModeType flushMode) {
        Session session = getCurrentNativeSession();
        if (session == null) {
            throw new IllegalStateException("No Hibernate session is bound to the current thread");
        }
        session.setFlushMode(flushMode);
    }

    private Session getCurrentNativeSession() {
        try {
            return hibernateTemplate.getSessionFactory().getCurrentSession();
        } catch (HibernateException e) {
            return null;
        }
    }

    protected <D> HibernateGormStaticApi<D> getStaticApi(Class<D> type) {
        return new HibernateGormStaticApi<>(
            type,
            (HibernateDatastore) getDatastore(),
            Collections.emptyList(),
            Thread.currentThread().getContextClassLoader(),
            ((HibernateDatastore) getDatastore()).getTransactionManager(),
            null
        );
    }
}
