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
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.persistence.FlushModeType;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.JoinType;

import org.hibernate.FlushMode;
import org.hibernate.HibernateException;
import org.hibernate.LockMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.MariaDBDialect;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.query.MutationQuery;
import org.hibernate.type.CollectionType;
import org.hibernate.type.OneToOneType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.convert.ConversionService;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria;
import org.grails.datastore.gorm.timestamp.DefaultTimestampProvider;
import org.grails.datastore.mapping.core.AbstractAttributeStoringSession;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.engine.Persister;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.config.GormProperties;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.proxy.ProxyHandler;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.QueryAliasAwareSession;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion;
import org.grails.datastore.mapping.query.event.PostQueryEvent;
import org.grails.datastore.mapping.query.event.PreQueryEvent;
import org.grails.datastore.mapping.query.jpa.JpaQueryBuilder;
import org.grails.datastore.mapping.query.jpa.JpaQueryInfo;
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher;
import org.grails.datastore.mapping.transactions.Transaction;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty;
import org.grails.orm.hibernate.proxy.HibernateProxyHandler;
import org.grails.orm.hibernate.query.HibernateHqlQueryCreator;
import org.grails.orm.hibernate.query.HibernateQuery;
import org.grails.orm.hibernate.query.HqlQueryContext;
import org.grails.orm.hibernate.query.MutationHqlQuery;

/**
 * Session implementation that wraps a Hibernate {@link org.hibernate.Session}.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings({"rawtypes", "PMD.DataflowAnomalyAnalysis", "PMD.AvoidDuplicateLiterals"})
public class HibernateSession extends AbstractAttributeStoringSession implements QueryAliasAwareSession {

    private static final Logger LOG = LoggerFactory.getLogger(HibernateSession.class);

    /**
     * The number of identifiers that a delete by identifiers deletes with one statement, below the number of
     * parameters that databases allow in a list.
     */
    private static final int IDENTIFIER_BATCH_SIZE = 500;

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
            if (comparesWithInstances(criteria.getPersistentEntity(), criteria.getCriteria())) {
                return modifyByIdentifiers(session, criteria, null, true);
            }
            JpaQueryBuilder builder = new JpaQueryBuilder(criteria);
            builder.setConversionService(getMappingContext().getConversionService());
            builder.setHibernateCompatible(true);
            JpaQueryInfo built = builder.buildDelete();
            boolean ordersBySubquery = selectsForOrderedSubquery(criteria.getPersistentEntity(), criteria.getCriteria());
            if (ordersBySubquery || hasRequestedSubqueryJoin(criteria.getCriteria()) || joinsSiblingTable(criteria)) {
                return modifyByIdentifiers(session, criteria, null, !ordersBySubquery);
            }
            JpaQueryInfo jpaQueryInfo = new JpaQueryInfo(applyRequestedJoins(built.getQuery(), criteria), built.getParameters());
            if (!jpaQueryInfo.getQuery().equals(built.getQuery()) && restrictsThroughJoinTable(criteria)) {
                return modifyByIdentifiers(session, criteria, null, true);
            }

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
     * {@code AbstractDetachedCriteria.defaultMax} and {@code defaultOffset}, read by reflection because this patch
     * line adds no public accessor for them. From 8.1.x on, the criteria has getters for them.
     */
    private static final Field DEFAULT_MAX = criteriaField("defaultMax");
    private static final Field DEFAULT_OFFSET = criteriaField("defaultOffset");

    private static Field criteriaField(String name) {
        try {
            Field field = AbstractDetachedCriteria.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        }
        catch (NoSuchFieldException e) {
            throw new IllegalStateException("AbstractDetachedCriteria has no field " + name, e);
        }
    }

    private static Integer criteriaValue(Field field, AbstractDetachedCriteria<?> criteria) {
        try {
            return (Integer) field.get(criteria);
        }
        catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read " + field.getName() + " of " + criteria.getClass().getName(), e);
        }
    }

    /**
     * A bulk {@code delete} or {@code update} statement has no {@code LIMIT} or {@code OFFSET}, so a
     * criteria that carries {@code max} or an {@code offset} would write to every matching row. Refuse it. An
     * {@code offset} of 0 skips no rows, so it is no page: the query lists the rows that the write changes, and it is
     * accepted. Any other {@code offset}, negative ones included, is refused, as is {@code max}.
     */
    private static void rejectPagination(QueryableCriteria<?> criteria, String operation) {
        if (!(criteria instanceof AbstractDetachedCriteria)) {
            return;
        }
        Integer max = criteriaValue(DEFAULT_MAX, (AbstractDetachedCriteria<?>) criteria);
        Integer offset = criteriaValue(DEFAULT_OFFSET, (AbstractDetachedCriteria<?>) criteria);
        // an offset of 0 skips no rows: the query lists the rows that a bulk write changes, so it is not a page
        boolean skipsRows = offset != null && offset != 0;
        if (max == null && !skipsRows) {
            return;
        }
        StringBuilder unsupported = new StringBuilder();
        if (max != null) {
            unsupported.append("max(").append(max).append(')');
        }
        if (skipsRows) {
            if (!unsupported.isEmpty()) {
                unsupported.append(", ");
            }
            unsupported.append("offset(").append(offset).append(')');
        }
        throw new InvalidDataAccessResourceUsageException(operation + " cannot limit the rows it writes to, " +
                "so it does not support " + unsupported + "; remove it or select the ids first");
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
     * Whether a join type that the criteria request is applied through a collection of the queried class that has
     * a join table, also further along the path, where it reaches the queried class again, as through the parent of
     * an instance. Hibernate deletes the rows of the join tables of the instances before it deletes the instances,
     * with the same restriction, which then no longer finds the instances: see
     * {@link #modifyByIdentifiers(Session, QueryableCriteria, Map)}.
     */
    private boolean restrictsThroughJoinTable(QueryableCriteria criteria) {
        if (!(criteria instanceof AbstractDetachedCriteria<?> detachedCriteria)) {
            return false;
        }
        SessionFactoryImplementor factory = (SessionFactoryImplementor) hibernateTemplate.getSessionFactory();
        for (Map.Entry<String, JoinType> requestedJoin : detachedCriteria.getJoinTypes().entrySet()) {
            if (requestedJoin.getValue() == null || requestedJoin.getValue() == JoinType.LEFT) {
                continue;
            }
            String path = requestedJoin.getKey();
            if (buildRequestedJoinRestriction(criteria.getPersistentEntity(), path, 0) == null) {
                // a path that names something else than associations restricts nothing
                continue;
            }
            // each association of the path that belongs to the queried class, whose join tables Hibernate clears
            PersistentEntity owner = criteria.getPersistentEntity();
            for (String association : path.split("\\.")) {
                PersistentProperty<?> property = owner == null ? null : owner.getPropertyByName(association);
                if (property == null) {
                    break;
                }
                if (isClassOrSubclass(owner, criteria.getPersistentEntity())) {
                    if (property instanceof Basic) {
                        return true;
                    }
                    EntityPersister persister = factory.getMappingMetamodel().getEntityDescriptor(owner.getName());
                    if (property instanceof ToMany && persister.getPropertyType(association) instanceof CollectionType collectionType &&
                            factory.getMappingMetamodel().getCollectionDescriptor(collectionType.getRole()).isManyToMany()) {
                        return true;
                    }
                }
                owner = property instanceof Association<?> next ? next.getAssociatedEntity() : null;
            }
        }
        return false;
    }

    /**
     * Deletes the instances that a delete query restricts to by their identifiers. The identifiers are selected
     * first, with the restriction of the delete, so that the restriction is evaluated before Hibernate deletes
     * the rows of the join tables of the instances.
     */
    private int modifyByIdentifiers(Session session, QueryableCriteria source, Map<String, Object> properties,
            boolean comparedAsStatement) {
        PersistentEntity entity = source.getPersistentEntity();
        if (entity.getIdentity() == null) {
            throw new UnsupportedOperationException("Cannot apply the requested join type to an update or a delete of [" +
                    entity.getName() + "]: the instances are updated or deleted by their identifiers, and a composite identifier is not supported there");
        }
        HibernateQuery selection = new HibernateQuery(this, (GrailsHibernatePersistentEntity) entity);
        for (Object criterion : source.getCriteria()) {
            selection.add((Query.Criterion) criterion);
        }
        if (source instanceof AbstractDetachedCriteria<?> detached) {
            detached.getJoinTypes().forEach(selection::join);
        }
        // the mapped identifier, which the update or the delete restricts to below, also where the entity has another
        // property named id
        selection.projections().property(entity.getIdentity().getName());
        // as the statement of the update or the delete compares, also in the subqueries of the criteria, unless the
        // statement cannot compare as the query does at all
        selection.setComparedAsStatement(comparedAsStatement);
        ApplicationEventPublisher applicationEventPublisher = datastore.getApplicationEventPublisher();
        // announced as any query is, which enables the filter of a multi-tenant entity for the selection. The
        // instances to write are those that the database selected: a listener is handed a copy of the identifiers,
        // and what it makes of the result does not change them
        applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, selection));
        // a right join lists a null for a row without an instance, which has nothing to update or delete
        List<?> identifiers = ((List<?>) selection.list(session)).stream().filter(Objects::nonNull).toList();
        applicationEventPublisher.publishEvent(new PostQueryEvent(datastore, selection, new ArrayList<>(identifiers)));
        int changed = 0;
        for (int from = 0; from < identifiers.size(); from += IDENTIFIER_BATCH_SIZE) {
            List<?> batch = identifiers.subList(from, Math.min(from + IDENTIFIER_BATCH_SIZE, identifiers.size()));
            JpaQueryBuilder builder = new JpaQueryBuilder(entity, Collections.singletonList(new Query.In(entity.getIdentity().getName(), batch)));
            builder.setConversionService(getMappingContext().getConversionService());
            builder.setHibernateCompatible(true);
            JpaQueryInfo info = properties == null ? builder.buildDelete() : builder.buildUpdate(properties);
            MutationQuery query = createMutationQuery(session, info);
            HqlQueryContext ctx = HqlQueryContext.prepare(entity, info.getQuery(), null, null, null, new HashMap<>(), false, true);
            MutationHqlQuery hqlQuery = (MutationHqlQuery) HibernateHqlQueryCreator.createHqlQuery((HibernateDatastore) getDatastore(), hibernateTemplate.getSessionFactory(), entity, ctx);
            applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, hqlQuery));
            int result = query.executeUpdate();
            applicationEventPublisher.publishEvent(new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result)));
            changed += result;
        }
        return changed;
    }

    /**
     * Whether the criteria compare an association with the instances of a subquery of the entity that the association
     * targets, by {@code eq} or {@code ne} without a projection. The update and delete statements cannot express that,
     * so the instances are selected first, as a query of the criteria selects them.
     */
    private boolean comparesWithInstances(PersistentEntity entity, List<Query.Criterion> criteria) {
        for (Query.Criterion criterion : criteria) {
            if (criterion instanceof Query.Junction junction && comparesWithInstances(entity, junction.getCriteria())) {
                return true;
            }
            if ((criterion instanceof Query.Equals || criterion instanceof Query.NotEquals) &&
                    ((Query.PropertyCriterion) criterion).getValue() instanceof QueryableCriteria<?> subquery &&
                    subquery.getProjections().isEmpty() &&
                    entity.getPropertyByName(((Query.PropertyCriterion) criterion).getProperty()) instanceof Association<?> association &&
                    association.getAssociatedEntity() != null &&
                    sameHierarchy(association.getAssociatedEntity().getJavaClass(), subquery.getPersistentEntity().getJavaClass())) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameHierarchy(Class<?> target, Class<?> selected) {
        return target.isAssignableFrom(selected) || selected.isAssignableFrom(target);
    }

    /**
     * Whether an update or a delete selects the instances first because a property is compared by order with the results
     * of a subquery, which the statement cannot express: it binds the criteria object. It does so only where a query can
     * run every comparison of the criteria. Elsewhere the statement is run as it always was, which is logged.
     */
    private static boolean selectsForOrderedSubquery(PersistentEntity entity, List<Query.Criterion> criteria) {
        SubqueryComparisons found = new SubqueryComparisons();
        found.scan(entity, criteria);
        boolean selects = found.ordered && !found.unreadable && entity.getIdentity() != null;
        if (found.asText || found.ordered && !selects) {
            LOG.warn("An updateAll or deleteAll of [{}] compares a property by order with a subquery, and its statement " +
                    "compares with the criteria object and not with the results, so it can write other instances than " +
                    "list() returns, also all of them", entity.getName());
        }
        return selects;
    }

    private static final class SubqueryComparisons {

        private boolean ordered;
        private boolean asText;
        private boolean unreadable;

        private void scan(PersistentEntity entity, List<Query.Criterion> criteria) {
            for (Query.Criterion criterion : criteria) {
                if (criterion instanceof Query.Junction junction) {
                    scan(entity, junction.getCriteria());
                    continue;
                }
                unreadable |= rejectsNull(criterion);
                Object value = criterion instanceof Query.PropertyCriterion property ? property.getValue() : null;
                if (value instanceof QueryableCriteria<?> subquery) {
                    compared(entity, (Query.PropertyCriterion) criterion, subquery);
                }
                QueryableCriteria<?> nested = value instanceof QueryableCriteria<?> subquery ? subquery :
                        criterion instanceof Query.Exists exists ? exists.getSubquery() :
                        criterion instanceof Query.NotExists notExists ? notExists.getSubquery() :
                        criterion instanceof Query.NotIn notIn ? notIn.getSubquery() :
                        criterion instanceof Query.SubqueryCriterion all ? all.getValue() : null;
                if (nested != null) {
                    scan(nested.getPersistentEntity(), nested.getCriteria());
                }
            }
        }

        /**
         * Whether a query rejects the criterion for its {@code null}, which the statement binds.
         */
        private static boolean rejectsNull(Query.Criterion criterion) {
            if (criterion instanceof Query.Between between) {
                return between.getFrom() == null || between.getTo() == null;
            }
            return (criterion instanceof Query.Equals || criterion instanceof Query.GreaterThan ||
                    criterion instanceof Query.GreaterThanEquals || criterion instanceof Query.LessThan ||
                    criterion instanceof Query.LessThanEquals) && ((Query.PropertyCriterion) criterion).getValue() == null;
        }

        private void compared(PersistentEntity entity, Query.PropertyCriterion criterion, QueryableCriteria<?> subquery) {
            PersistentProperty<?> property = propertyAt(entity, criterion.getProperty());
            if (property instanceof Association) {
                return;
            }
            boolean byOrder = criterion instanceof Query.GreaterThan || criterion instanceof Query.GreaterThanEquals ||
                    criterion instanceof Query.LessThan || criterion instanceof Query.LessThanEquals;
            boolean noValue = subquery.getProjections().isEmpty() || property != null &&
                    property.getType() == String.class && HibernateQuery.selectsNoText(subquery);
            if (byOrder) {
                ordered |= !noValue;
                asText |= noValue;
            }
            else {
                unreadable |= noValue;
            }
        }

        private static PersistentProperty<?> propertyAt(PersistentEntity entity, String path) {
            PersistentEntity owner = entity;
            PersistentProperty<?> property = null;
            for (String name : path.split("\\.")) {
                property = owner == null ? null : owner.getPropertyByName(name);
                owner = property instanceof Association<?> association ? association.getAssociatedEntity() : null;
            }
            return property;
        }
    }

    private boolean hasRequestedSubqueryJoin(List<Query.Criterion> criteria) {
        for (Query.Criterion criterion : criteria) {
            if (criterion instanceof Query.Junction junction && hasRequestedSubqueryJoin(junction.getCriteria())) {
                return true;
            }
            QueryableCriteria<?> subquery = null;
            if (criterion instanceof Query.In in) {
                subquery = in.getSubquery();
            }
            else if (criterion instanceof Query.NotIn notIn) {
                subquery = notIn.getSubquery();
            }
            else if (criterion instanceof Query.Exists exists) {
                subquery = exists.getSubquery();
            }
            else if (criterion instanceof Query.NotExists notExists) {
                subquery = notExists.getSubquery();
            }
            else if (criterion instanceof Query.PropertyCriterion property && property.getValue() instanceof QueryableCriteria<?> value) {
                subquery = value;
            }
            else if (criterion instanceof FunctionCallingCriterion function &&
                    function.getPropertyCriterion().getValue() instanceof QueryableCriteria<?> value) {
                subquery = value;
            }
            if (subquery != null) {
                if (subquery instanceof AbstractDetachedCriteria<?> detached && detached.getJoinTypes().entrySet().stream().anyMatch(requestedJoin ->
                        requestedJoin.getValue() != null && requestedJoin.getValue() != JoinType.LEFT &&
                        namesAssociations(detached.getPersistentEntity(), requestedJoin.getKey()))) {
                    return true;
                }
                if (hasRequestedSubqueryJoin(subquery.getCriteria())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a path consists of associations, as a path must for a join type that criteria request for it to
     * be applied: the query of a subquery leaves any other path alone, as
     * {@link #buildRequestedJoinRestriction(PersistentEntity, String, int)} does for an update or a delete.
     */
    private static boolean namesAssociations(PersistentEntity entity, String associationPath) {
        // a path that ends with a dot has an empty last name, which names no association
        String[] tokens = associationPath.split("\\.", -1);
        PersistentEntity currentEntity = entity;
        for (int i = 0; i < tokens.length; i++) {
            PersistentProperty<?> property = currentEntity != null ? currentEntity.getPropertyByName(tokens[i]) : null;
            if (!(property instanceof Association<?> association) || property instanceof Embedded || (property instanceof Basic && i != tokens.length - 1)) {
                return false;
            }
            if (property instanceof ToMany && property instanceof HibernatePersistentProperty mapped &&
                    !HibernateToManyProperty.isBoundAsCollection(mapped)) {
                // a collection that is mapped to a column of its owner, as a serializable one is, has nothing to join
                return false;
            }
            currentEntity = association.getAssociatedEntity();
        }
        return true;
    }

    /**
     * Restricts an update or a delete to the instances that the criteria return when they are listed. A join type
     * other than a left join that the criteria request for an association leaves out the instances for which the
     * join returns no row. An update and a delete cannot join, so each such join is applied as a restriction, see
     * {@link #buildRequestedJoinRestriction(PersistentEntity, String, int)}.
     *
     * @param query The update or delete query of the criteria
     * @param criteria The criteria
     * @return The query with the restrictions
     */
    private String applyRequestedJoins(String query, QueryableCriteria criteria) {
        if (!(criteria instanceof AbstractDetachedCriteria<?> detachedCriteria)) {
            return query;
        }
        StringBuilder restricted = new StringBuilder(query);
        boolean hasWhereClause = !criteria.getCriteria().isEmpty();
        int index = 0;
        for (Map.Entry<String, JoinType> requestedJoin : detachedCriteria.getJoinTypes().entrySet()) {
            if (requestedJoin.getValue() == null || requestedJoin.getValue() == JoinType.LEFT) {
                continue;
            }
            String restriction = buildRequestedJoinRestriction(criteria.getPersistentEntity(), requestedJoin.getKey(), index);
            if (restriction != null) {
                restricted.append(hasWhereClause ? JpaQueryBuilder.LOGICAL_AND : " WHERE ").append(restriction);
                hasWhereClause = true;
                index++;
            }
        }
        return restricted.toString();
    }

    /**
     * Returns the restriction to the instances of an entity for which an inner join of an association path returns
     * a row, or null when the path does not consist of associations. The restriction is a subquery that selects
     * from the entity of the first association and joins the rest of the path, so that the filters that are enabled
     * for the session apply to every entity on the path, as they do to a join. The subquery is matched with the
     * instance through the association, by the side of it that has the foreign key: a one-to-one whose foreign key
     * the other entity has, such as a {@code hasOne}, is matched through the property of the other entity that
     * refers back. A collection of a basic type has no entity of its own, so a path that starts with one selects
     * from the entity itself. A path through an embedded component is left alone, as with Hibernate 5.
     * <p>
     * MySQL does not allow an update or a delete to select from the table that it modifies. A path that leads back
     * to the class of the entity cannot be applied there, and is rejected instead of being left to fail in the
     * database.
     *
     * @throws UnsupportedOperationException if the join cannot be applied to an update or a delete
     */
    private String buildRequestedJoinRestriction(PersistentEntity entity, String associationPath, int index) {
        String rootAlias = entity.getDecapitalizedName();
        // a path that ends with a dot has an empty last name, which names no association
        String[] tokens = associationPath.split("\\.", -1);
        int last = tokens.length - 1;
        SessionFactoryImplementor factory = (SessionFactoryImplementor) hibernateTemplate.getSessionFactory();
        EntityPersister persister = factory.getMappingMetamodel().getEntityDescriptor(entity.getName());
        StringBuilder from = new StringBuilder();
        String correlation = null;
        String alias = null;
        boolean selectsFromModifiedTable = false;
        PersistentEntity currentEntity = entity;
        for (int i = 0; i < tokens.length; i++) {
            PersistentProperty<?> property = currentEntity != null ? currentEntity.getPropertyByName(tokens[i]) : null;
            if (!(property instanceof Association<?> association) || property instanceof Embedded || (property instanceof Basic && i != last)) {
                return null;
            }
            if (property instanceof ToMany && property instanceof HibernatePersistentProperty mapped &&
                    !HibernateToManyProperty.isBoundAsCollection(mapped)) {
                // a collection that is mapped to a column of its owner, as a serializable one is, has nothing to join
                return null;
            }
            PersistentEntity associatedEntity = association.getAssociatedEntity();
            if (associatedEntity == null && !(association instanceof Basic)) {
                return null;
            }
            String attributePath = tokens[i];
            // from the alias of the instance, as with Hibernate 5, so that no alias of the subquery is that alias
            String joinAlias = rootAlias + "_join" + index + '_' + i;
            if (alias != null) {
                from.append(" INNER JOIN ").append(alias).append('.').append(attributePath).append(' ').append(joinAlias);
            }
            else if (association instanceof Basic) {
                String ownerAlias = rootAlias + "_join" + index + "_owner";
                from.append(entity.getName()).append(' ').append(ownerAlias)
                        .append(" INNER JOIN ").append(ownerAlias).append('.').append(attributePath).append(' ').append(joinAlias);
                correlation = ownerAlias + " = " + rootAlias;
                selectsFromModifiedTable = true;
            }
            else {
                from.append(associatedEntity.getName()).append(' ').append(joinAlias);
                String referencedProperty = persister.getPropertyType(attributePath) instanceof OneToOneType oneToOne ?
                        oneToOne.getRHSUniqueKeyPropertyName() : null;
                if (association instanceof ToMany) {
                    correlation = joinAlias + " MEMBER OF " + rootAlias + '.' + attributePath;
                }
                else if (referencedProperty != null) {
                    correlation = joinAlias + '.' + referencedProperty + " = " + rootAlias;
                }
                else {
                    correlation = joinAlias + " = " + rootAlias + '.' + attributePath;
                }
            }
            if (associatedEntity != null) {
                // a class, its superclasses and its subclasses read the tables that a write to the class modifies; a
                // sibling class reads them only where the classes of the hierarchy share a table, and an update or a
                // delete then selects the identifiers first, see joinsSiblingTable
                selectsFromModifiedTable |= associatedEntity.getRootEntity().equals(entity.getRootEntity()) &&
                        isClassOrSubclass(entity, associatedEntity);
            }
            alias = joinAlias;
            currentEntity = associatedEntity;
        }
        if (selectsFromModifiedTable && !canSelectFromModifiedTable(factory)) {
            throw new UnsupportedOperationException("The join type requested for [" + associationPath + "] of [" + entity.getName() +
                    "] cannot be applied to an update or a delete on this database, which does not allow them to select from the table that they modify. " +
                    "Do not request the join type for the update or the delete, and restrict the query with criteria instead.");
        }
        return "EXISTS (SELECT 1 FROM " + from + " WHERE " + correlation + ")";
    }

    /**
     * Whether one class is the other, or a superclass or a subclass of it.
     */
    private static boolean isClassOrSubclass(PersistentEntity entity, PersistentEntity other) {
        return other.getJavaClass().isAssignableFrom(entity.getJavaClass()) || entity.getJavaClass().isAssignableFrom(other.getJavaClass());
    }

    /**
     * Whether a join type that the criteria request reaches a class of the hierarchy of the queried class that is
     * neither the class nor one of its superclasses or subclasses, where the classes of the hierarchy share a table,
     * on a database that does not allow an update or a delete to select from the table that it modifies. The update
     * or the delete then selects the identifiers of the instances with the join, and writes the instances with those
     * identifiers, as with Hibernate 5: see {@link #modifyByIdentifiers(Session, QueryableCriteria, Map)}.
     *
     * @throws UnsupportedOperationException if another requested join cannot be applied to an update or a delete
     */
    private boolean joinsSiblingTable(QueryableCriteria criteria) {
        if (!(criteria instanceof AbstractDetachedCriteria<?> detachedCriteria)) {
            return false;
        }
        SessionFactoryImplementor factory = (SessionFactoryImplementor) hibernateTemplate.getSessionFactory();
        PersistentEntity entity = criteria.getPersistentEntity();
        if (canSelectFromModifiedTable(factory) ||
                factory.getMappingMetamodel().getEntityDescriptor(entity.getName()) instanceof UnionSubclassEntityPersister) {
            // the database allows it, or each concrete class has a table of its own
            return false;
        }
        boolean joinsSibling = false;
        for (Map.Entry<String, JoinType> requestedJoin : detachedCriteria.getJoinTypes().entrySet()) {
            if (requestedJoin.getValue() == null || requestedJoin.getValue() == JoinType.LEFT ||
                    // a path that names something else than associations restricts nothing, and one that cannot be
                    // applied is rejected
                    buildRequestedJoinRestriction(entity, requestedJoin.getKey(), 0) == null) {
                continue;
            }
            PersistentEntity current = entity;
            for (String token : requestedJoin.getKey().split("\\.")) {
                PersistentEntity associated = ((Association<?>) current.getPropertyByName(token)).getAssociatedEntity();
                joinsSibling |= associated != null && associated.getRootEntity().equals(entity.getRootEntity()) &&
                        !isClassOrSubclass(entity, associated);
                current = associated;
            }
        }
        return joinsSibling;
    }

    /**
     * Whether an update or a delete can select, in a subquery, from the table that it modifies. MySQL does not
     * allow it, and neither does MariaDB before version 10.3.
     */
    private static boolean canSelectFromModifiedTable(SessionFactoryImplementor factory) {
        Dialect dialect = factory.getJdbcServices().getDialect();
        return !(dialect instanceof MySQLDialect) ||
                dialect instanceof MariaDBDialect && dialect.getVersion().isSameOrAfter(10, 3);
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
            JpaQueryBuilder builder = new JpaQueryBuilder(criteria);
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

            if (comparesWithInstances(targetEntity, criteria.getCriteria())) {
                return modifyByIdentifiers(session, criteria, properties, true);
            }
            JpaQueryInfo built = builder.buildUpdate(properties);
            boolean ordersBySubquery = selectsForOrderedSubquery(targetEntity, criteria.getCriteria());
            if (ordersBySubquery || hasRequestedSubqueryJoin(criteria.getCriteria()) || joinsSiblingTable(criteria)) {
                return modifyByIdentifiers(session, criteria, properties, !ordersBySubquery);
            }
            JpaQueryInfo jpaQueryInfo = new JpaQueryInfo(applyRequestedJoins(built.getQuery(), criteria), built.getParameters());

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
