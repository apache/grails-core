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
package org.grails.orm.hibernate.query;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import groovy.lang.Closure;
import groovy.transform.Internal;

import jakarta.persistence.AttributeNode;
import jakarta.persistence.CacheRetrieveMode;
import jakarta.persistence.CacheStoreMode;
import jakarta.persistence.EntityGraph;
import jakarta.persistence.Subgraph;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;

import org.hibernate.CacheMode;
import org.hibernate.FlushMode;
import org.hibernate.Hibernate;
import org.hibernate.ScrollableResults;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.engine.spi.EntityEntry;
import org.hibernate.engine.spi.PersistenceContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.graph.GraphParser;
import org.hibernate.graph.spi.GraphImplementor;
import org.hibernate.graph.spi.SubGraphImplementor;
import org.hibernate.jpa.HibernateHints;
import org.hibernate.jpa.LegacySpecHints;
import org.hibernate.jpa.SpecHints;
import org.hibernate.metamodel.CollectionClassification;
import org.hibernate.metamodel.mapping.PluralAttributeMapping;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCriteriaQuery;
import org.hibernate.query.criteria.JpaSubQuery;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.convert.ConversionService;
import org.springframework.dao.InvalidDataAccessApiUsageException;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.proxy.ProxyHandler;
import org.grails.datastore.mapping.query.AssociationQuery;
import org.grails.datastore.mapping.query.Projections;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.QueryArgumentsAware;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.datastore.mapping.query.event.PostQueryEvent;
import org.grails.datastore.mapping.query.event.PreQueryEvent;
import org.grails.orm.hibernate.GrailsHibernateTemplate;
import org.grails.orm.hibernate.HibernateSession;
import org.grails.orm.hibernate.IHibernateTemplate;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty;
import org.grails.orm.hibernate.proxy.HibernateProxyHandler;

/**
 * Bridges the Query API with the Hibernate Criteria API
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings("rawtypes")
public class HibernateQuery extends Query implements QueryArgumentsAware {

    protected static final String ALIAS = "_alias";

    /** The Hibernate settings of the query arguments and the setters. */
    private HibernateQuerySettings settings = HibernateQuerySettings.NONE;

    private final Map<String, CriteriaAndAlias> createdAssociationPaths = new HashMap<>();
    private final List<HibernateAlias> aliases = new java.util.ArrayList<>();
    private final Set<String> fetchJoinPaths = new LinkedHashSet<>();
    private final Set<String> joinTypesReplacedByAlias = new HashSet<>();
    private final Set<String> fetchArgumentPaths = new HashSet<>();
    private final Set<String> junctionInnerJoins = new HashSet<>();
    private boolean rowForEachElement;
    // whether the list that this copy counts the page of selects properties, and so fetches nothing
    private boolean listSelectsProperties;
    // the orders that clearOrders removed: a count keeps their joins, which decide the rows that a list pages through
    private final List<Order> clearedOrders = new ArrayList<>();
    // the association blocks of a criteria query, which the builder makes the criteria of this query to read them
    private final Set<DetachedCriteria<?>> criteriaQueryBlocks = Collections.newSetFromMap(new IdentityHashMap<>());
    protected String alias;
    protected int aliasCount;
    protected Deque<GrailsHibernatePersistentEntity> entityStack = new LinkedList<>();
    protected Deque<Association> associationStack = new LinkedList<>();
    protected DetachedCriteria<?> detachedCriteria;
    protected ProxyHandler proxyHandler = new HibernateProxyHandler();
    private boolean sortedByUpperCase;
    private boolean comparedAsStatement;
    private final Map<String, Object> hints = new LinkedHashMap<>();

    public HibernateQuery(HibernateSession session, GrailsHibernatePersistentEntity entity) {
        super(session, entity);
        this.detachedCriteria = new DetachedCriteria<>(entity.getJavaClass());
        this.jpaProjectionList = new JpaProjectionList();
        this.projections = jpaProjectionList;
    }

    public GrailsHibernateTemplate getHibernateTemplate() {
        return ((HibernateSession) getSession()).getHibernateTemplate();
    }

    public DetachedCriteria<?> getDetachedCriteria() {
        return detachedCriteria;
    }

    public void setDetachedCriteria(DetachedCriteria<?> detachedCriteria) {
        this.detachedCriteria = detachedCriteria;
        if (detachedCriteria instanceof DetachedAssociationCriteria<?>) {
            criteriaQueryBlocks.add(detachedCriteria);
        }
    }

    /**
     * Whether an association block is one of a criteria query, which the builder made the criteria of this query while
     * it read the block. The query applies a join that such a block requests, and leaves alone one that a block of a
     * detached criteria or a where query requests, as Hibernate 5 does.
     */
    boolean isCriteriaQueryBlock(DetachedCriteria<?> block) {
        return criteriaQueryBlocks.contains(block);
    }

    public List<HibernateAlias> getAliases() {
        return Collections.unmodifiableList(aliases);
    }

    public void addAlias(HibernateAlias alias) {
        this.aliases.add(alias);
    }

    @Override
    protected Object resolveIdIfEntity(Object value) {
        // for Hibernate queries, the object itself is used in queries, not the id
        return value;
    }

    @Override
    public Query isEmpty(String property) {
        detachedCriteria.isEmpty(calculatePropertyName(property));
        return this;
    }

    @Override
    public Query isNotEmpty(String property) {
        detachedCriteria.isNotEmpty(calculatePropertyName(property));
        return this;
    }

    public Query count() {
        projections.count();
        return this;
    }

    @Override
    public Query isNull(String property) {
        detachedCriteria.isNull(calculatePropertyName(property));
        return this;
    }

    @Override
    public Query isNotNull(String property) {
        detachedCriteria.isNotNull(calculatePropertyName(property));
        return this;
    }

    @Override
    public GrailsHibernatePersistentEntity getEntity() {
        if (!entityStack.isEmpty()) {
            return entityStack.getLast();
        }
        return (GrailsHibernatePersistentEntity) super.getEntity();
    }

    private String getAssociationPath(String propertyName) {
        if (propertyName.indexOf('.') > -1) {
            return propertyName;
        } else {
            StringBuilder fullPath = new StringBuilder();
            for (Association association : associationStack) {
                fullPath.append(association.getName());
                fullPath.append('.');
            }
            fullPath.append(propertyName);
            return fullPath.toString();
        }
    }

    public List<Criterion> getAllCriteria() {
        return detachedCriteria.getCriteria();
    }

    @Override
    public void add(Criterion criterion) {
        detachedCriteria.add(criterion);
    }

    public void add(DetachedCriteria<?> criteria) {
        detachedCriteria.add(new Conjunction(criteria.getCriteria()));
    }

    @Override
    public void add(Junction currentJunction, Criterion criterion) {
        currentJunction.add(criterion);
    }

    // The factory junctions must operate on detachedCriteria (the source this query builds its JPA
    // criteria from); core's implementations add to the unused base `criteria` field, which would
    // silently drop the junction (e.g. countByXOrY losing its disjunction and counting all rows).
    @Override
    public Junction disjunction() {
        Disjunction disjunction = new Disjunction();
        detachedCriteria.add(disjunction);
        return disjunction;
    }

    @Override
    public Junction conjunction() {
        Conjunction conjunction = new Conjunction();
        detachedCriteria.add(conjunction);
        return conjunction;
    }

    @Override
    public Junction negation() {
        Negation negation = new Negation();
        detachedCriteria.add(negation);
        return negation;
    }

    @Override
    public Query eq(String property, Object value) {
        detachedCriteria.eq(calculatePropertyName(property), value);
        return this;
    }

    /**
     * Restricts the results to those where the property equals the value when both are compared in lower case.
     *
     * @param property the name of the property
     * @param value the value the property must equal, ignoring case
     * @return this query
     */
    public Query eqIgnoreCase(String property, Object value) {
        detachedCriteria.add(new EqualsIgnoreCase(calculatePropertyName(property), value));
        return this;
    }

    @Override
    public Query idEq(Object value) {
        detachedCriteria.idEq(value);
        return this;
    }

    @Override
    public Query gt(String property, Object value) {
        detachedCriteria.gt(calculatePropertyName(property), value);
        return this;
    }

    @Override
    public Query and(Criterion a, Criterion b) {
        and(List.of(a, b));
        return this;
    }

    public Query and(List<Criterion> criteria) {
        var conjunction = new Conjunction();
        criteria.forEach(conjunction::add);
        detachedCriteria.add(conjunction);
        return this;
    }

    public Query and(Closure closure) {
        detachedCriteria.and(closure);
        return this;
    }

    @Override
    public Query or(Criterion a, Criterion b) {
        or(List.of(a, b));
        return this;
    }

    public Query or(List<Criterion> criteria) {
        var disjunction = new Disjunction();
        criteria.forEach(disjunction::add);
        detachedCriteria.add(disjunction);
        return this;
    }

    public Query or(Closure closure) {
        detachedCriteria.or(closure);
        return this;
    }

    public Query not(Criterion a) {
        not(new Closure(HibernateQuery.this) {
            @SuppressWarnings("unused") // called reflectively by the Groovy runtime as the closure body
            public void doCall() {
                ((DetachedCriteria) getDelegate()).add(a);
            }
        });
        return this;
    }

    public Query not(List<Criterion> criteria) {
        var conjunction = new Conjunction();
        criteria.forEach(conjunction::add);
        var negation = new Negation();
        negation.add(conjunction);
        detachedCriteria.add(negation);
        return this;
    }

    public Query not(Closure closure) {
        detachedCriteria.not(closure);
        return this;
    }

    @Override
    public Query allEq(Map<String, Object> values) {
        // the detached criteria add the entries as one conjunction, which an enclosing or or not takes as a whole
        Map<String, Object> qualified = new LinkedHashMap<>();
        values.forEach((key, value) -> qualified.put(calculatePropertyName(key), value));
        detachedCriteria.allEq(qualified);
        return this;
    }

    @Override
    public Query ge(String property, Object value) {
        detachedCriteria.ge(calculatePropertyName(property), value);
        return this;
    }

    @Override
    public Query le(String property, Object value) {
        detachedCriteria.le(calculatePropertyName(property), value);
        return this;
    }

    @Override
    public Query gte(String property, Object value) {
        detachedCriteria.gte(calculatePropertyName(property), value);
        return this;
    }

    @Override
    public Query lte(String property, Object value) {
        detachedCriteria.lte(calculatePropertyName(property), value);
        return this;
    }

    @Override
    public Query lt(String property, Object value) {
        detachedCriteria.lt(calculatePropertyName(property), value);
        return this;
    }

    @Override
    public Query in(String property, List values) {
        detachedCriteria.in(calculatePropertyName(property), values);
        return this;
    }

    @Override
    public Query between(String property, Object start, Object end) {
        detachedCriteria.between(calculatePropertyName(property), start, end);
        return this;
    }

    @Override
    public Query like(String property, String expr) {
        detachedCriteria.like(calculatePropertyName(property), expr);
        return this;
    }

    @Override
    public Query ilike(String property, String expr) {
        detachedCriteria.ilike(calculatePropertyName(property), expr);
        return this;
    }

    @Override
    public Query rlike(String property, String expr) {
        detachedCriteria.rlike(calculatePropertyName(property), expr);
        return this;
    }

    @Override
    public AssociationQuery createQuery(String associationName) {
        final PersistentProperty property =
                ((GrailsHibernatePersistentEntity) entity).getPropertyByName(calculatePropertyName(associationName));
        if ((property instanceof Association association)) {
            String alias = generateAlias(associationName);
            CriteriaAndAlias subCriteria = getOrCreateAlias(associationName, alias);
            return new HibernateAssociationQuery(
                    (HibernateSession) getSession(),
                    (GrailsHibernatePersistentEntity) association.getAssociatedEntity(),
                    association,
                    subCriteria.associationPath,
                    alias);
        }
        throw new InvalidDataAccessApiUsageException(
                "Cannot query association [" + calculatePropertyName(associationName) +
                        "] of entity [" +
                        entity +
                        "]. Property is not an association!");
    }

    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    private CriteriaAndAlias getOrCreateAlias(String associationName, String alias) {
        String associationPath = getAssociationPath(associationName);
        String effectiveAlias = (alias == null) ? generateAlias(associationName) : alias;

        if (createdAssociationPaths.containsKey(associationPath)) {
            return createdAssociationPaths.get(associationPath);
        } else {
            CriteriaQuery criteriaQuery = getCriteriaBuilder().createQuery(entity.getJavaClass());
            CriteriaAndAlias subCriteria = new CriteriaAndAlias(criteriaQuery, effectiveAlias, associationPath);
            createdAssociationPaths.put(associationPath, subCriteria);
            createdAssociationPaths.put(effectiveAlias, subCriteria);
            return subCriteria;
        }
    }

    @Override
    public Query firstResult(int offset) {
        offset(offset);
        return this;
    }

    @Override
    public Query cache(boolean cache) {
        return super.cache(cache);
    }

    boolean isLocking() {
        return lockResult != null && lockResult != jakarta.persistence.LockModeType.NONE;
    }

    @Override
    public Query lock(boolean lock) {
        return super.lock(lock);
    }

    @Override
    public Query order(Order order) {
        detachedCriteria.order(order);
        return this;
    }

    @Override
    public Query clearOrders() {
        clearedOrders.addAll(detachedCriteria.getOrders());
        detachedCriteria.getOrders().clear();
        super.clearOrders();
        return this;
    }

    /**
     * Whether this copy counts the page of a list that selects properties. Such a list fetches nothing, so its count
     * does not join what the query asks to fetch.
     */
    boolean isListSelectingProperties() {
        return listSelectsProperties;
    }

    /**
     * The orders that {@link #clearOrders()} removed. A count of the query keeps their joins without ordering, as
     * with Hibernate 5, where the alias that an order joins stays when the order is cleared: the joins of a sort
     * decide which rows a list pages through, so the total of a page counts the rows that the list returns.
     */
    List<Order> getClearedOrders() {
        return clearedOrders;
    }

    @Override
    public Query join(String property) {
        fetchJoinPaths.add(property);
        detachedCriteria.join(property);
        return this;
    }

    @Override
    public Query join(String property, JoinType joinType) {
        fetchJoinPaths.add(property);
        detachedCriteria.join(property, joinType);
        return this;
    }

    /**
     * Records that the {@code fetch} argument of a criteria list fetches a path, and not {@code join} in its criteria.
     */
    public void fetchedByArgument(String path) {
        fetchArgumentPaths.add(path);
    }

    /**
     * The paths that the {@code fetch} argument of a criteria list fetches.
     */
    Set<String> getFetchArgumentPaths() {
        return Collections.unmodifiableSet(fetchArgumentPaths);
    }

    /**
     * Records that an alias with a join type of its own was declared for a path that a join type was requested for
     * before it. The join type of the alias takes the place of the requested one in the criteria.
     */
    public void aliasReplacesJoinType(String path) {
        joinTypesReplacedByAlias.add(path);
    }

    /**
     * Records the join type that {@code join} requests for a path inside {@code and}, {@code or} or {@code not}: an
     * inner join of a to-one association is made by the query without a fetch, and any other join type takes the
     * place of such an inner join.
     */
    public void joinedInJunction(String path, JoinType joinType) {
        if (detachedCriteria instanceof DetachedAssociationCriteria<?>) {
            // the path of a join inside an association block starts at the block, and is none of the queried class
            return;
        }
        if (joinType == JoinType.INNER) {
            junctionInnerJoins.add(path);
        } else {
            junctionInnerJoins.remove(path);
        }
    }

    /**
     * Records that a fetch mode was requested for a path, which takes the place of an inner join that {@code join}
     * requested for it inside {@code and}, {@code or} or {@code not}.
     */
    public void fetchModeRequested(String path) {
        if (!(detachedCriteria instanceof DetachedAssociationCriteria<?>)) {
            // a fetch mode inside an association block names a path that starts at the block
            junctionInnerJoins.remove(path);
        }
    }

    /**
     * The paths that {@code join} requests an inner join for inside {@code and}, {@code or} or {@code not}.
     */
    Set<String> getJunctionInnerJoins() {
        return Collections.unmodifiableSet(junctionInnerJoins);
    }

    /**
     * The paths whose requested join type a later alias with a join type of its own replaced.
     */
    Set<String> getJoinTypesReplacedByAlias() {
        return Collections.unmodifiableSet(joinTypesReplacedByAlias);
    }

    /**
     * The association paths requested as eager join fetches via {@link #join(String)} - for
     * example by a dynamic finder invoked with {@code [fetch: [assoc: 'join']]}. These are
     * materialized as JPA {@code root.fetch(...)} joins so the associations are eagerly
     * initialized, matching the Hibernate 5 behaviour.
     */
    public Set<String> getFetchJoinPaths() {
        return Collections.unmodifiableSet(fetchJoinPaths);
    }

    @Override
    public Query select(String property) {
        detachedCriteria.select(property);
        // inside an association block, select still projects the property as before
        if (detachedCriteria instanceof DetachedAssociationCriteria<?> || !isAssociationPath(property)) {
            // Ensure property is added to projections for Hibernate 7
            projections.property(property);
        }
        // for an association, also one at the end of a path through other associations, it is a fetch mode: the
        // association is loaded when it is read, and the query still returns its entities
        return this;
    }

    /**
     * Whether a path from the queried entity names an association, also through other associations, as
     * {@code team.club} does. A path through an embedded component does not name one, and neither does a path that
     * ends with a dot, as {@code team.} does.
     */
    private boolean isAssociationPath(String path) {
        PersistentEntity current = entity;
        for (String token : path.split("\\.", -1)) {
            if (current == null || !(current.getPropertyByName(token) instanceof Association<?> association) ||
                    association instanceof Embedded) {
                return false;
            }
            current = association.getAssociatedEntity();
        }
        return true;
    }

    @Override
    public List list() {
        firePreQueryEvent();
        List results = executeList();
        return firePostQueryEvent(results);
    }

    private List executeList() {
        return list(getCurrentSession());
    }

    /**
     * Sets whether a list sorted by a property of a collection has an instance once for each element of the
     * collection, as a criteria query has, and not once, as a where query, a detached criteria and a dynamic
     * finder have. {@code max} and {@code offset} page through the rows of the elements in both.
     *
     * @param rowForEachElement whether an instance is listed once for each element
     */
    public void setRowForEachElement(boolean rowForEachElement) {
        this.rowForEachElement = rowForEachElement;
    }

    /**
     * Sets whether an order without regard to case sorts by the upper case of the property, as the HQL of a static
     * {@code list} does, and not by its lower case.
     */
    public void setSortedByUpperCase(boolean sortedByUpperCase) {
        this.sortedByUpperCase = sortedByUpperCase;
    }

    boolean isSortedByUpperCase() {
        return sortedByUpperCase;
    }

    /**
     * Sets whether the criteria compare as the statement of an update or a delete does, also in their subqueries, for
     * the query that selects the instances that the update or the delete writes: a property that is not equal to a
     * value does not match a null, a comparison with {@code null} and a {@code null} in a list of values match nothing,
     * and a subquery without a projection selects its instances. A query that lists instances matches a null for a
     * property that is not equal to a value, rejects a property that is equal, greater or less than {@code null}, and
     * selects the property that it compares from a subquery without a projection.
     */
    public void setComparedAsStatement(boolean comparedAsStatement) {
        this.comparedAsStatement = comparedAsStatement;
    }

    boolean isComparedAsStatement() {
        return comparedAsStatement;
    }

    /**
     * Whether the query is a criteria query, which lists an instance once for each element of a collection that it
     * sorts by, see {@link #setRowForEachElement(boolean)}.
     */
    boolean isRowForEachElement() {
        return rowForEachElement;
    }

    public List list(Session session) {
        var creator = createJpaCriteriaQueryCreator();
        JpaCriteriaQuery<?> criteriaQuery = creator.createQuery();
        boolean pagedInMemory = creator.isPagedByInstance() && (isSet(offset) || isSet(max));
        List results;
        if (pagedInMemory) {
            results = pageOfInstances(session, creator, criteriaQuery);
        } else {
            results = getHibernateQueryExecutor().list(session, criteriaQuery, creator.getParameterValues());
        }
        initializeDeferredCollections(session, results, creator.getDeferredCollectionFetches());
        if (!creator.isDistinctInMemory() && (rowForEachElement || !creator.isSortedByCollection())) {
            return results;
        }
        // the query could not select distinct entities for the order it has, so an entity that a join of a
        // collection repeats is listed where it comes first, as a distinct list was with Hibernate 5. A where
        // query, a detached criteria and a dynamic finder sorted by a collection list an instance once from
        // the rows that they read as well, as they do with Hibernate 5
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List distinct = new ArrayList<>(results.size());
        for (Object result : results) {
            if (seen.add(result)) {
                distinct.add(result);
            }
        }
        return distinct;
    }

    /**
     * The page of a query that has a row for each element of a collection that the list loads after it: the page is
     * taken from the instances once all the rows are read, as Hibernate takes it when the query fetches the
     * collection.
     */
    private List pageOfInstances(Session session, JpaCriteriaQueryCreator<?> creator, JpaCriteriaQuery<?> criteriaQuery) {
        Set<Object> listed = Collections.newSetFromMap(new IdentityHashMap<>());
        List distinct = new ArrayList<>();
        for (Object row : new HibernateQueryExecutor(null, null, lockResult, queryCache,
                settings.fetchSize(), settings.timeout(), settings.flushMode(), settings.readOnly(), proxyHandler, hints).list(session, criteriaQuery, creator.getParameterValues())) {
            if (listed.add(row)) {
                distinct.add(row);
            }
        }
        int from = Math.min(isSet(offset) ? offset : 0, distinct.size());
        int to = isSet(max) ? from + Math.min(max, distinct.size() - from) : distinct.size();
        return new ArrayList<>(distinct.subList(from, to));
    }

    private static boolean isSet(Integer value) {
        return value != null && value > 0;
    }

    private HibernateQueryExecutor getHibernateQueryExecutor() {
        return new HibernateQueryExecutor(
                offset, max, lockResult, queryCache,
                settings.fetchSize(), settings.timeout(), settings.flushMode(), settings.readOnly(), proxyHandler, hints);
    }

    /** An executor that never pages, because max and offset do not apply to a count. */
    private HibernateQueryExecutor getCountQueryExecutor() {
        return new HibernateQueryExecutor(
                null, null, lockResult, queryCache,
                settings.fetchSize(), settings.timeout(), settings.flushMode(), settings.readOnly(), proxyHandler);
    }

    private JpaCriteriaQueryCreator<?> createJpaCriteriaQueryCreator() {
        ConversionService conversionService = getSession().getMappingContext().getConversionService();
        return new JpaCriteriaQueryCreator<>(
                projections, getCriteriaBuilder(), (GrailsHibernatePersistentEntity) entity, detachedCriteria, conversionService, this);
    }

    /**
     * Hands a hint to the Hibernate query that lists the instances, such as an entity graph, as the HQL query of a
     * static method does. A count does not take it.
     */
    public void setHint(String name, Object value) {
        hints.put(name, value);
    }

    private static final Set<String> ENTITY_GRAPH_HINTS = Set.of(
            SpecHints.HINT_SPEC_LOAD_GRAPH, SpecHints.HINT_SPEC_FETCH_GRAPH,
            LegacySpecHints.HINT_JAVAEE_LOAD_GRAPH, LegacySpecHints.HINT_JAVAEE_FETCH_GRAPH);

    /**
     * Collects the paths of the collections, and of those of them that are bags, which the entity graph of the
     * query names, also in its subgraphs and in the subgraphs of the graph itself that target a subclass, and which
     * Hibernate fetches with the query. The graph is the one that Hibernate applies, which is the last of the entity
     * graph hints; each attribute is read from the entity of its graph or subgraph, so that a subgraph of a subclass
     * finds the collections of the subclass, and a collection that is mapped to a column of its owner is none.
     */
    void collectEntityGraphCollections(Set<String> collections, Set<String> bags) {
        Object applied = null;
        for (Map.Entry<String, Object> named : hints.entrySet()) {
            // the text of any other hint, such as a comment, names nothing that the query fetches
            if (ENTITY_GRAPH_HINTS.contains(named.getKey())) {
                applied = named.getValue();
            }
        }
        EntityGraph<?> graph = null;
        if (applied instanceof EntityGraph<?> given) {
            graph = given;
        } else if (applied instanceof String text) {
            graph = readEntityGraph(text);
        }
        if (graph != null) {
            collectGraphCollections("", entity, graph.getAttributeNodes(), collections, bags);
            // a subgraph that the graph has for a subclass of its entity holds attributes that are no nodes of the graph
            if (graph instanceof GraphImplementor<?> implementor) {
                for (SubGraphImplementor<?> treated : implementor.getTreatedSubgraphs().values()) {
                    PersistentEntity subclass = getSession().getMappingContext().getPersistentEntity(treated.getClassType().getName());
                    collectGraphCollections("", subclass != null ? subclass : entity, treated.getAttributeNodes(), collections, bags);
                }
            }
        }
    }

    /**
     * The graph that a hint gives as text, which Hibernate reads when it applies the hint: the name of a graph
     * that is registered, or a graph in the form EntityName(attributes).
     */
    private EntityGraph<?> readEntityGraph(String text) {
        try {
            SessionFactoryImplementor factory = (SessionFactoryImplementor) getCurrentSession().getSessionFactory();
            EntityGraph<?> registered = factory.findEntityGraphByName(text);
            if (registered != null) {
                return registered;
            }
            int start = text.indexOf('(');
            int end = text.lastIndexOf(')');
            return start < 0 || end < start ? null :
                    GraphParser.parse(entity.getJavaClass(), text.substring(start + 1, end), factory);
        } catch (RuntimeException ignored) {
            // no graph of this query: Hibernate reports what it cannot read when it applies the hint
            return null;
        }
    }

    private void collectGraphCollections(String prefix, PersistentEntity owner, List<? extends AttributeNode<?>> nodes,
            Set<String> collections, Set<String> bags) {
        for (AttributeNode<?> node : nodes) {
            if (owner == null || !(owner.getPropertyByName(node.getAttributeName()) instanceof Association<?> association)) {
                continue;
            }
            String path = prefix + node.getAttributeName();
            if (association instanceof ToMany &&
                    (!(association instanceof HibernatePersistentProperty mapped) || HibernateToManyProperty.isBoundAsCollection(mapped))) {
                collections.add(path);
                if (isBag(owner, association)) {
                    bags.add(path);
                }
            }
            for (Object subgraph : node.getSubgraphs().values()) {
                Subgraph<?> typed = (Subgraph<?>) subgraph;
                PersistentEntity subgraphEntity = typed.getClassType() == null ? null :
                        getSession().getMappingContext().getPersistentEntity(typed.getClassType().getName());
                collectGraphCollections(path + '.', subgraphEntity != null ? subgraphEntity : association.getAssociatedEntity(),
                        typed.getAttributeNodes(), collections, bags);
            }
        }
    }

    /**
     * Whether Hibernate maps a collection as a bag, which it does not fetch together with another bag: a
     * {@code Collection}, and a {@code List} without an index column, as a {@code List} that the JPA annotations map
     * with {@code @Bag} is.
     */
    boolean isBag(PersistentEntity owner, Association<?> association) {
        if (association.getType() == Collection.class) {
            return true;
        }
        if (!List.class.isAssignableFrom(association.getType())) {
            return false;
        }
        SessionFactoryImplementor factory = (SessionFactoryImplementor) getCurrentSession().getSessionFactory();
        EntityPersister persister = factory.getMappingMetamodel().findEntityDescriptor(owner.getName());
        return persister != null && persister.findSubPart(association.getName()) instanceof PluralAttributeMapping collection &&
                collection.getCollectionDescriptor().getCollectionSemantics().getCollectionClassification() == CollectionClassification.BAG;
    }

    public void setFetchSize(Integer fetchSize) {
        settings = new HibernateQuerySettings(fetchSize, settings.timeout(), settings.readOnly(), settings.flushMode());
    }

    @Override
    protected void flushBeforeQuery() {
        // do nothing
    }

    @Override
    public Object singleResult() {
        firePreQueryEvent();
        Object result = executeSingleResult();
        return firePostQueryEvent(result);
    }

    private Object executeSingleResult() {
        return singleResult(getCurrentSession());
    }

    public Object singleResult(Session session) {
        var creator = createJpaCriteriaQueryCreator();
        // the single instance of findWhere, whose query is limited to one
        creator.setSingleInstance(max != null && max == 1);
        JpaCriteriaQuery<?> criteriaQuery = creator.createQuery();
        Object result;
        if (creator.isPagedByInstance() && isSet(offset)) {
            // the offset goes through the instances, as that of a list does
            List page = pageOfInstances(session, creator, criteriaQuery);
            result = page.isEmpty() ? null : proxyHandler.unwrap(page.get(0));
        } else {
            result = getHibernateQueryExecutor().singleResult(session, criteriaQuery, creator.getParameterValues());
        }
        initializeDeferredCollections(session, Collections.singletonList(result), creator.getDeferredCollectionFetches());
        return result;
    }

    private void initializeDeferredCollections(Session session, Collection<?> results, Set<String> paths) {
        if (paths.isEmpty()) {
            return;
        }
        // Hibernate gives the session the cache mode of the query while the query runs, so the collections that the
        // query leaves to be loaded after it are loaded with that cache mode, as when the query fetches them
        CacheMode cacheMode = hintedCacheMode();
        CacheMode sessionCacheMode = session.getCacheMode();
        if (cacheMode != null) {
            session.setCacheMode(cacheMode);
        }
        // the elements are loaded read-only or writable as the query asks for its instances, whatever the session
        // loads by default, as when the query fetches the collection itself
        boolean defaultReadOnly = session.isDefaultReadOnly();
        Boolean readOnly = settings.readOnly();
        boolean loadsAsQuery = readOnly != null && readOnly != defaultReadOnly;
        PersistenceContext context = ((SharedSessionContractImplementor) session).getPersistenceContextInternal();
        Set<Object> held = Collections.newSetFromMap(new IdentityHashMap<>());
        if (loadsAsQuery) {
            held.addAll(context.getEntitiesByKey().values());
            session.setDefaultReadOnly(readOnly);
        }
        // the instances on the paths of the collections, from the instances of the query to the elements, which the
        // query fetches, also those that it reaches through an instance that the session held before
        Set<Object> walked = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (String path : paths) {
                String[] tokens = path.split("\\.");
                for (Object result : results) {
                    initializeCollectionPath(entity, result, tokens, 0, walked);
                }
            }
        }
        finally {
            if (loadsAsQuery) {
                session.setDefaultReadOnly(defaultReadOnly);
            }
            if (cacheMode != null) {
                session.setCacheMode(sessionCacheMode);
            }
        }
        if (loadsAsQuery) {
            // Hibernate loads the collections of other instances, and other instances, in the same batch as those that
            // the query loads, which the instances of the query do not reach: those are loaded as the session loads them
            Set<Object> loaded = Collections.newSetFromMap(new IdentityHashMap<>());
            loaded.addAll(context.getEntitiesByKey().values());
            loaded.removeAll(held);
            Set<Object> reached = reachedThroughLoadedAssociations(walked, loaded);
            reached.addAll(walked);
            for (Object instance : loaded) {
                if (!reached.contains(instance) && isMutable(context, instance)) {
                    session.setReadOnly(instance, defaultReadOnly);
                }
            }
        }
    }

    /**
     * Whether an instance can be made writable: an instance of an immutable entity is read-only, whatever the session
     * loads by default.
     */
    private static boolean isMutable(PersistenceContext context, Object instance) {
        EntityEntry entry = context.getEntry(instance);
        return entry == null || entry.getPersister().isMutable();
    }

    /**
     * The instances among those that were loaded that the given instances reach through associations that are loaded,
     * going on from each instance that was loaded.
     */
    private Set<Object> reachedThroughLoadedAssociations(Collection<?> instances, Set<Object> loaded) {
        Set<Object> reached = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> pending = new ArrayDeque<>();
        for (Object instance : instances) {
            if (instance != null && Hibernate.isInitialized(instance)) {
                pending.push(Hibernate.unproxy(instance));
            }
        }
        while (!pending.isEmpty()) {
            Object instance = pending.pop();
            PersistentEntity owner = getSession().getMappingContext().getPersistentEntity(Hibernate.getClass(instance).getName());
            if (owner == null) {
                continue;
            }
            for (Association<?> association : owner.getAssociations()) {
                Object value = owner.getReflector().getProperty(instance, association.getName());
                if (value == null || !Hibernate.isInitialized(value)) {
                    continue;
                }
                Collection<?> values = value instanceof Map<?, ?> map ? map.values() :
                        value instanceof Collection<?> collection ? collection : Collections.singletonList(value);
                for (Object next : values) {
                    Object nextInstance = next != null && Hibernate.isInitialized(next) ? Hibernate.unproxy(next) : null;
                    if (nextInstance != null && loaded.contains(nextInstance) && reached.add(nextInstance)) {
                        pending.push(nextInstance);
                    }
                }
            }
        }
        return reached;
    }

    /**
     * The cache mode that the hints of the query give it, read as Hibernate reads them, or {@code null} when they give
     * none.
     */
    private CacheMode hintedCacheMode() {
        CacheRetrieveMode retrieveMode = null;
        CacheStoreMode storeMode = null;
        for (Map.Entry<String, Object> hint : hints.entrySet()) {
            Object value = hint.getValue();
            switch (hint.getKey()) {
                case HibernateHints.HINT_CACHE_MODE -> {
                    CacheMode cacheMode = value instanceof CacheMode mode ? mode : CacheMode.interpretExternalSetting(String.valueOf(value));
                    retrieveMode = cacheMode == null ? null : cacheMode.getJpaRetrieveMode();
                    storeMode = cacheMode == null ? null : cacheMode.getJpaStoreMode();
                }
                case SpecHints.HINT_SPEC_CACHE_RETRIEVE_MODE, LegacySpecHints.HINT_JAVAEE_CACHE_RETRIEVE_MODE -> {
                    retrieveMode = value instanceof CacheRetrieveMode mode ? mode : CacheRetrieveMode.valueOf(String.valueOf(value));
                }
                case SpecHints.HINT_SPEC_CACHE_STORE_MODE, LegacySpecHints.HINT_JAVAEE_CACHE_STORE_MODE -> {
                    storeMode = value instanceof CacheStoreMode mode ? mode : CacheStoreMode.valueOf(String.valueOf(value));
                }
                default -> {
                    // any other hint says nothing about the cache
                }
            }
        }
        return CacheMode.fromJpaModes(retrieveMode, storeMode);
    }

    private static void initializeCollectionPath(PersistentEntity entity, Object owner, String[] path, int index, Set<Object> walked) {
        if (owner == null) {
            return;
        }
        if (index == path.length) {
            // an element that a cached collection holds as a proxy, which a fetch of the query would have loaded
            Hibernate.initialize(owner);
            walked.add(Hibernate.unproxy(owner));
            return;
        }
        Object instance = Hibernate.unproxy(owner);
        walked.add(instance);
        Object value = entity.getReflector().getProperty(instance, path[index]);
        Hibernate.initialize(value);
        PersistentEntity associated = ((Association<?>) entity.getPropertyByName(path[index])).getAssociatedEntity();
        Collection<?> values = value instanceof Map<?, ?> map ? map.values() :
                value instanceof Collection<?> collection ? collection : Collections.singletonList(value);
        for (Object next : values) {
            initializeCollectionPath(associated, next, path, index + 1, walked);
        }
    }

    @Override
    public Number countResults() {
        firePreQueryEvent();

        Number result;
        if (projections.getProjectionList().isEmpty()) {
            projections().count();
            var creator = createJpaCriteriaQueryCreator();
            result = executeCount(creator.createQuery(), creator.getParameterValues());
        } else {
            HibernateCriteriaBuilder cb = getCriteriaBuilder();

            JpaCriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
            JpaSubQuery<Tuple> innerSubquery = countQuery.subquery(Tuple.class);

            ConversionService cs = getSession().getMappingContext().getConversionService();
            var creator = new JpaCriteriaQueryCreator<>(projections, cb, (GrailsHibernatePersistentEntity) entity, detachedCriteria, cs, this);
            creator.populateCountSubquery(innerSubquery);

            countQuery.from(innerSubquery);
            countQuery.select(cb.count(cb.literal(1)));
            result = executeCount(countQuery, creator.getParameterValues());
        }

        return (Number) firePostQueryEvent(result);
    }

    private Number executeCount(JpaCriteriaQuery<?> query, Map<ParameterExpression<?>, Object> parameterValues) {
        return (Number) getCountQueryExecutor().singleResult(getCurrentSession(), query, parameterValues);
    }

    private void firePreQueryEvent() {
        Datastore datastore = session.getDatastore();
        ApplicationEventPublisher publisher = datastore.getApplicationEventPublisher();
        if (publisher != null) {
            publisher.publishEvent(new PreQueryEvent(datastore, this));
        }
    }

    private List firePostQueryEvent(List results) {
        Datastore datastore = session.getDatastore();
        ApplicationEventPublisher publisher = datastore.getApplicationEventPublisher();
        if (publisher != null) {
            PostQueryEvent postQueryEvent = new PostQueryEvent(datastore, this, results);
            publisher.publishEvent(postQueryEvent);
            return postQueryEvent.getResults();
        }
        return results;
    }

    private Object firePostQueryEvent(Object result) {
        List<?> results = firePostQueryEvent(Collections.singletonList(result));
        return results.isEmpty() ? null : results.get(0);
    }

    public Object scroll() {
        firePreQueryEvent();
        return scroll(getCurrentSession());
    }

    public Object scroll(Session session) {
        var creator = createJpaCriteriaQueryCreator();
        creator.setScrolled(true);
        Object results = getHibernateQueryExecutor().scroll(session, creator.createQuery(), creator.getParameterValues());
        Set<String> deferred = creator.getDeferredCollectionFetches();
        if (deferred.isEmpty()) {
            return results;
        }
        // the cursor loads the collections that the query leaves to be loaded after it as it returns each row, as
        // list loads them before it returns its results
        return Proxy.newProxyInstance(ScrollableResults.class.getClassLoader(), new Class<?>[] {ScrollableResults.class},
                (proxy, method, args) -> {
                    if ("equals".equals(method.getName()) && args != null && args.length == 1) {
                        // the cursor is the one that the caller holds, not the one that it reads from
                        return proxy == args[0];
                    }
                    Object value;
                    try {
                        value = method.invoke(results, args);
                    }
                    catch (InvocationTargetException e) {
                        throw e.getTargetException();
                    }
                    if ("get".equals(method.getName())) {
                        initializeDeferredCollections(session, Collections.singletonList(value), deferred);
                    }
                    return value;
                });
    }

    private Session getCurrentSession() {
        return getSessionFactory().getCurrentSession();
    }

    private SessionFactory getSessionFactory() {
        return ((IHibernateTemplate) session.getNativeInterface()).getSessionFactory();
    }

    public HibernateCriteriaBuilder getCriteriaBuilder() {
        return getSessionFactory().getCriteriaBuilder();
    }

    @Override
    protected List executeQuery(PersistentEntity entity, Junction criteria) {
        return list();
    }

    protected String calculatePropertyName(String property) {
        if (alias == null) {
            return property;
        }
        return alias + '.' + property;
    }

    protected String generateAlias(String associationName) {
        return calculatePropertyName(associationName) + calculatePropertyName(ALIAS) + aliasCount++;
    }

    public Query in(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.inList(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public void setTimeout(Integer timeout) {
        settings = new HibernateQuerySettings(settings.fetchSize(), timeout, settings.readOnly(), settings.flushMode());
    }

    public void setHibernateFlushMode(FlushMode flushMode) {
        settings = new HibernateQuerySettings(settings.fetchSize(), settings.timeout(), settings.readOnly(),
                GrailsQueryFlushMode.mapToHibernateQueryFlushMode(flushMode));
    }

    public void setReadOnly(Boolean readOnly) {
        settings = new HibernateQuerySettings(settings.fetchSize(), settings.timeout(), readOnly, settings.flushMode());
    }

    /**
     * Applies the Hibernate settings of a GORM query arguments map: {@code fetchSize}, {@code timeout},
     * {@code readOnly} and {@code flushMode}. Settings absent from the map keep their current value.
     *
     * @param arguments the query arguments, may be {@code null}
     * @throws IllegalArgumentException when a numeric argument cannot be converted
     */
    @Override
    public void setArguments(Map arguments) {
        settings = settings.with(arguments);
    }

    public DetachedCriteria<?> getHibernateCriteria() {
        return detachedCriteria;
    }

    public Query notIn(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.notIn(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query exists(QueryableCriteria<?> subquery) {
        detachedCriteria.exists(subquery);
        return this;
    }

    public Query notExits(QueryableCriteria<?> subquery) {
        detachedCriteria.notExists(subquery);
        return this;
    }

    public Query gtAll(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.gtAll(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query geAll(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.geAll(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query ltAll(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.ltAll(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query leAll(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.leAll(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query gtSome(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.gtSome(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query geSome(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.geSome(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query ltSome(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.ltSome(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query leSome(String propertyName, QueryableCriteria<?> subquery) {
        detachedCriteria.leSome(calculatePropertyName(propertyName), subquery);
        return this;
    }

    public Query eqAll(String propertyName, QueryableCriteria propertyValue) {
        detachedCriteria.eqAll(calculatePropertyName(propertyName), propertyValue);
        return this;
    }

    public Query ne(String propertyName, Object propertyValue) {
        detachedCriteria.ne(calculatePropertyName(propertyName), propertyValue);
        return this;
    }

    public Query eqProperty(String propertyName, String otherPropertyName) {
        detachedCriteria.eqProperty(calculatePropertyName(propertyName), otherPropertyName);
        return this;
    }

    public Query neProperty(String propertyName, String otherPropertyName) {
        detachedCriteria.neProperty(calculatePropertyName(propertyName), otherPropertyName);
        return this;
    }

    public Query gtProperty(String propertyName, String otherPropertyName) {
        detachedCriteria.gtProperty(calculatePropertyName(propertyName), otherPropertyName);
        return this;
    }

    public Query geProperty(String propertyName, String otherPropertyName) {
        detachedCriteria.geProperty(calculatePropertyName(propertyName), otherPropertyName);
        return this;
    }

    public Query ltProperty(String propertyName, String otherPropertyName) {
        detachedCriteria.ltProperty(calculatePropertyName(propertyName), otherPropertyName);
        return this;
    }

    public Query leProperty(String propertyName, String otherPropertyName) {
        detachedCriteria.leProperty(calculatePropertyName(propertyName), otherPropertyName);
        return this;
    }

    public Query sizeEq(String propertyName, int size) {
        detachedCriteria.sizeEq(calculatePropertyName(propertyName), size);
        return this;
    }

    public Query sizeGt(String propertyName, int size) {
        detachedCriteria.sizeGt(calculatePropertyName(propertyName), size);
        return this;
    }

    public Query sizeGe(String propertyName, int size) {
        detachedCriteria.sizeGe(calculatePropertyName(propertyName), size);
        return this;
    }

    public Query sizeLe(String propertyName, int size) {
        detachedCriteria.sizeLe(calculatePropertyName(propertyName), size);
        return this;
    }

    public Query sizeLt(String propertyName, int size) {
        detachedCriteria.sizeLt(calculatePropertyName(propertyName), size);
        return this;
    }

    protected JpaProjectionList jpaProjectionList;

    @Override
    public ProjectionList projections() {
        return jpaProjectionList;
    }

    protected class JpaProjectionList extends ProjectionList {

        @Override
        public ProjectionList add(Projection p) {
            super.add(p);
            return this;
        }

        @Override
        public org.grails.datastore.mapping.query.api.ProjectionList countDistinct(String property) {
            add(Projections.countDistinct(property));
            return this;
        }

        @Override
        public org.grails.datastore.mapping.query.api.ProjectionList distinct(String property) {
            add(Projections.distinct(property));
            return this;
        }

        @Override
        public org.grails.datastore.mapping.query.api.ProjectionList rowCount() {
            return count();
        }

        @Override
        public ProjectionList id() {
            add(Projections.id());
            return this;
        }

        @Override
        public ProjectionList count() {
            add(Projections.count());
            return this;
        }

        @Override
        public ProjectionList property(String name) {
            add(Projections.property(name));
            return this;
        }

        @Override
        public ProjectionList sum(String name) {
            add(Projections.sum(name));
            return this;
        }

        @Override
        public ProjectionList min(String name) {
            add(Projections.min(name));
            return this;
        }

        @Override
        public ProjectionList max(String name) {
            add(Projections.max(name));
            return this;
        }

        @Override
        public ProjectionList avg(String name) {
            add(Projections.avg(name));
            return this;
        }

        @Override
        public ProjectionList distinct() {
            add(Projections.distinct());
            return this;
        }
    }

    public Query sizeNe(String propertyName, int size) {
        detachedCriteria.sizeNe(calculatePropertyName(propertyName), size);
        return this;
    }

    @Override
    public Query maxResults(int maxResults) {
        this.max = maxResults;
        return this;
    }

    public Query distinct() {
        projections.add(Projections.distinct());
        return this;
    }

    @Override
    @SuppressWarnings({
        "PMD.CloneThrowsCloneNotSupportedException",
        "CloneDoesntCallSuperClone" // intentional: constructs a fresh instance via the session template
        // to avoid shallow-copying the live Session and DetachedCriteria state
    })
    public HibernateQuery clone() {
        final HibernateSession hibernateSession = (HibernateSession) getSession();
        final GrailsHibernateTemplate hibernateTemplate =
                (GrailsHibernateTemplate) hibernateSession.getNativeInterface();
        return (HibernateQuery)
                hibernateTemplate.execute((GrailsHibernateTemplate.HibernateCallback<Object>) session -> {
                    HibernateQuery hibernateQuery = new HibernateQuery(hibernateSession, (GrailsHibernatePersistentEntity) entity);
                    if (this.max != null && this.max > 0) {
                        hibernateQuery.max(this.max);
                    }
                    if (this.offset != null && this.offset > 0) {
                        hibernateQuery.offset(this.offset);
                    }
                    hibernateQuery.setDetachedCriteria(this.detachedCriteria.clone());
                    hibernateQuery.aliases.addAll(this.aliases);
                    // the copy runs the count behind the total of a page, which has to read the data the page read: the flush
                    // mode and the timeout that the query arguments gave belong to it too
                    hibernateQuery.settings = new HibernateQuerySettings(null, this.settings.timeout(), null, this.settings.flushMode());
                    hibernateQuery.criteriaQueryBlocks.addAll(this.criteriaQueryBlocks);
                    hibernateQuery.joinTypesReplacedByAlias.addAll(this.joinTypesReplacedByAlias);
                    hibernateQuery.junctionInnerJoins.addAll(this.junctionInnerJoins);
                    hibernateQuery.rowForEachElement = this.rowForEachElement;
                    hibernateQuery.sortedByUpperCase = this.sortedByUpperCase;
                    hibernateQuery.comparedAsStatement = this.comparedAsStatement;
                    hibernateQuery.clearedOrders.addAll(this.clearedOrders);
                    hibernateQuery.listSelectsProperties =
                            !this.projections.getProjectionList().stream().allMatch(Query.DistinctProjection.class::isInstance);

                    return hibernateQuery;
                });
    }

    /**
     * Whether a query rejects the criterion, or one nested in it, for comparing with {@code null}. Only {@code ne} and
     * {@code in} accept one. A bulk statement binds it, as it does the criteria object of an ordering comparison.
     */
    @Internal
    public static boolean rejectsNull(Query.Criterion criterion) {
        if (criterion instanceof Query.Junction junction) {
            return junction.getCriteria().stream().anyMatch(HibernateQuery::rejectsNull);
        }
        if (criterion instanceof QueryableCriteria<?> association) {
            return rejectsNull(association);
        }
        if (criterion instanceof Query.Between between) {
            return between.getFrom() == null || between.getTo() == null;
        }
        if (criterion instanceof Query.Exists exists) {
            return rejectsNull(exists.getSubquery());
        }
        if (criterion instanceof Query.NotExists notExists) {
            return rejectsNull(notExists.getSubquery());
        }
        if (!(criterion instanceof Query.PropertyCriterion property) || criterion instanceof Query.NotEquals ||
                criterion instanceof Query.In) {
            return false;
        }
        Object value = property.getValue();
        return value == null || value instanceof QueryableCriteria<?> subquery && rejectsNull(subquery);
    }

    /**
     * Whether a query rejects a criterion of the criteria for comparing with {@code null}.
     */
    @Internal
    public static boolean rejectsNull(QueryableCriteria<?> criteria) {
        if (criteria == null) {
            return false;
        }
        for (Object criterion : criteria.getCriteria()) {
            if (criterion instanceof Query.Criterion nested && rejectsNull(nested)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the projection of a subquery is known to select something else than text, as a count, an average or a
     * property of another type does.
     */
    @Internal
    public static boolean selectsNoText(QueryableCriteria<?> criteria) {
        for (Object projection : criteria.getProjections()) {
            if (projection instanceof Query.CountProjection || projection instanceof Query.CountDistinctProjection ||
                    projection instanceof Query.AvgProjection) {
                return true;
            }
            PersistentEntity selected = criteria.getPersistentEntity();
            PersistentProperty<?> property = null;
            if (projection instanceof Query.IdProjection) {
                property = selected.getIdentity();
            }
            else if (projection instanceof Query.PropertyProjection named) {
                // a projection can name a property of an association, as 'club.id'
                for (String name : named.getPropertyName().split("\\.")) {
                    property = selected == null ? null : selected.getPropertyByName(name);
                    selected = property instanceof Association<?> association ? association.getAssociatedEntity() : null;
                }
            }
            return property != null && property.getType() != String.class;
        }
        return false;
    }
}
