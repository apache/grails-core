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

import java.lang.reflect.Field

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import jakarta.persistence.FlushModeType
import jakarta.persistence.LockModeType
import jakarta.persistence.criteria.JoinType
import org.hibernate.FlushMode
import org.hibernate.HibernateException
import org.hibernate.LockMode
import org.hibernate.Session
import org.hibernate.SessionFactory
import org.hibernate.dialect.Dialect
import org.hibernate.dialect.MariaDBDialect
import org.hibernate.dialect.MySQLDialect
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.persister.entity.EntityPersister
import org.hibernate.persister.entity.UnionSubclassEntityPersister
import org.hibernate.proxy.HibernateProxy
import org.hibernate.query.MutationQuery
import org.hibernate.type.CollectionType
import org.hibernate.type.OneToOneType

import org.springframework.context.ApplicationEventPublisher
import org.springframework.core.convert.ConversionService
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager

import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria
import org.grails.datastore.gorm.timestamp.DefaultTimestampProvider
import org.grails.datastore.mapping.core.AbstractAttributeStoringSession
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.engine.Persister
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.config.GormProperties
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.model.types.ToMany
import org.grails.datastore.mapping.proxy.ProxyHandler
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.QueryAliasAwareSession
import org.grails.datastore.mapping.query.api.QueryableCriteria
import org.grails.datastore.mapping.query.event.PostQueryEvent
import org.grails.datastore.mapping.query.event.PreQueryEvent
import org.grails.datastore.mapping.query.jpa.JpaQueryBuilder
import org.grails.datastore.mapping.query.jpa.JpaQueryInfo
import org.grails.datastore.mapping.reflect.ClassPropertyFetcher
import org.grails.datastore.mapping.transactions.Transaction
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentEntity
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty
import org.grails.orm.hibernate.proxy.HibernateProxyHandler
import org.grails.orm.hibernate.query.HibernateHqlQueryCreator
import org.grails.orm.hibernate.query.HibernateQuery
import org.grails.orm.hibernate.query.HqlQueryContext
import org.grails.orm.hibernate.query.MutationHqlQuery

/**
 * Session implementation that wraps a Hibernate {@link org.hibernate.Session}.
 *
 * @since 1.0
 */
@CompileStatic
@SuppressWarnings('rawtypes')
class HibernateSession extends AbstractAttributeStoringSession implements QueryAliasAwareSession {

    /**
     * The number of identifiers that a delete by identifiers deletes with one statement, below the number of
     * parameters that databases allow in a list.
     */
    private static final int IDENTIFIER_BATCH_SIZE = 500

    /** The datastore. */
    protected HibernateDatastore datastore

    /** The connected. */
    protected boolean connected = true

    /** The hibernate template. */
    protected IHibernateTemplate hibernateTemplate

    @PackageScope ProxyHandler proxyHandler = new HibernateProxyHandler()
    @PackageScope DefaultTimestampProvider timestampProvider

    HibernateSession(HibernateDatastore hibernateDatastore, SessionFactory sessionFactory) {
        datastore = hibernateDatastore
        hibernateTemplate = (IHibernateTemplate) hibernateDatastore.hibernateTemplate
    }

    @Override
    boolean isSchemaless() {
        return false
    }

    @Override
    Serializable insert(Object o) {
        return persist(o)
    }

    @Override
    boolean isConnected() {
        return connected
    }

    @Override
    void disconnect() {
        connected = false // don't actually do any disconnection here. This will be handled by OSVI
    }

    @Override
    Transaction beginTransaction() {
        throw new UnsupportedOperationException('Use HibernatePlatformTransactionManager instead')
    }

    @Override
    Transaction beginTransaction(TransactionDefinition definition) {
        throw new UnsupportedOperationException('Use HibernatePlatformTransactionManager instead')
    }

    @Override
    MappingContext getMappingContext() {
        return getDatastore().mappingContext
    }

    @Override
    Serializable persist(Object o) {
        hibernateTemplate.persist(o)
        try {
            MappingContext ctx = getDatastore().mappingContext
            GrailsHibernatePersistentEntity pe = (GrailsHibernatePersistentEntity) ctx.getPersistentEntity(o.class.name)
            if (pe != null) {
                return ctx.getEntityReflector(pe).getIdentifier(o)
            }
        } catch (Exception ignored) {
            // ignore and return null when identifier cannot be obtained
        }
        return null
    }

    @Override
    Object merge(Object o) {
        return hibernateTemplate.merge(o)
    }

    @Override
    void refresh(Object o) {
        hibernateTemplate.refresh(o)
    }

    @Override
    void attach(Object o) {
        ((GrailsHibernateTemplate) hibernateTemplate).execute({ Session session ->
            HibernateAttachSupport.attach(o, session)
            return null
        })
    }

    @Override
    void flush() {
        hibernateTemplate.flush()
    }

    @Override
    void clear() {
        hibernateTemplate.clear()
    }

    @Override
    void clear(Object o) {
        hibernateTemplate.evict(o)
    }

    @Override
    boolean contains(Object o) {
        return hibernateTemplate.contains(o)
    }

    @Override
    void lock(Object o) {
        hibernateTemplate.lock(o, LockMode.PESSIMISTIC_WRITE)
    }

    @Override
    void unlock(Object o) {
        // do nothing
    }

    /**
     * @deprecated persist method needs to be changed to void
     * @param objects The Objects
     * @return the result
     */
    @Deprecated
    @Override
    List<Serializable> persist(Iterable objects) {
        List<Serializable> ids = []
        for (Object object : objects) {
            Serializable id = persist(object)
            ids.add(id)
        }
        return ids
    }

    @Override
    <T> T retrieve(Class<T> type, Serializable key) {
        return getHibernateTemplate().execute({ Session session -> session.find(type, key) })
    }

    @Override
    <T> T proxy(Class<T> type, Serializable key) {
        return hibernateTemplate.load(type, key)
    }

    @Override
    <T> T lock(Class<T> type, Serializable key) {
        return getHibernateTemplate().execute({ Session session -> session.find(type, key, LockModeType.PESSIMISTIC_WRITE) })
    }

    @Override
    void delete(Iterable objects) {
        Collection list = getIterableAsCollection(objects)
        hibernateTemplate.deleteAll(list)
    }

    protected Collection<?> getIterableAsCollection(Iterable<?> objects) {
        if (objects instanceof Collection) {
            return (Collection<?>) objects
        }
        List<Object> list = []
        for (Object object : objects) {
            list.add(object)
        }
        return list
    }

    @Override
    void delete(Object obj) {
        hibernateTemplate.remove(obj)
    }

    @Override
    List retrieveAll(Class type, Serializable... keys) {
        return retrieveAll(type, Arrays.asList(keys))
    }

    @Override
    Persister getPersister(Object o) {
        return null
    }

    @Override
    Transaction getTransaction() {
        throw new UnsupportedOperationException('Use HibernatePlatformTransactionManager instead')
    }

    @Override
    boolean hasTransaction() {
        Object resource = TransactionSynchronizationManager.getResource(hibernateTemplate.sessionFactory)
        return resource != null
    }

    @Override
    Datastore getDatastore() {
        return datastore
    }

    @Override
    boolean isDirty(Object o) {
        // not used, Hibernate manages dirty checking itself
        return true
    }

    @Override
    Object getNativeInterface() {
        return hibernateTemplate
    }

    @Override
    void setSynchronizedWithTransaction(boolean synchronizedWithTransaction) {
        // no-op
    }

    @Override
    Serializable getObjectIdentifier(Object instance) {
        if (instance == null) {
            return null
        }
        if (proxyHandler.isProxy(instance)) {
            return (Serializable) ((HibernateProxy) instance).hibernateLazyInitializer.identifier
        }
        Class<?> type = instance.class
        ClassPropertyFetcher cpf = ClassPropertyFetcher.forClass(type)
        GrailsHibernatePersistentEntity persistentEntity = (GrailsHibernatePersistentEntity) mappingContext.getPersistentEntity(type.name)
        if (persistentEntity != null) {
            return (Serializable) cpf.getPropertyValue(
                    instance, persistentEntity.identity.name)
        }
        return null
    }

    /**
     * Deletes all objects matching the given criteria.
     *
     * @param criteria The criteria
     * @return The total number of records deleted
     */
    @Override
    long deleteAll(QueryableCriteria criteria) {
        rejectPagination(criteria, 'deleteAll()')
        return getHibernateTemplate().execute({ Session session ->
            JpaQueryBuilder builder = new JpaQueryBuilder(criteria)
            builder.conversionService = mappingContext.conversionService
            builder.hibernateCompatible = true
            JpaQueryInfo built = builder.buildDelete()
            if (hasRequestedSubqueryJoin(criteria.criteria) || joinsSiblingTable(criteria)) {
                return modifyByIdentifiers(session, criteria, null)
            }
            JpaQueryInfo jpaQueryInfo = new JpaQueryInfo(applyRequestedJoins(built.query, criteria), built.parameters)
            if (jpaQueryInfo.query != built.query && restrictsThroughJoinTable(criteria)) {
                return modifyByIdentifiers(session, criteria, null)
            }

            MutationQuery query = createMutationQuery(session, jpaQueryInfo)

            HqlQueryContext ctx = HqlQueryContext.prepare(criteria.persistentEntity, jpaQueryInfo.query, null, null, null, new HashMap<>(), false, true)
            MutationHqlQuery hqlQuery = (MutationHqlQuery) HibernateHqlQueryCreator.createHqlQuery((HibernateDatastore) getDatastore(), hibernateTemplate.sessionFactory, criteria.persistentEntity, ctx)
            ApplicationEventPublisher applicationEventPublisher = datastore.applicationEventPublisher
            applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, hqlQuery))
            int result = query.executeUpdate()
            applicationEventPublisher.publishEvent(
                    new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result)))
            return result
        } as GrailsHibernateTemplate.HibernateCallback<Integer>)
    }

    /**
     * {@code AbstractDetachedCriteria.defaultMax} and {@code defaultOffset}, read by reflection because this patch
     * line adds no public accessor for them. From 8.1.x on, the criteria has getters for them.
     */
    private static final Field DEFAULT_MAX = criteriaField('defaultMax')
    private static final Field DEFAULT_OFFSET = criteriaField('defaultOffset')

    private static Field criteriaField(String name) {
        try {
            Field field = AbstractDetachedCriteria.getDeclaredField(name)
            field.accessible = true
            return field
        }
        catch (NoSuchFieldException e) {
            throw new IllegalStateException('AbstractDetachedCriteria has no field ' + name, e)
        }
    }

    private static Integer criteriaValue(Field field, AbstractDetachedCriteria<?> criteria) {
        try {
            return (Integer) field.get(criteria)
        }
        catch (IllegalAccessException e) {
            throw new IllegalStateException('Cannot read ' + field.name + ' of ' + criteria.getClass().name, e)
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
            return
        }
        Integer max = criteriaValue(DEFAULT_MAX, (AbstractDetachedCriteria<?>) criteria)
        Integer offset = criteriaValue(DEFAULT_OFFSET, (AbstractDetachedCriteria<?>) criteria)
        // an offset of 0 skips no rows: the query lists the rows that a bulk write changes, so it is not a page
        boolean skipsRows = offset != null && offset != 0
        if (max == null && !skipsRows) {
            return
        }
        StringBuilder unsupported = new StringBuilder()
        if (max != null) {
            unsupported.append('max(').append(max).append(')')
        }
        if (skipsRows) {
            if (!unsupported.isEmpty()) {
                unsupported.append(', ')
            }
            unsupported.append('offset(').append(offset).append(')')
        }
        throw new InvalidDataAccessResourceUsageException(operation + ' cannot limit the rows it writes to, ' +
                'so it does not support ' + unsupported + '; remove it or select the ids first')
    }

    private MutationQuery createMutationQuery(Session session, JpaQueryInfo jpaQueryInfo) {
        MutationQuery query = session.createMutationQuery(jpaQueryInfo.query)

        List<?> parameters = jpaQueryInfo.parameters
        if (parameters != null) {
            for (int i = 0; i < parameters.size(); i++) {
                query.setParameter(JpaQueryBuilder.PARAMETER_NAME_PREFIX + (i + 1), parameters.get(i))
            }
        }
        return query
    }

    /**
     * Whether a join type that the criteria request is applied through a collection of the queried class that has
     * a join table, also further along the path, where it reaches the queried class again, as through the parent of
     * an instance. Hibernate deletes the rows of the join tables of the instances before it deletes the instances,
     * with the same restriction, which then no longer finds the instances: see
     * {@link #modifyByIdentifiers(Session, QueryableCriteria, Map)}.
     */
    private boolean restrictsThroughJoinTable(QueryableCriteria criteria) {
        if (!(criteria instanceof AbstractDetachedCriteria)) {
            return false
        }
        AbstractDetachedCriteria<?> detachedCriteria = (AbstractDetachedCriteria<?>) criteria
        SessionFactoryImplementor factory = (SessionFactoryImplementor) hibernateTemplate.sessionFactory
        for (Map.Entry<String, JoinType> requestedJoin : detachedCriteria.joinTypes.entrySet()) {
            if (requestedJoin.value == null || requestedJoin.value == JoinType.LEFT) {
                continue
            }
            String path = requestedJoin.key
            if (buildRequestedJoinRestriction(criteria.persistentEntity, path, 0) == null) {
                // a path that names something else than associations restricts nothing
                continue
            }
            // each association of the path that belongs to the queried class, whose join tables Hibernate clears
            PersistentEntity owner = criteria.persistentEntity
            for (String association : path.split('\\.')) {
                PersistentProperty<?> property = owner == null ? null : owner.getPropertyByName(association)
                if (property == null) {
                    break
                }
                if (isClassOrSubclass(owner, criteria.persistentEntity)) {
                    if (property instanceof Basic) {
                        return true
                    }
                    EntityPersister persister = factory.mappingMetamodel.getEntityDescriptor(owner.name)
                    if (property instanceof ToMany && persister.getPropertyType(association) instanceof CollectionType &&
                            factory.mappingMetamodel.getCollectionDescriptor(
                                    ((CollectionType) persister.getPropertyType(association)).role).isManyToMany()) {
                        return true
                    }
                }
                owner = property instanceof Association ? ((Association<?>) property).associatedEntity : null
            }
        }
        return false
    }

    /**
     * Deletes the instances that a delete query restricts to by their identifiers. The identifiers are selected
     * first, with the restriction of the delete, so that the restriction is evaluated before Hibernate deletes
     * the rows of the join tables of the instances.
     */
    private int modifyByIdentifiers(Session session, QueryableCriteria source, Map<String, Object> properties) {
        PersistentEntity entity = source.persistentEntity
        if (entity.identity == null) {
            throw new UnsupportedOperationException('Cannot apply the requested join type to an update or a delete of [' +
                    entity.name + ']: the instances are updated or deleted by their identifiers, and a composite identifier is not supported there')
        }
        HibernateQuery selection = new HibernateQuery(this, (GrailsHibernatePersistentEntity) entity)
        for (Object criterion : source.criteria) {
            selection.add((Query.Criterion) criterion)
        }
        if (source instanceof AbstractDetachedCriteria) {
            ((AbstractDetachedCriteria<?>) source).joinTypes.each { String path, JoinType joinType -> selection.join(path, joinType) }
        }
        // the mapped identifier, which the update or the delete restricts to below, also where the entity has another
        // property named id
        selection.projections().property(entity.identity.name)
        // as the statement of the update or the delete compares, also in the subqueries of the criteria
        selection.setComparedAsStatement(true)
        ApplicationEventPublisher applicationEventPublisher = datastore.applicationEventPublisher
        // announced as any query is, which enables the filter of a multi-tenant entity for the selection. The
        // instances to write are those that the database selected: a listener is handed a copy of the identifiers,
        // and what it makes of the result does not change them
        applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, selection))
        // a right join lists a null for a row without an instance, which has nothing to update or delete
        List<?> identifiers = ((List<?>) selection.list(session)).findAll { it != null }
        applicationEventPublisher.publishEvent(new PostQueryEvent(datastore, selection, new ArrayList<>(identifiers)))
        int changed = 0
        for (int from = 0; from < identifiers.size(); from += IDENTIFIER_BATCH_SIZE) {
            List<?> batch = identifiers.subList(from, Math.min(from + IDENTIFIER_BATCH_SIZE, identifiers.size()))
            JpaQueryBuilder builder = new JpaQueryBuilder(entity, Collections.<Query.Criterion> singletonList(new Query.In(entity.identity.name, batch)))
            builder.conversionService = mappingContext.conversionService
            builder.hibernateCompatible = true
            JpaQueryInfo info = properties == null ? builder.buildDelete() : builder.buildUpdate(properties)
            MutationQuery query = createMutationQuery(session, info)
            HqlQueryContext ctx = HqlQueryContext.prepare(entity, info.query, null, null, null, new HashMap<>(), false, true)
            MutationHqlQuery hqlQuery = (MutationHqlQuery) HibernateHqlQueryCreator.createHqlQuery((HibernateDatastore) getDatastore(), hibernateTemplate.sessionFactory, entity, ctx)
            applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, hqlQuery))
            int result = query.executeUpdate()
            applicationEventPublisher.publishEvent(new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result)))
            changed += result
        }
        return changed
    }

    private boolean hasRequestedSubqueryJoin(List<Query.Criterion> criteria) {
        for (Query.Criterion criterion : criteria) {
            if (criterion instanceof Query.Junction && hasRequestedSubqueryJoin(((Query.Junction) criterion).criteria)) {
                return true
            }
            QueryableCriteria<?> subquery = null
            if (criterion instanceof Query.In) {
                subquery = ((Query.In) criterion).subquery
            }
            else if (criterion instanceof Query.NotIn) {
                subquery = ((Query.NotIn) criterion).subquery
            }
            else if (criterion instanceof Query.Exists) {
                subquery = ((Query.Exists) criterion).subquery
            }
            else if (criterion instanceof Query.NotExists) {
                subquery = ((Query.NotExists) criterion).subquery
            }
            else if (criterion instanceof Query.PropertyCriterion && ((Query.PropertyCriterion) criterion).value instanceof QueryableCriteria) {
                subquery = (QueryableCriteria<?>) ((Query.PropertyCriterion) criterion).value
            }
            if (subquery != null) {
                if (subquery instanceof AbstractDetachedCriteria) {
                    AbstractDetachedCriteria<?> detached = (AbstractDetachedCriteria<?>) subquery
                    if (detached.joinTypes.entrySet().any { Map.Entry<String, JoinType> requestedJoin ->
                        requestedJoin.value != null && requestedJoin.value != JoinType.LEFT &&
                                namesAssociations(detached.persistentEntity, requestedJoin.key)
                    }) {
                        return true
                    }
                }
                if (hasRequestedSubqueryJoin(subquery.criteria)) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Whether a path consists of associations, as a path must for a join type that criteria request for it to
     * be applied: the query of a subquery leaves any other path alone, as
     * {@link #buildRequestedJoinRestriction(PersistentEntity, String, int)} does for an update or a delete.
     */
    private static boolean namesAssociations(PersistentEntity entity, String associationPath) {
        // a path that ends with a dot has an empty last name, which names no association
        String[] tokens = associationPath.split('\\.', -1)
        PersistentEntity currentEntity = entity
        for (int i = 0; i < tokens.length; i++) {
            PersistentProperty<?> property = currentEntity != null ? currentEntity.getPropertyByName(tokens[i]) : null
            if (!(property instanceof Association) || property instanceof Embedded || (property instanceof Basic && i != tokens.length - 1)) {
                return false
            }
            if (property instanceof ToMany && property instanceof HibernatePersistentProperty &&
                    !HibernateToManyProperty.isBoundAsCollection((HibernatePersistentProperty) property)) {
                // a collection that is mapped to a column of its owner, as a serializable one is, has nothing to join
                return false
            }
            currentEntity = ((Association<?>) property).associatedEntity
        }
        return true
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
        if (!(criteria instanceof AbstractDetachedCriteria)) {
            return query
        }
        AbstractDetachedCriteria<?> detachedCriteria = (AbstractDetachedCriteria<?>) criteria
        StringBuilder restricted = new StringBuilder(query)
        boolean hasWhereClause = !criteria.criteria.isEmpty()
        int index = 0
        for (Map.Entry<String, JoinType> requestedJoin : detachedCriteria.joinTypes.entrySet()) {
            if (requestedJoin.value == null || requestedJoin.value == JoinType.LEFT) {
                continue
            }
            String restriction = buildRequestedJoinRestriction(criteria.persistentEntity, requestedJoin.key, index)
            if (restriction != null) {
                restricted.append(hasWhereClause ? JpaQueryBuilder.LOGICAL_AND : ' WHERE ').append(restriction)
                hasWhereClause = true
                index++
            }
        }
        return restricted.toString()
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
        String rootAlias = entity.decapitalizedName
        // a path that ends with a dot has an empty last name, which names no association
        String[] tokens = associationPath.split('\\.', -1)
        int last = tokens.length - 1
        SessionFactoryImplementor factory = (SessionFactoryImplementor) hibernateTemplate.sessionFactory
        EntityPersister persister = factory.mappingMetamodel.getEntityDescriptor(entity.name)
        StringBuilder from = new StringBuilder()
        String correlation = null
        String alias = null
        boolean selectsFromModifiedTable = false
        PersistentEntity currentEntity = entity
        for (int i = 0; i < tokens.length; i++) {
            PersistentProperty<?> property = currentEntity != null ? currentEntity.getPropertyByName(tokens[i]) : null
            if (!(property instanceof Association) || property instanceof Embedded || (property instanceof Basic && i != last)) {
                return null
            }
            Association<?> association = (Association<?>) property
            if (property instanceof ToMany && property instanceof HibernatePersistentProperty &&
                    !HibernateToManyProperty.isBoundAsCollection((HibernatePersistentProperty) property)) {
                // a collection that is mapped to a column of its owner, as a serializable one is, has nothing to join
                return null
            }
            PersistentEntity associatedEntity = association.associatedEntity
            if (associatedEntity == null && !(association instanceof Basic)) {
                return null
            }
            String attributePath = tokens[i]
            // from the alias of the instance, as with Hibernate 5, so that no alias of the subquery is that alias
            String joinAlias = rootAlias + '_join' + index + '_' + i
            if (alias != null) {
                from.append(' INNER JOIN ').append(alias).append('.').append(attributePath).append(' ').append(joinAlias)
            }
            else if (association instanceof Basic) {
                String ownerAlias = rootAlias + '_join' + index + '_owner'
                from.append(entity.name).append(' ').append(ownerAlias)
                        .append(' INNER JOIN ').append(ownerAlias).append('.').append(attributePath).append(' ').append(joinAlias)
                correlation = ownerAlias + ' = ' + rootAlias
                selectsFromModifiedTable = true
            }
            else {
                from.append(associatedEntity.name).append(' ').append(joinAlias)
                Object propertyType = persister.getPropertyType(attributePath)
                String referencedProperty = propertyType instanceof OneToOneType ?
                        ((OneToOneType) propertyType).getRHSUniqueKeyPropertyName() : null
                if (association instanceof ToMany) {
                    correlation = joinAlias + ' MEMBER OF ' + rootAlias + '.' + attributePath
                }
                else if (referencedProperty != null) {
                    correlation = joinAlias + '.' + referencedProperty + ' = ' + rootAlias
                }
                else {
                    correlation = joinAlias + ' = ' + rootAlias + '.' + attributePath
                }
            }
            if (associatedEntity != null) {
                // a class, its superclasses and its subclasses read the tables that a write to the class modifies; a
                // sibling class reads them only where the classes of the hierarchy share a table, and an update or a
                // delete then selects the identifiers first, see joinsSiblingTable
                selectsFromModifiedTable |= associatedEntity.rootEntity == entity.rootEntity &&
                        isClassOrSubclass(entity, associatedEntity)
            }
            alias = joinAlias
            currentEntity = associatedEntity
        }
        if (selectsFromModifiedTable && !canSelectFromModifiedTable(factory)) {
            throw new UnsupportedOperationException('The join type requested for [' + associationPath + '] of [' + entity.name +
                    '] cannot be applied to an update or a delete on this database, which does not allow them to select from the table that they modify. ' +
                    'Do not request the join type for the update or the delete, and restrict the query with criteria instead.')
        }
        return 'EXISTS (SELECT 1 FROM ' + from + ' WHERE ' + correlation + ')'
    }

    /**
     * Whether one class is the other, or a superclass or a subclass of it.
     */
    private static boolean isClassOrSubclass(PersistentEntity entity, PersistentEntity other) {
        return other.javaClass.isAssignableFrom(entity.javaClass) || entity.javaClass.isAssignableFrom(other.javaClass)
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
        if (!(criteria instanceof AbstractDetachedCriteria)) {
            return false
        }
        AbstractDetachedCriteria<?> detachedCriteria = (AbstractDetachedCriteria<?>) criteria
        SessionFactoryImplementor factory = (SessionFactoryImplementor) hibernateTemplate.sessionFactory
        PersistentEntity entity = criteria.persistentEntity
        if (canSelectFromModifiedTable(factory) ||
                factory.mappingMetamodel.getEntityDescriptor(entity.name) instanceof UnionSubclassEntityPersister) {
            // the database allows it, or each concrete class has a table of its own
            return false
        }
        boolean joinsSibling = false
        for (Map.Entry<String, JoinType> requestedJoin : detachedCriteria.joinTypes.entrySet()) {
            if (requestedJoin.value == null || requestedJoin.value == JoinType.LEFT ||
                    // a path that names something else than associations restricts nothing, and one that cannot be
                    // applied is rejected
                    buildRequestedJoinRestriction(entity, requestedJoin.key, 0) == null) {
                continue
            }
            PersistentEntity current = entity
            for (String token : requestedJoin.key.split('\\.')) {
                PersistentEntity associated = ((Association<?>) current.getPropertyByName(token)).associatedEntity
                joinsSibling |= associated != null && associated.rootEntity == entity.rootEntity &&
                        !isClassOrSubclass(entity, associated)
                current = associated
            }
        }
        return joinsSibling
    }

    /**
     * Whether an update or a delete can select, in a subquery, from the table that it modifies. MySQL does not
     * allow it, and neither does MariaDB before version 10.3.
     */
    private static boolean canSelectFromModifiedTable(SessionFactoryImplementor factory) {
        Dialect dialect = factory.jdbcServices.dialect
        return !(dialect instanceof MySQLDialect) ||
                dialect instanceof MariaDBDialect && dialect.version.isSameOrAfter(10, 3)
    }

    /**
     * Updates all objects matching the given criteria and property values.
     *
     * @param criteria The criteria
     * @param properties The properties
     * @return The total number of records updated
     */
    @Override
    long updateAll(QueryableCriteria criteria, Map<String, Object> properties) {
        rejectPagination(criteria, 'updateAll()')
        return getHibernateTemplate().execute({ Session session ->
            JpaQueryBuilder builder = new JpaQueryBuilder(criteria)
            builder.conversionService = mappingContext.conversionService
            builder.hibernateCompatible = true
            GrailsHibernatePersistentEntity targetEntity = (GrailsHibernatePersistentEntity) criteria.persistentEntity
            PersistentProperty lastUpdated = targetEntity.getPropertyByName(GormProperties.LAST_UPDATED)
            if (lastUpdated != null && ((HibernatePersistentEntity) targetEntity).mapping.mappedForm.isAutoTimestamp()) {
                if (timestampProvider == null) {
                    timestampProvider = new DefaultTimestampProvider()
                }
                Class<?> type = lastUpdated.type
                properties.put(GormProperties.LAST_UPDATED, timestampProvider.createTimestamp(type))
            }

            JpaQueryInfo built = builder.buildUpdate(properties)
            if (hasRequestedSubqueryJoin(criteria.criteria) || joinsSiblingTable(criteria)) {
                return modifyByIdentifiers(session, criteria, properties)
            }
            JpaQueryInfo jpaQueryInfo = new JpaQueryInfo(applyRequestedJoins(built.query, criteria), built.parameters)

            MutationQuery query = createMutationQuery(session, jpaQueryInfo)

            HqlQueryContext ctx = HqlQueryContext.prepare(targetEntity, jpaQueryInfo.query, null, null, null, new HashMap<>(), false, true)
            MutationHqlQuery hqlQuery = (MutationHqlQuery) HibernateHqlQueryCreator.createHqlQuery((HibernateDatastore) getDatastore(), hibernateTemplate.sessionFactory, targetEntity, ctx)
            ApplicationEventPublisher applicationEventPublisher = datastore.applicationEventPublisher
            applicationEventPublisher.publishEvent(new PreQueryEvent(datastore, hqlQuery))
            int result = query.executeUpdate()
            applicationEventPublisher.publishEvent(
                    new PostQueryEvent(datastore, hqlQuery, Collections.singletonList(result)))
            return result
        } as GrailsHibernateTemplate.HibernateCallback<Integer>)
    }

    @Override
    List retrieveAll(Class type, Iterable keys) {
        GrailsHibernatePersistentEntity persistentEntity = (GrailsHibernatePersistentEntity) mappingContext.getPersistentEntity(type.name)
        String entityName = persistentEntity.name
        String idName = persistentEntity.identity.name
        String hql = "from ${entityName} as e where e.${idName} in (:keys)".toString()
        Class idType = persistentEntity.identity.type
        ConversionService conversionService = mappingContext.conversionService

        // Convert each requested id to the entity's identifier type, preserving order and
        // duplicates. getAll() must return entities in the supplied id order with a null slot
        // for any id that does not resolve to a row, so order is driven by the request rather
        // than the database.
        List<Serializable> requestedIds = []
        for (Object key : keys) {
            requestedIds.add(convertToIdentifierType(key, idType, conversionService))
        }

        return getHibernateTemplate().execute({ Session session ->
            // Query only the distinct, non-null ids; a missing id simply yields no row.
            Set<Serializable> distinctIds = new LinkedHashSet<>()
            for (Serializable requestedId : requestedIds) {
                if (requestedId != null) {
                    distinctIds.add(requestedId)
                }
            }

            // Keyed by the identifier's string form rather than its typed value:
            // convertToIdentifierType falls back to the raw, unconverted key when the
            // ConversionService can't convert it, so a requestedId that Hibernate itself
            // coerced during the query would not equal the typed identifier returned by
            // session.getIdentifier(). Normalizing both sides to String avoids that mismatch.
            Map<String, Object> entitiesById = [:]
            if (!distinctIds.isEmpty()) {
                HqlQueryContext queryContext = HqlQueryContext.prepare(
                    persistentEntity,
                    hql,
                    (Map<String, Object>) Map.of('keys', distinctIds),
                    (Collection<Object>) null,
                    (Map<String, Object>) null,
                    new HashMap<>(),
                    false,
                    false,
                    type
                )

                List results = HibernateHqlQueryCreator.createHqlQuery(
                    (HibernateDatastore) getDatastore(),
                    getHibernateTemplate().sessionFactory,
                    persistentEntity,
                    queryContext
                ).list()
                for (Object entity : results) {
                    entitiesById.put(String.valueOf(session.getIdentifier(entity)), entity)
                }
            }

            // Reassemble in the requested order, leaving a null slot for missing ids.
            List ordered = new ArrayList<>(requestedIds.size())
            for (Serializable requestedId : requestedIds) {
                ordered.add(requestedId == null ? null : entitiesById.get(String.valueOf(requestedId)))
            }
            return ordered
        })
    }

    private Serializable convertToIdentifierType(Object key, Class idType, ConversionService conversionService) {
        if (key == null || idType.isInstance(key)) {
            return (Serializable) key
        }
        if (conversionService != null && conversionService.canConvert(key.class, idType)) {
            return (Serializable) conversionService.convert(key, idType)
        }
        return (Serializable) key
    }

    @Override
    Query createQuery(Class type) {
        return createQuery(type, null)
    }

    @Override
    Query createQuery(Class type, String alias) {
        HibernateQuery query = new HibernateQuery(this, (GrailsHibernatePersistentEntity) mappingContext.getPersistentEntity(type.name))
        if (alias != null) {
            query.detachedCriteria.alias = alias
        }
        return query
    }

    GrailsHibernateTemplate getHibernateTemplate() {
        return (GrailsHibernateTemplate) getNativeInterface()
    }

    /**
     * Returns the flush mode of the Hibernate session bound to the current thread, or the default flush mode of
     * the datastore when no session is bound. {@link FlushMode#MANUAL} is returned as {@link FlushModeType#COMMIT}
     * and {@link FlushMode#ALWAYS} as {@link FlushModeType#AUTO}.
     */
    @Override
    FlushModeType getFlushMode() {
        Session session = getCurrentNativeSession()
        if (session != null) {
            return session.getFlushMode()
        }
        FlushMode defaultFlushMode = ((HibernateDatastore) getDatastore()).getDefaultFlushMode()
        return defaultFlushMode == FlushMode.COMMIT || defaultFlushMode == FlushMode.MANUAL ?
                FlushModeType.COMMIT : FlushModeType.AUTO
    }

    /**
     * Sets the flush mode of the Hibernate session bound to the current thread. Other sessions and the default
     * flush mode of the datastore are not changed.
     *
     * @throws IllegalStateException if no Hibernate session is bound to the current thread
     */
    @Override
    void setFlushMode(FlushModeType flushMode) {
        Session session = getCurrentNativeSession()
        if (session == null) {
            throw new IllegalStateException('No Hibernate session is bound to the current thread')
        }
        session.setFlushMode(flushMode)
    }

    private Session getCurrentNativeSession() {
        try {
            return hibernateTemplate.getSessionFactory().getCurrentSession()
        } catch (HibernateException ignored) {
            return null
        }
    }

    protected <D> HibernateGormStaticApi<D> getStaticApi(Class<D> type) {
        return new HibernateGormStaticApi<>(
            type,
            (HibernateDatastore) getDatastore(),
            Collections.emptyList(),
            Thread.currentThread().contextClassLoader,
            ((HibernateDatastore) getDatastore()).transactionManager,
            null
        )
    }

}
