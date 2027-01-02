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

import java.beans.PropertyDescriptor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import groovy.lang.Closure;
import groovy.lang.DelegatesTo;
import groovy.lang.GroovyObjectSupport;
import groovy.lang.MetaClass;
import groovy.lang.MetaMethod;
import groovy.lang.MissingMethodException;

import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;

import org.hibernate.Criteria;
import org.hibernate.FetchMode;
import org.hibernate.LockMode;
import org.hibernate.Metamodel;
import org.hibernate.QueryException;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.TypeHelper;
import org.hibernate.criterion.AggregateProjection;
import org.hibernate.criterion.CountProjection;
import org.hibernate.criterion.CriteriaSpecification;
import org.hibernate.criterion.Criterion;
import org.hibernate.criterion.IdentifierProjection;
import org.hibernate.criterion.Junction;
import org.hibernate.criterion.Order;
import org.hibernate.criterion.Projection;
import org.hibernate.criterion.ProjectionList;
import org.hibernate.criterion.Projections;
import org.hibernate.criterion.Property;
import org.hibernate.criterion.PropertyProjection;
import org.hibernate.criterion.Restrictions;
import org.hibernate.criterion.SimpleExpression;
import org.hibernate.criterion.Subqueries;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.internal.CriteriaImpl;
import org.hibernate.metadata.ClassMetadata;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.persister.entity.PropertyMapping;
import org.hibernate.transform.ResultTransformer;
import org.hibernate.type.CompositeType;
import org.hibernate.type.ManyToOneType;
import org.hibernate.type.Type;

import org.springframework.beans.BeanUtils;
import org.springframework.core.convert.ConversionService;

import org.grails.datastore.gorm.GormEnhancer;
import org.grails.datastore.gorm.finders.DynamicFinder;
import org.grails.datastore.mapping.core.Datastore;
import org.grails.datastore.mapping.core.connections.ConnectionSource;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.model.types.ToOne;
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.BuildableCriteria;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.datastore.mapping.reflect.NameUtils;
import org.grails.orm.hibernate.AbstractHibernateDatastore;
import org.grails.orm.hibernate.cfg.GrailsDomainBinder;
import org.grails.orm.hibernate.cfg.GrailsHibernateUtil;
import org.grails.orm.hibernate.cfg.HibernateMappingContext;
import org.grails.orm.hibernate.cfg.Mapping;

/**
 * Abstract super class for sharing code between Hibernate 3 and 4 implementations of HibernateCriteriaBuilder
 *
 * @author Graeme Rocher
 * @since 3.0.7
 */
public abstract class AbstractHibernateCriteriaBuilder extends GroovyObjectSupport implements org.grails.datastore.mapping.query.api.BuildableCriteria, org.grails.datastore.mapping.query.api.ProjectionList {

    public static final String AND = "and"; // builder
    public static final String IS_NULL = "isNull"; // builder
    public static final String IS_NOT_NULL = "isNotNull"; // builder
    public static final String NOT = "not"; // builder
    public static final String OR = "or"; // builder
    public static final String ID_EQUALS = "idEq"; // builder
    public static final String IS_EMPTY = "isEmpty"; //builder
    public static final String IS_NOT_EMPTY = "isNotEmpty"; //builder
    public static final String RLIKE = "rlike"; //method
    public static final String BETWEEN = "between"; //method
    public static final String EQUALS = "eq"; //method
    public static final String EQUALS_PROPERTY = "eqProperty"; //method
    public static final String GREATER_THAN = "gt"; //method
    public static final String GREATER_THAN_PROPERTY = "gtProperty"; //method
    public static final String GREATER_THAN_OR_EQUAL = "ge"; //method
    public static final String GREATER_THAN_OR_EQUAL_PROPERTY = "geProperty"; //method
    public static final String ILIKE = "ilike"; //method
    public static final String IN = "in"; //method
    public static final String LESS_THAN = "lt"; //method
    public static final String LESS_THAN_PROPERTY = "ltProperty"; //method
    public static final String LESS_THAN_OR_EQUAL = "le"; //method
    public static final String LESS_THAN_OR_EQUAL_PROPERTY = "leProperty"; //method
    public static final String LIKE = "like"; //method
    public static final String NOT_EQUAL = "ne"; //method
    public static final String NOT_EQUAL_PROPERTY = "neProperty"; //method
    public static final String SIZE_EQUALS = "sizeEq"; //method
    public static final String ORDER_DESCENDING = "desc";
    public static final String ORDER_ASCENDING = "asc";
    protected static final String ROOT_DO_CALL = "doCall";
    protected static final String ROOT_CALL = "call";
    protected static final String LIST_CALL = "list";
    protected static final String LIST_DISTINCT_CALL = "listDistinct";
    protected static final String COUNT_CALL = "count";
    protected static final String GET_CALL = "get";
    protected static final String SCROLL_CALL = "scroll";
    protected static final String SET_RESULT_TRANSFORMER_CALL = "setResultTransformer";
    protected static final String PROJECTIONS = "projections";

    protected SessionFactory sessionFactory;
    protected Session hibernateSession;
    protected Class<?> targetClass;
    protected Criteria criteria;
    protected MetaClass criteriaMetaClass;
    protected boolean uniqueResult = false;
    protected List<LogicalExpression> logicalExpressionStack = new ArrayList<>();
    protected List<String> associationStack = new ArrayList<>();
    protected boolean participate;
    protected boolean scroll;
    protected boolean count;
    protected ProjectionList projectionList = Projections.projectionList();
    protected List<String> aliasStack = new ArrayList<>();
    // true inside a block over a collection of basic values, where 'elements' names the value and not a property of the owner
    private boolean basicCollectionBlock;
    protected List<Criteria> aliasInstanceStack = new ArrayList<>();
    protected Map<String, String> aliasMap = new HashMap<>();
    /** The aliases of association blocks that are branches of an "or", which join the association with a left join. */
    private final Set<String> leftBlockAliases = new HashSet<>();
    /** What the blocks that use those joins require, until the join types that the query requests are known. */
    private final List<AssociationRequirement> associationRequirements = new ArrayList<>();
    /**
     * The join types requested with {@link #join(String, JoinType)}, by association path. They are
     * applied once the criteria are built, see {@link #applyRequestedJoinTypes()}.
     */
    private final Map<String, JoinType> requestedJoinTypes = new LinkedHashMap<>();
    /**
     * The join types that a fetch mode replaced, by association path. They are kept for the join that
     * the criteria make for the association, see {@link #applyRequestedJoinTypes()}, and the fetch
     * mode takes precedence over the outer join that a left join requested below the association
     * implies for the join of a sort, see {@link #isRequestedLeftSortJoin(String)}.
     */
    private final Map<String, JoinType> supersededJoinTypes = new LinkedHashMap<>();
    /**
     * The orders that the criteria request, in the order of the requests. They are added once the
     * criteria are built, see {@link #applyRequestedOrders()}.
     */
    private final List<RequestedOrder> requestedOrders = new ArrayList<>();
    protected static final String ALIAS = "_alias";
    protected ResultTransformer resultTransformer;
    protected int aliasCount;
    protected boolean paginationEnabledList = false;
    protected List<Order> orderEntries;
    protected ConversionService conversionService;
    protected int defaultFlushMode;
    protected AbstractHibernateDatastore datastore;

    @SuppressWarnings("rawtypes")
    public AbstractHibernateCriteriaBuilder(Class targetClass, SessionFactory sessionFactory) {
        this.targetClass = targetClass;
        this.sessionFactory = sessionFactory;
    }

    @SuppressWarnings("rawtypes")
    public AbstractHibernateCriteriaBuilder(Class targetClass, SessionFactory sessionFactory, boolean uniqueResult) {
        this.targetClass = targetClass;
        this.sessionFactory = sessionFactory;
        this.uniqueResult = uniqueResult;
    }

    public void setDatastore(AbstractHibernateDatastore datastore) {
        this.datastore = datastore;
        if (datastore.getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            PersistentEntity entity = datastore.getMappingContext().getPersistentEntity(targetClass.getName());
            if (entity != null) {
                datastore.enableMultiTenancyFilter(entity);
            }
        }
    }

    public void setConversionService(ConversionService conversionService) {
        this.conversionService = conversionService;
    }

    /**
     * A projection that selects a property name
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList property(String propertyName) {
        return property(propertyName, null);
    }

    /**
     * A projection that selects a property name
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList property(String propertyName, String alias) {
        final PropertyProjection propertyProjection = Projections.property(calculatePropertyName(propertyName));
        addProjectionToList(propertyProjection, alias);
        return this;
    }

    /**
     * Adds a projection to the projectList for the given alias
     *
     * @param propertyProjection The projection
     * @param alias The alias
     */
    protected void addProjectionToList(Projection propertyProjection, String alias) {
        if (alias != null) {
            projectionList.add(propertyProjection, alias);
        }
        else {
            projectionList.add(propertyProjection);
        }
    }

    /**
     * Adds a sql projection to the criteria
     *
     * @param sql SQL projecting a single value
     * @param columnAlias column alias for the projected value
     * @param type the type of the projected value
     */
    protected void sqlProjection(String sql, String columnAlias, Type type) {
        sqlProjection(sql, Collections.singletonList(columnAlias), Collections.singletonList(type));
    }

    /**
     * Adds a sql projection to the criteria
     *
     * @param sql SQL projecting
     * @param columnAliases List of column aliases for the projected values
     * @param types List of types for the projected values
     */
    protected void sqlProjection(String sql, List<String> columnAliases, List<Type> types) {
        projectionList.add(Projections.sqlProjection(sql, columnAliases.toArray(new String[columnAliases.size()]), types.toArray(new Type[types.size()])));
    }

    /**
     * Adds a sql projection to the criteria
     *
     * @param sql SQL projecting
     * @param groupBy group by clause
     * @param columnAliases List of column aliases for the projected values
     * @param types List of types for the projected values
     */
    protected void sqlGroupProjection(String sql, String groupBy, List<String> columnAliases, List<Type> types) {
        projectionList.add(Projections.sqlGroupProjection(sql, groupBy, columnAliases.toArray(new String[columnAliases.size()]), types.toArray(new Type[types.size()])));
    }

    /**
     * A projection that selects a distince property name
     * @param propertyName The property name
     */
    public org.grails.datastore.mapping.query.api.ProjectionList distinct(String propertyName) {
        distinct(propertyName, null);
        return this;
    }

    /**
     * A projection that selects a distince property name
     * @param propertyName The property name
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList distinct(String propertyName, String alias) {
        final Projection proj = Projections.distinct(Projections.property(calculatePropertyName(propertyName)));
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * A distinct projection that takes a list
     *
     * @param propertyNames The list of distince property names
     */
    @SuppressWarnings("rawtypes")
    public org.grails.datastore.mapping.query.api.ProjectionList distinct(Collection propertyNames) {
        return distinct(propertyNames, null);
    }

    /**
     * A distinct projection that takes a list
     *
     * @param propertyNames The list of distince property names
     * @param alias The alias to use
     */
    @SuppressWarnings("rawtypes")
    public org.grails.datastore.mapping.query.api.ProjectionList distinct(Collection propertyNames, String alias) {
        ProjectionList list = Projections.projectionList();
        for (Object o : propertyNames) {
            list.add(Projections.property(calculatePropertyName(o.toString())));
        }
        final Projection proj = Projections.distinct(list);
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * Adds a projection that allows the criteria to return the property average value
     *
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList avg(String propertyName) {
        return avg(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to return the property average value
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList avg(String propertyName, String alias) {
        final AggregateProjection aggregateProjection = Projections.avg(calculatePropertyName(propertyName));
        addProjectionToList(aggregateProjection, alias);
        return this;
    }

    /**
     * Use a join query
     *
     * @param associationPath The path of the association
     */
    public BuildableCriteria join(String associationPath) {
        criteria.setFetchMode(calculatePropertyName(associationPath), FetchMode.JOIN);
        supersedeJoinType(getRequestedJoinPath(associationPath));
        return this;
    }

    /**
     * Use a join query with the given type of join
     *
     * @param property The path of the association
     * @param joinType The type of join
     */
    public BuildableCriteria join(String property, JoinType joinType) {
        criteria.setFetchMode(calculatePropertyName(property), FetchMode.JOIN);
        requestedJoinTypes.put(getRequestedJoinPath(property), joinType);
        supersededJoinTypes.remove(getRequestedJoinPath(property));
        return this;
    }

    /**
     * Replaces a join type that was requested for an association with the fetch mode that is now
     * requested for it. The fetch mode decides how the association is fetched, so the join type no
     * longer joins the association by itself, but the join that the criteria make for the association
     * keeps it, as it does in a where query.
     *
     * @param associationPath The path of the association from the queried class
     */
    private void supersedeJoinType(String associationPath) {
        JoinType joinType = requestedJoinTypes.remove(associationPath);
        if (joinType != null) {
            supersededJoinTypes.put(associationPath, joinType);
        }
    }

    /**
     * Returns the path from the queried class of an association that a join or a fetch mode is
     * requested for, which is relative to the association that the criteria are being built for.
     */
    private String getRequestedJoinPath(String property) {
        String associationPath = getAssociationPath();
        return associationPath.isEmpty() ? property : associationPath + '.' + property;
    }

    /**
     * Applies the join types requested with {@link #join(String, JoinType)}. This happens once the
     * criteria are built, so that the requested type also applies to a join created by a block or alias.
     * A join type that a fetch mode replaced is applied only to such a join, so it is applied before the
     * requested join types make joins of their own.
     */
    private void applyRequestedJoinTypes() {
        for (AssociationRequirement requirement : associationRequirements) {
            requirement.apply(requestedJoinTypes);
            requirement.apply(supersededJoinTypes);
        }
        associationRequirements.clear();
        for (Map.Entry<String, JoinType> supersededJoinType : supersededJoinTypes.entrySet()) {
            GrailsHibernateUtil.applyJoinTypeToExistingJoin(criteria, supersededJoinType.getKey(), supersededJoinType.getValue());
        }
        for (Map.Entry<String, JoinType> requestedJoinType : requestedJoinTypes.entrySet()) {
            GrailsHibernateUtil.applyJoinType(datastore, targetClass, criteria, requestedJoinType.getKey(), requestedJoinType.getValue());
        }
    }

    /**
     * Applies the {@code fetch} argument of a list call, which replaces what the criteria request
     * for the same associations. The other arguments are applied once the orders of the criteria
     * are added. The fetch argument is applied before that, so that an order by a property of an
     * association uses the join type, and keeps the fetch, that the argument requests for the
     * association.
     *
     * @param arguments The arguments of the list call
     * @return The arguments that are left to apply
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private Map applyFetchArgument(Map arguments) {
        Object fetch = arguments.get(HibernateQueryConstants.ARGUMENT_FETCH);
        if (!(fetch instanceof Map)) {
            return arguments;
        }
        for (Object entry : ((Map) fetch).entrySet()) {
            String associationPath = (String) ((Map.Entry) entry).getKey();
            Object fetchValue = ((Map.Entry) entry).getValue();
            if (fetchValue instanceof JoinType) {
                requestedJoinTypes.put(associationPath, (JoinType) fetchValue);
                supersededJoinTypes.remove(associationPath);
            }
            else {
                criteria.setFetchMode(associationPath, GrailsHibernateUtil.getFetchMode(fetchValue));
                supersedeJoinType(associationPath);
            }
        }
        Map remaining = new HashMap(arguments);
        remaining.remove(HibernateQueryConstants.ARGUMENT_FETCH);
        return remaining;
    }

    /**
     * Whether a pessimistic lock should be obtained.
     *
     * @param shouldLock True if it should
     */
    public void lock(boolean shouldLock) {
        String lastAlias = getLastAlias();

        if (shouldLock) {
            if (lastAlias != null) {
                criteria.setLockMode(lastAlias, LockMode.PESSIMISTIC_WRITE);
            }
            else {
                criteria.setLockMode(LockMode.PESSIMISTIC_WRITE);
            }
        }
        else {
            if (lastAlias != null) {
                criteria.setLockMode(lastAlias, LockMode.NONE);
            }
            else {
                criteria.setLockMode(LockMode.NONE);
            }
        }
    }

    /**
     * Use a select query
     *
     * @param associationPath The path of the association
     */
    public BuildableCriteria select(String associationPath) {
        criteria.setFetchMode(calculatePropertyName(associationPath), FetchMode.SELECT);
        supersedeJoinType(getRequestedJoinPath(associationPath));
        return this;
    }

    /**
     * Whether to use the query cache
     * @param shouldCache True if the query should be cached
     */
    public BuildableCriteria cache(boolean shouldCache) {
        cacheAsked = true;
        criteria.setCacheable(shouldCache);
        return this;
    }

    /** Whether the closure of the query asked for a cache setting, with {@code cache(boolean)} or {@code setCacheable}. */
    protected boolean cacheAsked;

    /**
     * Whether to check for changes on the objects loaded
     * @param readOnly True to disable dirty checking
     */
    public BuildableCriteria readOnly(boolean readOnly) {
        criteria.setReadOnly(readOnly);
        return this;
    }

    /**
     * Calculates the property name including any alias paths
     *
     * @param propertyName The property name
     * @return The calculated property name
     */
    protected String calculatePropertyName(String propertyName) {
        String lastAlias = getLastAlias();
        if (lastAlias != null) {
            return lastAlias + '.' + propertyName;
        }

        return propertyName;
    }

    private String subqueryPropertyName(String propertyName) {
        return basicCollectionBlock ? calculatePropertyName(propertyName) : propertyName;
    }

    private String getLastAlias() {
        if (aliasStack.size() > 0) {
            return aliasStack.get(aliasStack.size() - 1).toString();
        }
        return null;
    }

    public Class<?> getTargetClass() {
        return targetClass;
    }

    /**
     * Calculates the property value, converting GStrings if necessary
     *
     * @param propertyValue The property value
     * @return The calculated property value
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    protected Object calculatePropertyValue(Object propertyValue) {
        if (propertyValue instanceof CharSequence) {
            return propertyValue.toString();
        }
        if (propertyValue instanceof QueryableCriteria) {
            propertyValue = convertToHibernateCriteria((QueryableCriteria<?>) propertyValue);
        }
        else if (propertyValue instanceof Closure) {
            propertyValue = convertToHibernateCriteria(
                    new grails.gorm.DetachedCriteria(targetClass).build((Closure<?>) propertyValue));
        }
        return propertyValue;
    }

    protected abstract org.hibernate.criterion.DetachedCriteria convertToHibernateCriteria(QueryableCriteria<?> queryableCriteria);

    /**
     * Adds a projection that allows the criteria to return the property count
     *
     * @param propertyName The name of the property
     */
    public void count(String propertyName) {
        count(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to return the property count
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public void count(String propertyName, String alias) {
        final CountProjection proj = Projections.count(calculatePropertyName(propertyName));
        addProjectionToList(proj, alias);
    }

    public org.grails.datastore.mapping.query.api.ProjectionList id() {
        final IdentifierProjection proj = Projections.id();
        addProjectionToList(proj, null);
        return this;
    }

    public org.grails.datastore.mapping.query.api.ProjectionList count() {
        return rowCount();
    }

    /**
     * Adds a projection that allows the criteria to return the distinct property count
     *
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList countDistinct(String propertyName) {
        return countDistinct(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to return the distinct property count
     *
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList groupProperty(String propertyName) {
        groupProperty(propertyName, null);
        return this;
    }

    public org.grails.datastore.mapping.query.api.ProjectionList distinct() {
        criteria.setResultTransformer(Criteria.DISTINCT_ROOT_ENTITY);
        return this;
    }

    /**
     * Adds a projection that allows the criteria to return the distinct property count
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList countDistinct(String propertyName, String alias) {
        final CountProjection proj = Projections.countDistinct(calculatePropertyName(propertyName));
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * Adds a projection that allows the criteria's result to be grouped by a property
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList groupProperty(String propertyName, String alias) {
        final PropertyProjection proj = Projections.groupProperty(calculatePropertyName(propertyName));
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * Adds a projection that allows the criteria to retrieve a  maximum property value
     *
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList max(String propertyName) {
        return max(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to retrieve a  maximum property value
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList max(String propertyName, String alias) {
        final AggregateProjection proj = Projections.max(calculatePropertyName(propertyName));
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * Adds a projection that allows the criteria to retrieve a  minimum property value
     *
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList min(String propertyName) {
        return min(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to retrieve a  minimum property value
     *
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList min(String propertyName, String alias) {
        final AggregateProjection aggregateProjection = Projections.min(calculatePropertyName(propertyName));
        addProjectionToList(aggregateProjection, alias);
        return this;
    }

    /**
     * Adds a projection that allows the criteria to return the row count
     *
     */
    public org.grails.datastore.mapping.query.api.ProjectionList rowCount() {
        return rowCount(null);
    }

    /**
     * Adds a projection that allows the criteria to return the row count
     *
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList rowCount(String alias) {
        final Projection proj = Projections.rowCount();
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * Adds a projection that allows the criteria to retrieve the sum of the results of a property
     *
     * @param propertyName The name of the property
     */
    public org.grails.datastore.mapping.query.api.ProjectionList sum(String propertyName) {
        return sum(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to retrieve the sum of the results of a property
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public org.grails.datastore.mapping.query.api.ProjectionList sum(String propertyName, String alias) {
        final AggregateProjection proj = Projections.sum(calculatePropertyName(propertyName));
        addProjectionToList(proj, alias);
        return this;
    }

    /**
     * Sets the fetch mode of an associated path
     *
     * @param associationPath The name of the associated path
     * @param fetchMode The fetch mode to set
     */
    public void fetchMode(String associationPath, FetchMode fetchMode) {
        if (criteria != null) {
            criteria.setFetchMode(associationPath, fetchMode);
            supersedeJoinType(associationPath);
        }
    }

    /**
     * Sets the resultTransformer.
     * @param transformer The result transformer to use.
     */
    public void resultTransformer(ResultTransformer transformer) {
        if (criteria == null) {
            throwRuntimeException(new IllegalArgumentException("Call to [resultTransformer] not supported here"));
        }
        resultTransformer = transformer;
    }

    /**
     * Join an association, assigning an alias to the joined association.
     *
     * Functionally equivalent to createAlias(String, String, int) using
     * CriteriaSpecificationINNER_JOIN for the joinType.
     *
     * @param associationPath A dot-seperated property path
     * @param alias The alias to assign to the joined association (for later reference).
     *
     * @return this (for method chaining)
     * #see {@link #createAlias(String, String, int)}
     * @throws org.hibernate.HibernateException Indicates a problem creating the sub criteria
     */
    public Criteria createAlias(String associationPath, String alias) {
        aliasMap.put(getWholeAssociationPath(associationPath), alias);
        return criteria.createAlias(associationPath, alias);
    }

    /**
     * Returns the path of an association from the queried class. The path that an alias is created
     * with can start with the alias of another join.
     *
     * @param associationPath The path that the alias is created with
     * @return The path from the queried class
     */
    protected String getWholeAssociationPath(String associationPath) {
        int firstDotPos = associationPath.indexOf('.');
        if (firstDotPos > 0) {
            String qualifier = associationPath.substring(0, firstDotPos);
            for (Map.Entry<String, String> aliased : aliasMap.entrySet()) {
                if (qualifier.equals(aliased.getValue())) {
                    return aliased.getKey() + associationPath.substring(firstDotPos);
                }
            }
        }
        return associationPath;
    }

    /**
     * Creates a Criterion that compares to class properties for equality
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria eqProperty(String propertyName, String otherPropertyName) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [eqProperty] with propertyName [" +
                    propertyName + "] and other property name [" + otherPropertyName + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        otherPropertyName = calculatePropertyName(otherPropertyName);
        addToCriteria(Restrictions.eqProperty(propertyName, otherPropertyName));
        return this;
    }

    /**
     * Creates a Criterion that compares to class properties for !equality
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria neProperty(String propertyName, String otherPropertyName) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [neProperty] with propertyName [" +
                    propertyName + "] and other property name [" + otherPropertyName + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        otherPropertyName = calculatePropertyName(otherPropertyName);
        addToCriteria(Restrictions.neProperty(propertyName, otherPropertyName));
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is greater than the second property
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria gtProperty(String propertyName, String otherPropertyName) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [gtProperty] with propertyName [" +
                    propertyName + "] and other property name [" + otherPropertyName + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        otherPropertyName = calculatePropertyName(otherPropertyName);
        addToCriteria(Restrictions.gtProperty(propertyName, otherPropertyName));
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is greater than or equal to the second property
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria geProperty(String propertyName, String otherPropertyName) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [geProperty] with propertyName [" +
                    propertyName + "] and other property name [" + otherPropertyName + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        otherPropertyName = calculatePropertyName(otherPropertyName);
        addToCriteria(Restrictions.geProperty(propertyName, otherPropertyName));
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is less than the second property
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria ltProperty(String propertyName, String otherPropertyName) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [ltProperty] with propertyName [" +
                    propertyName + "] and other property name [" + otherPropertyName + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        otherPropertyName = calculatePropertyName(otherPropertyName);
        addToCriteria(Restrictions.ltProperty(propertyName, otherPropertyName));
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is less than or equal to the second property
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria leProperty(String propertyName, String otherPropertyName) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [leProperty] with propertyName [" +
                    propertyName + "] and other property name [" + otherPropertyName + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        otherPropertyName = calculatePropertyName(otherPropertyName);
        addToCriteria(Restrictions.leProperty(propertyName, otherPropertyName));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria allEq(Map<String, Object> propertyValues) {
        addToCriteria(Restrictions.allEq(propertyValues));
        return this;
    }

    /**
     * Creates a subquery criterion that ensures the given property is equal to all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public org.grails.datastore.mapping.query.api.Criteria eqAll(String propertyName, Closure<?> propertyValue) {
        return eqAll(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public org.grails.datastore.mapping.query.api.Criteria gtAll(String propertyName, Closure<?> propertyValue) {
        return gtAll(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public org.grails.datastore.mapping.query.api.Criteria ltAll(String propertyName, Closure<?> propertyValue) {
        return ltAll(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public org.grails.datastore.mapping.query.api.Criteria geAll(String propertyName, Closure<?> propertyValue) {
        return geAll(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public org.grails.datastore.mapping.query.api.Criteria leAll(String propertyName, Closure<?> propertyValue) {
        return leAll(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is equal to all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria eqAll(String propertyName,
                                                                 @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).eqAll(convertToHibernateCriteria(propertyValue)));
        return this;
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria gtAll(String propertyName,
                                                                 @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).gtAll(convertToHibernateCriteria(propertyValue)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria gtSome(String propertyName, QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).gtSome(convertToHibernateCriteria(propertyValue)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria gtSome(String propertyName, Closure<?> propertyValue) {
        return gtSome(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria geSome(String propertyName, QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).geSome(convertToHibernateCriteria(propertyValue)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria geSome(String propertyName, Closure<?> propertyValue) {
        return geSome(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria ltSome(String propertyName, QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).ltSome(convertToHibernateCriteria(propertyValue)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria ltSome(String propertyName, Closure<?> propertyValue) {
        return ltSome(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria leSome(String propertyName, QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).leSome(convertToHibernateCriteria(propertyValue)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria leSome(String propertyName, Closure<?> propertyValue) {
        return leSome(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(propertyValue));
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria in(String propertyName, QueryableCriteria<?> subquery) {
        return inList(propertyName, subquery);
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria inList(String propertyName, QueryableCriteria<?> subquery) {
        addToCriteria(Property.forName(subqueryPropertyName(propertyName)).in(convertToHibernateCriteria(subquery)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria in(String propertyName, Closure<?> subquery) {
        return inList(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(subquery));
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria inList(String propertyName, Closure<?> subquery) {
        return inList(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(subquery));
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria notIn(String propertyName, QueryableCriteria<?> subquery) {
        addToCriteria(Property.forName(subqueryPropertyName(propertyName)).notIn(convertToHibernateCriteria(subquery)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria notIn(String propertyName, Closure<?> subquery) {
        return notIn(propertyName, new grails.gorm.DetachedCriteria(targetClass).build(subquery));
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria ltAll(String propertyName,
                                                                 @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).ltAll(convertToHibernateCriteria(propertyValue)));
        return this;

    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria geAll(String propertyName,
                                                                 @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).geAll(convertToHibernateCriteria(propertyValue)));
        return this;

    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given returned values
     *
     * @param propertyName  The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria leAll(String propertyName,
                                                                 @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        addToCriteria(Property.forName(propertyName).leAll(convertToHibernateCriteria(propertyValue)));
        return this;

    }

    /**
     * Creates a "greater than" Criterion based on the specified property name and value
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria gt(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [gt] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);

        Criterion gt;
        if (propertyValue instanceof org.hibernate.criterion.DetachedCriteria) {
            gt = Property.forName(propertyName).gt((org.hibernate.criterion.DetachedCriteria) propertyValue);
        }
        else {
            gt = Restrictions.gt(propertyName, propertyValue);
        }
        addToCriteria(gt);
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria lte(String s, Object o) {
        return le(s, o);
    }

    /**
     * Creates a "greater than or equal to" Criterion based on the specified property name and value
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria ge(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [ge] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);

        Criterion ge;
        if (propertyValue instanceof org.hibernate.criterion.DetachedCriteria) {
            ge = Property.forName(propertyName).ge((org.hibernate.criterion.DetachedCriteria) propertyValue);
        }
        else {
            ge = Restrictions.ge(propertyName, propertyValue);
        }
        addToCriteria(ge);
        return this;
    }

    /**
     * Creates a "less than" Criterion based on the specified property name and value
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria lt(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [lt] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);
        Criterion lt;
        if (propertyValue instanceof org.hibernate.criterion.DetachedCriteria) {
            lt = Property.forName(propertyName).lt((org.hibernate.criterion.DetachedCriteria) propertyValue);
        }
        else {
            lt = Restrictions.lt(propertyName, propertyValue);
        }
        addToCriteria(lt);
        return this;
    }

    /**
     * Creates a "less than or equal to" Criterion based on the specified property name and value
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria le(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [le] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);
        Criterion le;
        if (propertyValue instanceof org.hibernate.criterion.DetachedCriteria) {
            le = Property.forName(propertyName).le((org.hibernate.criterion.DetachedCriteria) propertyValue);
        }
        else {
            le = Restrictions.le(propertyName, propertyValue);
        }
        addToCriteria(le);
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria idEquals(Object o) {
        return idEq(o);
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria exists(QueryableCriteria<?> subquery) {
        addToCriteria(Subqueries.exists(convertToHibernateCriteria(subquery)));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria notExists(QueryableCriteria<?> subquery) {
        addToCriteria(Subqueries.notExists(convertToHibernateCriteria(subquery)));
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria isEmpty(String property) {
        String propertyName = calculatePropertyName(property);
        addToCriteria(Restrictions.isEmpty(propertyName));
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria isNotEmpty(String property) {
        String propertyName = calculatePropertyName(property);
        addToCriteria(Restrictions.isNotEmpty(propertyName));
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria isNull(String property) {
        String propertyName = calculatePropertyName(property);
        addToCriteria(Restrictions.isNull(propertyName));
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria isNotNull(String property) {
        String propertyName = calculatePropertyName(property);
        addToCriteria(Restrictions.isNotNull(propertyName));
        return this;
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria and(Closure callable) {
        return executeLogicalExpression(callable, AND);
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria or(Closure callable) {
        return executeLogicalExpression(callable, OR);
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria not(Closure callable) {
        return executeLogicalExpression(callable, NOT);
    }

    protected org.grails.datastore.mapping.query.api.Criteria executeLogicalExpression(Closure callable, String logicalOperator) {
        logicalExpressionStack.add(new LogicalExpression(logicalOperator));
        try {
            invokeClosureNode(callable);
        } finally {
            LogicalExpression logicalExpression = logicalExpressionStack.remove(logicalExpressionStack.size() - 1);
            if (logicalExpression != null)
                addToCriteria(logicalExpression.toCriterion());
        }

        return this;
    }

    /**
     * Creates an "equals" Criterion based on the specified property name and value. Case-sensitive.
     * @param propertyName The property name
     * @param propertyValue The property value
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria eq(String propertyName, Object propertyValue) {
        return eq(propertyName, propertyValue, Collections.emptyMap());
    }

    public org.grails.datastore.mapping.query.api.Criteria idEq(Object o) {
        return eq("id", o);
    }

    /**
     * Groovy moves the map to the first parameter if using the idiomatic form, e.g.
     * <code>eq 'firstName', 'Fred', ignoreCase: true</code>.
     * @param params optional map with customization parameters; currently only 'ignoreCase' is supported.
     * @param propertyName
     * @param propertyValue
     * @return A Criterion instance
     */
    @SuppressWarnings("rawtypes")
    public org.grails.datastore.mapping.query.api.Criteria eq(Map params, String propertyName, Object propertyValue) {
        return eq(propertyName, propertyValue, params);
    }

    /**
     * Creates an "equals" Criterion based on the specified property name and value.
     * Supports case-insensitive search if the <code>params</code> map contains <code>true</code>
     * under the 'ignoreCase' key.
     * @param propertyName The property name
     * @param propertyValue The property value
     * @param params optional map with customization parameters; currently only 'ignoreCase' is supported.
     *
     * @return A Criterion instance
     */
    @SuppressWarnings("rawtypes")
    public org.grails.datastore.mapping.query.api.Criteria eq(String propertyName, Object propertyValue, Map params) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [eq] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);
        Criterion eq;
        if (propertyValue instanceof org.hibernate.criterion.DetachedCriteria) {
            eq = Property.forName(propertyName).eq((org.hibernate.criterion.DetachedCriteria) propertyValue);
        }
        else {
            eq = Restrictions.eq(propertyName, propertyValue);
        }
        if (params != null && (eq instanceof SimpleExpression)) {
            Object ignoreCase = params.get("ignoreCase");
            if (ignoreCase instanceof Boolean && (Boolean) ignoreCase) {
                eq = ((SimpleExpression) eq).ignoreCase();
            }
        }
        addToCriteria(eq);
        return this;
    }

    /**
     * Applies a sql restriction to the results to allow something like:
     *
     * @param sqlRestriction the sql restriction
     * @return a Criteria instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sqlRestriction(String sqlRestriction) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sqlRestriction] with value [" +
                    sqlRestriction + "] not allowed here."));
        }
        return sqlRestriction(sqlRestriction, Collections.EMPTY_LIST);
    }

    /**
     * Applies a sql restriction to the results to allow something like:
     *
     * @param sqlRestriction the sql restriction
     * @param values jdbc parameters
     * @return a Criteria instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sqlRestriction(String sqlRestriction, List<?> values) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sqlRestriction] with value [" +
                    sqlRestriction + "] not allowed here."));
        }
        final int numberOfParameters = values.size();

        final Type[] typesArray = new Type[numberOfParameters];
        final Object[] valuesArray = new Object[numberOfParameters];

        if (numberOfParameters > 0) {
            final TypeHelper typeHelper = sessionFactory.getTypeHelper();
            for (int i = 0; i < typesArray.length; i++) {
                final Object value = values.get(i);
                typesArray[i] = typeHelper.basic(value.getClass());
                valuesArray[i] = value;
            }
        }
        addToCriteria(Restrictions.sqlRestriction(sqlRestriction, valuesArray, typesArray));
        return this;
    }

    /**
     * Creates a Criterion with from the specified property name and "like" expression
     * @param propertyName The property name
     * @param propertyValue The like value
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria like(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [like] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);
        addToCriteria(Restrictions.like(propertyName, propertyValue));
        return this;
    }

    /**
     * Creates a Criterion with from the specified property name and "rlike" (a regular expression version of "like") expression
     * @param propertyName The property name
     * @param propertyValue The ilike value
     *
     * @return A Criterion instance
     */
    public abstract org.grails.datastore.mapping.query.api.Criteria rlike(String propertyName, Object propertyValue);

    /**
     * Creates a Criterion with from the specified property name and "ilike" (a case sensitive version of "like") expression
     * @param propertyName The property name
     * @param propertyValue The ilike value
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria ilike(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [ilike] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);
        addToCriteria(Restrictions.ilike(propertyName, propertyValue));
        return this;
    }

    /**
     * Applys a "in" contrain on the specified property
     * @param propertyName The property name
     * @param values A collection of values
     *
     * @return A Criterion instance
     */
    @SuppressWarnings("rawtypes")
    public org.grails.datastore.mapping.query.api.Criteria in(String propertyName, Collection values) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [in] with propertyName [" +
                    propertyName + "] and values [" + values + "] not allowed here."));
        }

        // Preserve the original property name before alias prefix is applied,
        // since isBasicCollectionProperty needs the raw property name for entity lookup.
        String originalPropertyName = propertyName;
        propertyName = calculatePropertyName(propertyName);

        if (values instanceof List) {
            values = convertArgumentList((List) values);
        }

        // Handle basic collection types (hasMany to String/Integer/etc.)
        // These are stored in a separate join table and cannot use simple Restrictions.in().
        // Instead, create an alias to the collection table and restrict on 'elements'.
        if (isBasicCollectionProperty(originalPropertyName)) {
            addToCriteria(Restrictions.in(basicCollectionAlias(propertyName) + ".elements", values == null ? Collections.EMPTY_LIST : values));
        } else {
            addToCriteria(Restrictions.in(propertyName, values == null ? Collections.EMPTY_LIST : values));
        }
        return this;
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    protected List convertArgumentList(List argList) {
        List convertedList = new ArrayList(argList.size());
        for (Object item : argList) {
            if (item instanceof CharSequence) {
                item = item.toString();
            }
            convertedList.add(item);
        }
        return convertedList;
    }

    /**
     * Delegates to in as in is a Groovy keyword
     */
    @SuppressWarnings("rawtypes")
    public org.grails.datastore.mapping.query.api.Criteria inList(String propertyName, Collection values) {
        return in(propertyName, values);
    }

    /**
     * Delegates to in as in is a Groovy keyword
     */
    public org.grails.datastore.mapping.query.api.Criteria inList(String propertyName, Object[] values) {
        return in(propertyName, values);
    }

    /**
     * Applys a "in" contrain on the specified property
     * @param propertyName The property name
     * @param values A collection of values
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria in(String propertyName, Object[] values) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [in] with propertyName [" +
                    propertyName + "] and values [" + values + "] not allowed here."));
        }

        // Preserve the original property name before alias prefix is applied,
        // since isBasicCollectionProperty needs the raw property name for entity lookup.
        String originalPropertyName = propertyName;
        propertyName = calculatePropertyName(propertyName);

        // Handle basic collection types (hasMany to String/Integer/etc.)
        if (isBasicCollectionProperty(originalPropertyName)) {
            addToCriteria(Restrictions.in(basicCollectionAlias(propertyName) + ".elements", values));
        } else {
            addToCriteria(Restrictions.in(propertyName, values));
        }
        return this;
    }

    /**
     * Orders by the specified property name (defaults to ascending)
     *
     * @param propertyName The property name to order by
     * @return A Order instance
     */
    public org.grails.datastore.mapping.query.api.Criteria order(String propertyName) {
        if (criteria == null) {
            throwRuntimeException(new IllegalArgumentException("Call to [order] with propertyName [" +
                    propertyName + "]not allowed here."));
        }
        requestOrder(propertyName, Order::asc);
        return this;
    }

    /**
     * Orders by the specified property name (defaults to ascending)
     *
     * @param o The property name to order by
     * @return A Order instance
     */
    public org.grails.datastore.mapping.query.api.Criteria order(Order o) {
        if (criteria == null) {
            throwRuntimeException(new IllegalArgumentException("Call to [order] not allowed here."));
        }
        requestedOrders.add(new RequestedOrder(o));
        return this;
    }

    private void addOrderInternal(Criteria criteria, Order o) {
        if (paginationEnabledList) {
            orderEntries.add(o);
        }
        else {
            criteria.addOrder(o);
        }
    }

    @Override
    public org.grails.datastore.mapping.query.api.Criteria order(Query.Order o) {
        if (criteria == null) {
            throwRuntimeException(new IllegalArgumentException("Call to [order] not allowed here."));
        }
        requestOrder(o.getProperty(), propertyName -> convertOrder(o, propertyName));
        return this;
    }

    /**
     * Records an order that the criteria request. The order is added by {@link #applyRequestedOrders()},
     * once the criteria are built: an order by a property of an association needs the join of the
     * association, and which join that is, and whether a collection is fetched through it, depends on
     * what the rest of the criteria request for the association, before or after the order.
     *
     * @param propertyName The property to order by
     * @param orderFactory Creates the order for the property name that Hibernate resolves
     */
    private void requestOrder(String propertyName, Function<String, Order> orderFactory) {
        String[] tokens = propertyName.split("\\.");
        if (tokens.length == 1 || datastore == null || tokens.length == 2 && aliasMap.containsValue(tokens[0]) || isAssociationIdentifier(targetClass, tokens, true)) {
            // a property of the queried class, a path from an alias, or a path that needs no join
            requestedOrders.add(new RequestedOrder(orderFactory.apply(calculatePropertyName(propertyName))));
        }
        else {
            requestedOrders.add(new RequestedOrder(tokens, orderFactory, targetClass, getAssociationPath(), getLastAlias()));
        }
    }

    /**
     * Whether the path is the identifier of an association to a single instance whose foreign key the
     * queried class has. Hibernate reads it from the foreign key, so the association is not joined for
     * an order by it. A projection that groups by the same path, or is distinct on it, reads the foreign
     * key as well, and a database only accepts an order by what such a projection selects. Hibernate
     * also reads the identifier under the name <code>id</code>, whatever the name of the identifier
     * property, and reads a composite identifier and each of its properties. An order uses those
     * names as well; the joins of a <code>sort</code> argument are made by the name of the identifier
     * property only. The foreign key of a one-to-one that the other class refers back with, such as a
     * {@code hasOne}, is in the table of the other class, so such an association is joined.
     */
    private boolean isAssociationIdentifier(Class<?> owner, String[] tokens, boolean order) {
        if (tokens.length != 2) {
            return false;
        }
        PersistentEntity entity = datastore.getMappingContext().getPersistentEntity(owner.getName());
        PersistentProperty property = entity != null ? entity.getPropertyByName(tokens[0]) : null;
        if (!(property instanceof ToOne) || property instanceof Embedded) {
            return false;
        }
        EntityPersister persister = ((SessionFactoryImplementor) sessionFactory).getMetamodel().entityPersister(owner.getName());
        if (!(persister.getPropertyType(tokens[0]) instanceof ManyToOneType)) {
            return false;
        }
        PersistentEntity associatedEntity = ((ToOne) property).getAssociatedEntity();
        PersistentProperty identity = associatedEntity != null ? associatedEntity.getIdentity() : null;
        return identity != null && identity.getName().equals(tokens[1]) || order && isMappedPath(persister, tokens[0] + '.' + tokens[1]);
    }

    /**
     * Whether Hibernate maps the path for the class of the persister, and so resolves it without a
     * join. Below an association to a single instance it maps only what the foreign key holds: the
     * identifier, or the unique key that the foreign key refers to.
     */
    private static boolean isMappedPath(EntityPersister persister, String path) {
        if (!(persister instanceof PropertyMapping)) {
            return false;
        }
        try {
            ((PropertyMapping) persister).toType(path);
            return true;
        }
        catch (QueryException e) {
            return false;
        }
    }

    /**
     * Adds the orders that the criteria request. This happens once the criteria are built and the
     * join types that they request are applied, so that an order by a property of an association
     * uses the join that the criteria have for the association, with its join type, and does not
     * keep a collection from being fetched that the criteria ask to fetch, whether the order or the
     * request came first.
     */
    private void applyRequestedOrders() {
        // the associations on the path of an order up to a right join that a fetch mode replaced are joined first, so
        // that an earlier order through the same associations uses the joins that the right join needs before them
        for (RequestedOrder requested : requestedOrders) {
            if (requested.order == null && !isResolvedThroughCriteriaAlias(requested)) {
                calculateOrderPropertyName(requested, true, true);
            }
        }
        for (RequestedOrder requested : requestedOrders) {
            Order order;
            if (requested.order != null) {
                order = requested.order;
            }
            else {
                order = requested.orderFactory.apply(isResolvedThroughCriteriaAlias(requested) ?
                        String.join(".", requested.tokens) : calculateOrderPropertyName(requested, true, false));
            }
            addOrderInternal(criteria, order);
        }
        requestedOrders.clear();
    }

    /**
     * Whether Hibernate resolves an order of the queried class through the alias that the path starts
     * with: the alias of a join that the criteria made with the <code>createAlias</code> methods of the
     * Hibernate criteria, such as the one that takes a Hibernate <code>JoinType</code>, which the builder
     * does not record. Hibernate reads the first part of a path as such an alias, whatever association
     * the alias joins, and resolves the rest when it maps it for the aliased class: a property, or the
     * identifier of an association whose foreign key the aliased class has, as in
     * <code>order('author.publisher.id')</code> after
     * <code>createAlias('author', 'author', JoinType.LEFT_OUTER_JOIN)</code>, which it reads from the
     * foreign key without a join of the association. A path that Hibernate does not map for the aliased
     * class, such as a property of another association, is resolved by the builder, which joins the
     * association. So is the identifier of an association that the criteria already join, when the
     * alias has the name of the association that it joins: it is ordered by the identifier of that
     * join, as a distinct projection of the join selects it.
     */
    private boolean isResolvedThroughCriteriaAlias(RequestedOrder requested) {
        String[] tokens = requested.tokens;
        if (requested.alias != null || !requested.associationPath.isEmpty() || aliasMap.containsValue(tokens[0])) {
            return false;
        }
        String joinPath = GrailsHibernateUtil.getJoinPath(criteria, tokens[0]);
        if (joinPath == null || tokens.length > 2 && tokens[0].equals(joinPath) && GrailsHibernateUtil.getJoinAlias(criteria, joinPath + '.' + tokens[1]) != null) {
            return false;
        }
        PersistentEntity entity = datastore.getMappingContext().getPersistentEntity(targetClass.getName());
        for (String association : joinPath.split("\\.")) {
            PersistentProperty property = entity != null ? entity.getPropertyByName(association) : null;
            entity = property instanceof Association ? ((Association) property).getAssociatedEntity() : null;
        }
        return entity != null && isMappedPath(((SessionFactoryImplementor) sessionFactory).getMetamodel().entityPersister(entity.getName()),
                String.join(".", Arrays.copyOfRange(tokens, 1, tokens.length)));
    }

    /**
     * The Hibernate datastore of the connection that owns the session factory of this builder, found through the datastore that
     * GORM holds for the class of the criteria. It is null for a class that GORM does not know under the default connection,
     * and for a session factory that none of its connections owns, which keeps the behavior of a builder without a datastore.
     */
    private AbstractHibernateDatastore findDatastoreOfTargetClass() {
        try {
            Datastore found = GormEnhancer.findDatastore(targetClass, ConnectionSource.DEFAULT);
            if (found instanceof AbstractHibernateDatastore) {
                AbstractHibernateDatastore parent = (AbstractHibernateDatastore) found;
                for (ConnectionSource<SessionFactory, ?> connection : parent.getConnectionSources().getAllConnectionSources()) {
                    if (connection.getSource() == sessionFactory) {
                        return parent.getDatastoreForConnection(connection.getName());
                    }
                }
            }
            return null;
        }
        catch (IllegalStateException ignored) {
            // GORM holds no datastore of the class: the builder goes on without one, as it did before
            return null;
        }
    }

    /**
     * Whether the arguments, or else the mapping, sort by a path such as <code>author.name</code> that the criteria do not join yet.
     */
    private boolean isSortedByUnjoinedPath(Map<?, ?> arguments) {
        Object sort = arguments.get(HibernateQueryConstants.ARGUMENT_SORT);
        if (sort instanceof String && ((String) sort).indexOf('.') != -1 &&
                aliasMap.containsKey(getWholeAssociationPath(((String) sort).substring(0, ((String) sort).lastIndexOf('.'))))) {
            sort = null;
        }
        if (sort == null) {
            Mapping mapping = GrailsDomainBinder.getMapping(targetClass);
            sort = mapping != null ? mapping.getSort().getNamesAndDirections() : Collections.emptyMap();
        }
        return (sort instanceof Map ? ((Map<?, ?>) sort).keySet() : Collections.singleton(sort)).stream()
                .anyMatch(property -> String.valueOf(property).indexOf('.') != -1);
    }

    /**
     * Makes the joins of an explicit sort that uses a requested left join before the argument
     * utilities apply the sort. A collection request alone does not create a join, so the utilities
     * would otherwise create their default inner join after the requested types have been applied.
     */
    private void applyRequestedSortJoins(Map<?, ?> arguments) {
        if (arguments == null || datastore == null) {
            return;
        }
        Object sort = arguments.get(HibernateQueryConstants.ARGUMENT_SORT);
        Collection<?> properties = sort instanceof Map ? ((Map<?, ?>) sort).keySet() :
                sort instanceof String ? Collections.singletonList(sort) : Collections.emptyList();
        for (Object property : properties) {
            String sortProperty = (String) property;
            String wholePath = getWholeAssociationPath(sortProperty);
            int firstPropertyPos = wholePath.indexOf('.');
            if (firstPropertyPos < 0) {
                continue;
            }
            String firstAssociation = wholePath.substring(0, firstPropertyPos + 1);
            for (Map.Entry<String, JoinType> requested : requestedJoinTypes.entrySet()) {
                // Sibling paths can share an implied left join; the resolver chooses each remaining join's type.
                if (requested.getValue() == JoinType.LEFT && (requested.getKey() + '.').startsWith(firstAssociation)) {
                    calculateOrderPropertyName(new RequestedOrder(sortProperty.split("\\."), Order::asc, targetClass, "", null), false, false);
                    break;
                }
            }
        }
    }

    /**
     * Qualifies the property of an order with the alias that Hibernate resolves it through. A property
     * of an association is resolved through the alias of the join of the association: a join that the
     * criteria already have for the association is used, and an association that they do not join is
     * joined for the order. Without the <code>grails.gorm.leftJoinAssociationSort</code> setting it is
     * joined with an inner join unless a left join is explicitly requested. With the setting it is joined with a left join, so that the order
     * keeps the rows where the association is null, and a collection is joined without being fetched,
     * since a row limit would leave elements out of it, unless the query fetches it or another
     * collection: see {@link GrailsHibernateUtil#keepsSortedCollectionUnfetched(Criteria, String)}. An association
     * after the first one on the path is joined through the alias of the join before it, so that
     * Hibernate does not read the first association of the path as an alias of the same name. With
     * <code>toReplacedRightJoin</code>, only the associations on the path up to a right join that a fetch mode
     * replaced are joined, and none when the path reaches no such join, and the property is not qualified. Only
     * an order, not the join of a <code>sort</code> argument, takes such a right join, and only when the criteria
     * do not already join a collection before it on the path with a left join that fetches the collection.
     */
    private String calculateOrderPropertyName(RequestedOrder requested, boolean order, boolean toReplacedRightJoin) {
        String[] tokens = requested.tokens;
        PersistentEntity entity = datastore.getMappingContext().getPersistentEntity(requested.targetClass.getName());
        String associationPath = requested.associationPath;
        String alias = requested.alias;
        for (Map.Entry<String, String> aliased : aliasMap.entrySet()) {
            if (tokens[0].equals(aliased.getValue())) {
                entity = datastore.getMappingContext().getPersistentEntity(targetClass.getName());
                for (String association : aliased.getKey().split("\\.")) {
                    PersistentProperty property = entity != null ? entity.getPropertyByName(association) : null;
                    entity = property instanceof Association ? ((Association) property).getAssociatedEntity() : null;
                }
                if (entity == null) {
                    return String.join(".", tokens);
                }
                associationPath = aliased.getKey();
                alias = tokens[0];
                tokens = Arrays.copyOfRange(tokens, 1, tokens.length);
                if (isAssociationIdentifier(entity.getJavaClass(), tokens, order)) {
                    return alias + '.' + String.join(".", tokens);
                }
                break;
            }
        }
        // a right join after a left join of a collection that the criteria already have would fetch the collection
        // from the rows that the right join keeps, so the order then joins as without the right join
        boolean fetchedCollectionBefore = !associationPath.isEmpty() && fetchesCollectionThroughLeftJoin(associationPath);
        for (int i = 0; i < tokens.length - 1; i++) {
            PersistentProperty property = entity != null ? entity.getPropertyByName(tokens[i]) : null;
            if (!(property instanceof Association) || property instanceof Embedded) {
                // the rest of the path is a component path or a property, which Hibernate resolves itself
                String rest = String.join(".", Arrays.copyOfRange(tokens, i, tokens.length));
                return alias != null ? alias + '.' + rest : rest;
            }
            String parentAlias = alias;
            associationPath = associationPath.isEmpty() ? tokens[i] : associationPath + '.' + tokens[i];
            boolean toRightJoin = order && !fetchedCollectionBefore && reachesReplacedRightJoin(associationPath, property, tokens, i + 1);
            if (toReplacedRightJoin && !toRightJoin) {
                return null;
            }
            alias = GrailsHibernateUtil.getJoinAlias(criteria, associationPath);
            if (alias != null) {
                fetchedCollectionBefore |= property instanceof ToMany && fetchesCollectionThroughLeftJoin(associationPath);
            }
            else {
                aliasCount++;
                alias = tokens[i] + ALIAS + aliasCount;
                aliasMap.put(associationPath, alias);
                String joinPath = parentAlias != null ? parentAlias + '.' + tokens[i] : associationPath;
                // a right join that a fetch mode replaced is still the join of an order, as it is of criteria on the
                // association, so that the order keeps its null rows. With the setting, the associations before it are
                // joined with an inner join, also when a left join is requested for them or further along the path,
                // since a left join of a collection there would fetch the collection from the rows that the right join
                // keeps, and an inner join there keeps the same rows.
                boolean leftJoinSort = GrailsHibernateUtil.isLeftJoinAssociationSort(property.getOwner());
                boolean requestedLeftJoin = !(leftJoinSort && toRightJoin) && isRequestedLeftSortJoin(associationPath);
                boolean replacedRightJoin = toRightJoin && !(property instanceof ToMany) && supersededJoinTypes.get(associationPath) == JoinType.RIGHT;
                boolean leftJoin = !replacedRightJoin && (requestedLeftJoin || leftJoinSort && !toRightJoin);
                CriteriaImpl root = criteria instanceof CriteriaImpl ? (CriteriaImpl) criteria : null;
                boolean pagedCollection = requestedLeftJoin && property instanceof ToMany && root != null &&
                        (root.getMaxResults() != null || root.getFirstResult() != null && root.getFirstResult() > 0);
                org.hibernate.sql.JoinType joinType = replacedRightJoin ? org.hibernate.sql.JoinType.RIGHT_OUTER_JOIN :
                        leftJoin ? org.hibernate.sql.JoinType.LEFT_OUTER_JOIN : org.hibernate.sql.JoinType.INNER_JOIN;
                // Hibernate fetches an unrestricted left collection join even with FetchMode.SELECT.
                // A neutral with-clause keeps it a sort join and leaves the collection to load separately.
                criteria.createAlias(joinPath, alias, joinType, pagedCollection ? Restrictions.sqlRestriction("1=1") : null);
                if (leftJoin && property instanceof ToMany && GrailsHibernateUtil.keepsSortedCollectionUnfetched(criteria, associationPath)) {
                    GrailsHibernateUtil.keepCollectionUnfetched(criteria, alias);
                }
            }
            entity = ((Association) property).getAssociatedEntity();
        }
        return alias + '.' + tokens[tokens.length - 1];
    }

    /**
     * Whether an order joins the association at the given path, or an association after it on the path of the
     * order, with a right join that a fetch mode replaced: whether one of them is an association to a single
     * instance that the query requested a right join for and then a fetch mode, and the criteria join no
     * collection before it with a left join that fetches the collection.
     *
     * @param associationPath The path of the association from the queried class
     * @param association The association
     * @param tokens The path of the order
     * @param next The index in the path of the order of the token after the association
     */
    private boolean reachesReplacedRightJoin(String associationPath, PersistentProperty association, String[] tokens, int next) {
        String path = associationPath;
        PersistentProperty property = association;
        for (int i = next; property instanceof Association && !(property instanceof Embedded); i++) {
            if (!(property instanceof ToMany) && supersededJoinTypes.get(path) == JoinType.RIGHT) {
                return true;
            }
            // the order joins as without a right join after such a collection, so the associations before the
            // collection are joined as without it too
            if (property instanceof ToMany && fetchesCollectionThroughLeftJoin(path)) {
                return false;
            }
            PersistentEntity associated = ((Association<?>) property).getAssociatedEntity();
            property = associated != null && i < tokens.length - 1 ? associated.getPropertyByName(tokens[i]) : null;
            path = path + '.' + tokens[i];
        }
        return false;
    }

    /**
     * Whether the criteria join a collection at the given path, or before it on the path, with a left join through
     * which the query fetches the collection: see
     * {@link GrailsHibernateUtil#keepsSortedCollectionUnfetched(Criteria, String)}.
     *
     * @param associationPath The path of the association from the queried class
     */
    private boolean fetchesCollectionThroughLeftJoin(String associationPath) {
        PersistentEntity entity = datastore.getMappingContext().getPersistentEntity(targetClass.getName());
        String path = "";
        for (String token : associationPath.split("\\.")) {
            PersistentProperty property = entity != null ? entity.getPropertyByName(token) : null;
            if (!(property instanceof Association)) {
                return false;
            }
            path = path.isEmpty() ? token : path + '.' + token;
            String alias = property instanceof ToMany ? GrailsHibernateUtil.getJoinAlias(criteria, path) : null;
            if (alias != null && isLeftJoin(alias) && !GrailsHibernateUtil.keepsSortedCollectionUnfetched(criteria, path)) {
                return true;
            }
            entity = ((Association<?>) property).getAssociatedEntity();
        }
        return false;
    }

    /**
     * Whether the join of the criteria with the given alias is a left join.
     */
    private boolean isLeftJoin(String alias) {
        if (criteria instanceof CriteriaImpl) {
            Iterator<CriteriaImpl.Subcriteria> joins = ((CriteriaImpl) criteria).iterateSubcriteria();
            while (joins.hasNext()) {
                CriteriaImpl.Subcriteria join = joins.next();
                if (alias.equals(join.getAlias())) {
                    return join.getJoinType() == org.hibernate.sql.JoinType.LEFT_OUTER_JOIN;
                }
            }
        }
        return false;
    }

    /**
     * A nested left request also applies to intermediate joins made only for its sort, unless
     * the caller explicitly chose a type or a replacement fetch mode for that intermediate path.
     * Joins already made by association criteria are reused before this method is consulted.
     */
    private boolean isRequestedLeftSortJoin(String associationPath) {
        if (requestedJoinTypes.containsKey(associationPath)) {
            return requestedJoinTypes.get(associationPath) == JoinType.LEFT;
        }
        if (supersededJoinTypes.containsKey(associationPath)) {
            return false;
        }
        String prefix = associationPath + '.';
        for (Map.Entry<String, JoinType> requested : requestedJoinTypes.entrySet()) {
            if (requested.getValue() == JoinType.LEFT && requested.getKey().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    protected Order convertOrder(Query.Order o, String property) {
        Order order;
        switch (o.getDirection()) {
            case DESC:
                order = Order.desc(property);
                break;
            default:
                order = Order.asc(property);
                break;
        }
        if (o.isIgnoreCase()) {
            order.ignoreCase();
        }
        return order;
    }

    /**
     * Orders by the specified property name and direction
     *
     * @param propertyName The property name to order by
     * @param direction Either "asc" for ascending or "desc" for descending
     *
     * @return A Order instance
     */
    public org.grails.datastore.mapping.query.api.Criteria order(String propertyName, String direction) {
        if (criteria == null) {
            throwRuntimeException(new IllegalArgumentException("Call to [order] with propertyName [" +
                    propertyName + "]not allowed here."));
        }
        Function<String, Order> orderFactory = DynamicFinder.ORDER_DESC.equals(DynamicFinder.sortDirection(propertyName, direction)) ? Order::desc : Order::asc;
        requestOrder(propertyName, orderFactory);
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property by size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sizeEq(String propertyName, int size) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sizeEq] with propertyName [" +
                    propertyName + "] and size [" + size + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.sizeEq(propertyName, size));
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be greater than the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sizeGt(String propertyName, int size) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sizeGt] with propertyName [" +
                    propertyName + "] and size [" + size + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.sizeGt(propertyName, size));
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be greater than or equal to the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sizeGe(String propertyName, int size) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sizeGe] with propertyName [" +
                    propertyName + "] and size [" + size + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.sizeGe(propertyName, size));
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be less than or equal to the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sizeLe(String propertyName, int size) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sizeLe] with propertyName [" +
                    propertyName + "] and size [" + size + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.sizeLe(propertyName, size));
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be less than to the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sizeLt(String propertyName, int size) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sizeLt] with propertyName [" +
                    propertyName + "] and size [" + size + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.sizeLt(propertyName, size));
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be not equal to the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     *
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria sizeNe(String propertyName, int size) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [sizeNe] with propertyName [" +
                    propertyName + "] and size [" + size + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.sizeNe(propertyName, size));
        return this;
    }

    /**
     * Creates a "not equal" Criterion based on the specified property name and value
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return The criterion object
     */
    public org.grails.datastore.mapping.query.api.Criteria ne(String propertyName, Object propertyValue) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [ne] with propertyName [" +
                    propertyName + "] and value [" + propertyValue + "] not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        propertyValue = calculatePropertyValue(propertyValue);
        addToCriteria(Restrictions.ne(propertyName, propertyValue));
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria notEqual(String propertyName, Object propertyValue) {
        return ne(propertyName, propertyValue);
    }

    /**
     * Creates a "between" Criterion based on the property name and specified lo and hi values
     * @param propertyName The property name
     * @param lo The low value
     * @param hi The high value
     * @return A Criterion instance
     */
    public org.grails.datastore.mapping.query.api.Criteria between(String propertyName, Object lo, Object hi) {
        if (!validateSimpleExpression()) {
            throwRuntimeException(new IllegalArgumentException("Call to [between] with propertyName [" +
                    propertyName + "]  not allowed here."));
        }

        propertyName = calculatePropertyName(propertyName);
        addToCriteria(Restrictions.between(propertyName, lo, hi));
        return this;
    }

    public org.grails.datastore.mapping.query.api.Criteria gte(String s, Object o) {
        return ge(s, o);
    }

    protected boolean validateSimpleExpression() {
        return criteria != null;
    }

    @Override
    public Object list(@DelegatesTo(Criteria.class) Closure c) {
        return invokeMethod(LIST_CALL, new Object[]{c});
    }

    @Override
    public Object list(Map params, @DelegatesTo(Criteria.class) Closure c) {
        return invokeMethod(LIST_CALL, new Object[]{params, c});
    }

    @Override
    public Object listDistinct(@DelegatesTo(Criteria.class) Closure c) {
        return invokeMethod(LIST_DISTINCT_CALL, new Object[]{c});
    }

    @Override
    public Object get(@DelegatesTo(Criteria.class) Closure c) {
        return invokeMethod(GET_CALL, new Object[]{c});
    }

    @Override
    public Object scroll(@DelegatesTo(Criteria.class) Closure c) {
        return invokeMethod(SCROLL_CALL, new Object[]{c});
    }

    @SuppressWarnings("rawtypes")
    @Override
    public Object invokeMethod(String name, Object obj) {
        Object[] args = obj.getClass().isArray() ? (Object[]) obj : new Object[]{obj};

        if ("setCacheable".equals(name)) {
            cacheAsked = true;
        }

        if (paginationEnabledList && SET_RESULT_TRANSFORMER_CALL.equals(name) && args.length == 1 &&
                args[0] instanceof ResultTransformer) {
            resultTransformer = (ResultTransformer) args[0];
            return null;
        }

        if (isCriteriaConstructionMethod(name, args)) {
            if (criteria != null) {
                throwRuntimeException(new IllegalArgumentException("call to [" + name + "] not supported here"));
            }

            if (name.equals(GET_CALL)) {
                uniqueResult = true;
            }
            else if (name.equals(SCROLL_CALL)) {
                scroll = true;
            }
            else if (name.equals(COUNT_CALL)) {
                count = true;
            }
            else if (name.equals(LIST_DISTINCT_CALL)) {
                resultTransformer = CriteriaSpecification.DISTINCT_ROOT_ENTITY;
            }

            createCriteriaInstance();

            // Check for pagination params
            Map listArguments = null;
            if (name.equals(LIST_CALL) && args.length == 2) {
                paginationEnabledList = true;
                orderEntries = new ArrayList<>();
                invokeClosureNode(args[1]);
                listArguments = applyFetchArgument((Map) args[0]);
                if (listArguments.containsKey(HibernateQueryConstants.ARGUMENT_MAX)) {
                    criteria.setMaxResults(conversionService.convert(listArguments.get(HibernateQueryConstants.ARGUMENT_MAX), Integer.class));
                }
                if (listArguments.containsKey(HibernateQueryConstants.ARGUMENT_OFFSET)) {
                    criteria.setFirstResult(conversionService.convert(listArguments.get(HibernateQueryConstants.ARGUMENT_OFFSET), Integer.class));
                }
            }
            else {
                invokeClosureNode(args[0]);
            }
            if (datastore == null && listArguments != null && isSortedByUnjoinedPath(listArguments)) {
                // a builder made from a session factory alone: such a sort needs the mapping of the class
                AbstractHibernateDatastore found = findDatastoreOfTargetClass();
                if (found != null) {
                    // as the builder of the class does, so a class with discriminator multi-tenancy is filtered
                    setDatastore(found);
                }
            }
            applyRequestedJoinTypes();
            applyRequestedSortJoins(listArguments);
            applyRequestedOrders();
            requestedJoinTypes.clear();
            supersededJoinTypes.clear();

            if (resultTransformer != null) {
                criteria.setResultTransformer(resultTransformer);
            }
            Object result;
            if (!uniqueResult) {
                if (scroll) {
                    // the same query as a list: a deferred collection loads when it is first read, since a scroll reads its rows later
                    GrailsHibernateUtil.deferSortedCollectionFetches(criteria);
                    result = criteria.scroll();
                }
                else if (count) {
                    criteria.setProjection(Projections.rowCount());
                    result = criteria.uniqueResult();
                }
                else if (paginationEnabledList) {
                    // Calculate how many results there are in total. This has been
                    // moved to before the 'list()' invocation to avoid any "ORDER
                    // BY" clause added by 'populateArgumentsForCriteria()', otherwise
                    // an exception is thrown for non-string sort fields (GRAILS-2690).
                    criteria.setFirstResult(0);
                    criteria.setMaxResults(Integer.MAX_VALUE);

                    // Restore the previous projection, add settings for the pagination parameters,
                    // and then execute the query.
                    boolean isProjection = (projectionList != null && projectionList.getLength() > 0);
                    criteria.setProjection(isProjection ? projectionList : null);

                    for (Order orderEntry : orderEntries) {
                        criteria.addOrder(orderEntry);
                    }
                    if (resultTransformer == null) {
                        // GRAILS-9644 - Use projection transformer
                        criteria.setResultTransformer(isProjection ?
                                        CriteriaSpecification.PROJECTION :
                                        CriteriaSpecification.ROOT_ENTITY
                        );
                    }
                    else if (paginationEnabledList) {
                        // relevant to GRAILS-5692
                        criteria.setResultTransformer(resultTransformer);
                    }
                    // GRAILS-7324 look if we already have association to sort by
                    Map argMap = listArguments;
                    final Object sortArgument = argMap.get(HibernateQueryConstants.ARGUMENT_SORT);
                    // a map of sort properties is applied with the other arguments
                    if (sortArgument instanceof String) {
                        final String sort = (String) sortArgument;
                        boolean ignoreCase = true;
                        Object caseArg = argMap.get(HibernateQueryConstants.ARGUMENT_IGNORE_CASE);
                        if (caseArg instanceof Boolean) {
                            ignoreCase = (Boolean) caseArg;
                        }
                        final Object orderParam = argMap.get(HibernateQueryConstants.ARGUMENT_ORDER);
                        final String order = DynamicFinder.sortDirection(sort, orderParam);
                        int lastPropertyPos = sort.lastIndexOf('.');
                        // the association path of the sort, also when the sort starts with an alias
                        String associationForOrdering = lastPropertyPos >= 0 ? getWholeAssociationPath(sort.substring(0, lastPropertyPos)) : null;
                        if (associationForOrdering != null && aliasMap.containsKey(associationForOrdering)) {
                            addOrder(criteria, aliasMap.get(associationForOrdering) + "." + sort.substring(lastPropertyPos + 1),
                                    order, ignoreCase);
                            // remove sort from arguments map to exclude from default processing.
                            @SuppressWarnings("unchecked") Map argMap2 = new HashMap(argMap);
                            argMap2.remove(HibernateQueryConstants.ARGUMENT_SORT);
                            argMap = argMap2;
                        }
                    }
                    result = createPagedResultList(argMap);
                }
                else {
                    List<String> deferred = GrailsHibernateUtil.deferSortedCollectionFetches(criteria);
                    result = criteria.list();
                    if (!deferred.isEmpty()) {
                        GrailsHibernateUtil.initializeCollections(datastore.getMappingContext().getPersistentEntity(targetClass.getName()), (List) result, deferred);
                    }
                }
            }
            else {
                List<String> deferred = GrailsHibernateUtil.deferSortedCollectionFetches(criteria);
                result = executeUniqueResultWithProxyUnwrap();
                if (!deferred.isEmpty()) {
                    GrailsHibernateUtil.initializeCollections(datastore.getMappingContext().getPersistentEntity(targetClass.getName()), Collections.singletonList(result), deferred);
                }
            }
            if (!participate) {
                closeSession();
            }
            return result;
        }

        if (criteria == null) createCriteriaInstance();

        MetaMethod metaMethod = getMetaClass().getMetaMethod(name, args);
        if (metaMethod != null) {
            return metaMethod.invoke(this, args);
        }

        metaMethod = criteriaMetaClass.getMetaMethod(name, args);
        if (metaMethod != null) {
            return metaMethod.invoke(criteria, args);
        }
        metaMethod = criteriaMetaClass.getMetaMethod(NameUtils.getSetterName(name), args);
        if (metaMethod != null) {
            return metaMethod.invoke(criteria, args);
        }

        if (isAssociationQueryMethod(args) || isAssociationQueryWithJoinSpecificationMethod(args)) {
            final boolean hasMoreThanOneArg = args.length > 1;
            Object callable = hasMoreThanOneArg ? args[1] : args[0];
            int joinType = hasMoreThanOneArg ? (Integer) args[0] : org.hibernate.sql.JoinType.INNER_JOIN.getJoinTypeValue();

            if (name.equals(AND) || name.equals(OR) || name.equals(NOT)) {
                if (criteria == null) {
                    throwRuntimeException(new IllegalArgumentException("call to [" + name + "] not supported here"));
                }

                logicalExpressionStack.add(new LogicalExpression(name));
                invokeClosureNode(callable);

                LogicalExpression logicalExpression = logicalExpressionStack.remove(logicalExpressionStack.size() - 1);
                addToCriteria(logicalExpression.toCriterion());

                return name;
            }

            if (name.equals(PROJECTIONS) && args.length == 1 && (args[0] instanceof Closure)) {
                if (criteria == null) {
                    throwRuntimeException(new IllegalArgumentException("call to [" + name + "] not supported here"));
                }

                projectionList = Projections.projectionList();
                invokeClosureNode(callable);

                if (projectionList != null && projectionList.getLength() > 0) {
                    criteria.setProjection(projectionList);
                }

                return name;
            }

            final PropertyDescriptor pd = BeanUtils.getPropertyDescriptor(targetClass, name);
            if (pd != null && pd.getReadMethod() != null) {
                final Metamodel metamodel = sessionFactory.getMetamodel();
                final EntityType<?> entityType = metamodel.entity(targetClass);

                Attribute<?, ?> attribute = null;
                try {
                    attribute = entityType.getAttribute(name);
                } catch (IllegalArgumentException e) {
                    // Composite ID components may not be registered as JPA Metamodel
                    // attributes. Fall back to checking if the property type is a managed
                    // entity so the criteria builder can navigate associations that form
                    // part of a composite key (e.g. UserRole with composite: ['user', 'role']).
                    Class<?> propertyType = pd.getPropertyType();
                    try {
                        metamodel.entity(propertyType);
                        // Property type is a managed entity - treat as association
                        Class oldTargetClass = targetClass;
                        targetClass = propertyType;
                        if (targetClass.equals(oldTargetClass) && !hasMoreThanOneArg) {
                            joinType = org.hibernate.sql.JoinType.LEFT_OUTER_JOIN.getJoinTypeValue();
                        }
                        associationStack.add(name);
                        final String associationPath = getAssociationPath();
                        createAliasIfNeccessary(name, associationPath, joinType);
                        logicalExpressionStack.add(new LogicalExpression(AND));
                        invokeClosureNode(callable);
                        aliasStack.remove(aliasStack.size() - 1);
                        if (!aliasInstanceStack.isEmpty()) {
                            aliasInstanceStack.remove(aliasInstanceStack.size() - 1);
                        }
                        LogicalExpression logicalExpression = logicalExpressionStack.remove(logicalExpressionStack.size() - 1);
                        if (!logicalExpression.args.isEmpty()) {
                            addToCriteria(logicalExpression.toCriterion());
                        }
                        associationStack.remove(associationStack.size() - 1);
                        targetClass = oldTargetClass;
                        return name;
                    } catch (IllegalArgumentException ignored) {
                        // Not a managed entity type - wrap the original exception to preserve stack trace
                        throw new IllegalArgumentException(
                                "Unable to locate attribute [" + name + "] on entity [" + entityType.getName() + "]", e);
                    }
                }

                if (attribute.isAssociation()) {
                    Class oldTargetClass = targetClass;
                    targetClass = getClassForAssociationType(attribute);
                    // a block on a collection keeps its inner join, as without the setting: only an association to one entity is a branch of the or
                    final boolean inOr = isInDisjunction() && !attribute.isCollection();
                    // a block on an association of the entity's own class is left-joined without the setting too, and asks
                    // for no associated entity: in an or it stays as it is, so the setting takes no row from it
                    final boolean branchOfOr = inOr && !hasMoreThanOneArg && !targetClass.equals(oldTargetClass);
                    if ((targetClass.equals(oldTargetClass) || branchOfOr) && !hasMoreThanOneArg) {
                        // default to left join if joining on the same table, or when the block is a branch of an
                        // "or": the entities without the association are still found by the other branches
                        joinType = org.hibernate.sql.JoinType.LEFT_OUTER_JOIN.getJoinTypeValue();
                    }
                    associationStack.add(name);
                    final String associationPath = getAssociationPath();
                    final boolean aliasExisted = aliasMap.containsKey(associationPath);
                    createAliasIfNeccessary(name, associationPath, joinType);
                    final String blockAlias = getLastAlias();
                    if (branchOfOr && !aliasExisted) {
                        leftBlockAliases.add(blockAlias);
                    }
                    // a block that is a branch of an "or" asks for an associated entity, and so does a block that
                    // reuses the left join of one, as it does when it makes the join itself; a block that names an inner
                    // join asks for it as well, as the join it reuses is not the inner join the caller asked for.
                    // (A join that the caller made, and a left join the caller named, are kept as the caller made them.)
                    final boolean explicitInnerJoin = hasMoreThanOneArg &&
                            joinType == org.hibernate.sql.JoinType.INNER_JOIN.getJoinTypeValue();
                    final boolean requiresAssociated = leftBlockAliases.contains(blockAlias) &&
                            (!hasMoreThanOneArg || explicitInnerJoin);
                    // the criteria within an association node are grouped with an implicit AND
                    logicalExpressionStack.add(new LogicalExpression(AND));
                    invokeClosureNode(callable);
                    aliasStack.remove(aliasStack.size() - 1);
                    if (!aliasInstanceStack.isEmpty()) {
                        aliasInstanceStack.remove(aliasInstanceStack.size() - 1);
                    }
                    LogicalExpression logicalExpression = logicalExpressionStack.remove(logicalExpressionStack.size() - 1);
                    if (requiresAssociated) {
                        requireAssociated(associationPath, blockAlias, logicalExpression, !inOr || explicitInnerJoin);
                    }
                    if (!logicalExpression.args.isEmpty()) {
                        addToCriteria(logicalExpression.toCriterion());
                    }
                    associationStack.remove(associationStack.size() - 1);
                    targetClass = oldTargetClass;

                    return name;
                }
                if (attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.ELEMENT_COLLECTION) {
                    // a collection of basic values (for example enums) is joined like an association and
                    // its values are restricted through Hibernate's 'elements' pseudo property
                    associationStack.add(name);
                    final String associationPath = getAssociationPath();
                    createAliasIfNeccessary(name, associationPath, joinType);
                    logicalExpressionStack.add(new LogicalExpression(AND));
                    basicCollectionBlock = true;
                    try {
                        invokeClosureNode(callable);
                    } finally {
                        basicCollectionBlock = false;
                    }
                    aliasStack.remove(aliasStack.size() - 1);
                    if (!aliasInstanceStack.isEmpty()) {
                        aliasInstanceStack.remove(aliasInstanceStack.size() - 1);
                    }
                    LogicalExpression logicalExpression = logicalExpressionStack.remove(logicalExpressionStack.size() - 1);
                    if (!logicalExpression.args.isEmpty()) {
                        addToCriteria(logicalExpression.toCriterion());
                    }
                    associationStack.remove(associationStack.size() - 1);
                    return name;
                }
                if (attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED) {
                    associationStack.add(name);
                    logicalExpressionStack.add(new LogicalExpression(AND));
                    Class oldTargetClass = targetClass;
                    targetClass = pd.getPropertyType();
                    invokeClosureNode(callable);
                    targetClass = oldTargetClass;
                    LogicalExpression logicalExpression = logicalExpressionStack.remove(logicalExpressionStack.size() - 1);
                    if (!logicalExpression.args.isEmpty()) {
                        addToCriteria(logicalExpression.toCriterion());
                    }
                    associationStack.remove(associationStack.size() - 1);
                    return name;
                }
            }
        }
        else if (args.length == 1 && args[0] != null) {
            if (criteria == null) {
                throwRuntimeException(new IllegalArgumentException("call to [" + name + "] not supported here"));
            }

            Object value = args[0];
            Criterion c = null;
            if (name.equals(ID_EQUALS)) {
                return eq("id", value);
            }

            if (name.equals(IS_NULL) ||
                    name.equals(IS_NOT_NULL) ||
                    name.equals(IS_EMPTY) ||
                    name.equals(IS_NOT_EMPTY)) {
                if (!(value instanceof String)) {
                    throwRuntimeException(new IllegalArgumentException("call to [" + name + "] with value [" +
                            value + "] requires a String value."));
                }
                String propertyName = calculatePropertyName((String) value);
                if (name.equals(IS_NULL)) {
                    c = Restrictions.isNull(propertyName);
                }
                else if (name.equals(IS_NOT_NULL)) {
                    c = Restrictions.isNotNull(propertyName);
                }
                else if (name.equals(IS_EMPTY)) {
                    c = Restrictions.isEmpty(propertyName);
                }
                else if (name.equals(IS_NOT_EMPTY)) {
                    c = Restrictions.isNotEmpty(propertyName);
                }
            }

            if (c != null) {
                return addToCriteria(c);
            }
        }

        throw new MissingMethodException(name, getClass(), args);
    }

    protected abstract Object executeUniqueResultWithProxyUnwrap();

    protected abstract List createPagedResultList(Map args);

    private boolean isAssociationQueryMethod(Object[] args) {
        return args.length == 1 && args[0] instanceof Closure;
    }

    private boolean isAssociationQueryWithJoinSpecificationMethod(Object[] args) {
        return args.length == 2 && (args[0] instanceof Number) && (args[1] instanceof Closure);
    }

    private boolean isInDisjunction() {
        if (datastore == null || !(datastore.getMappingContext() instanceof HibernateMappingContext) ||
                !((HibernateMappingContext) datastore.getMappingContext()).isLeftJoinAssociationInOr()) {
            return false;
        }
        for (LogicalExpression expression : logicalExpressionStack) {
            if (OR.equals(expression.name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Requires the entity that an association block joined with a left join, as an inner join would. A missing associated
     * entity is a null that a null test in the block would match.
     *
     * @param associationPath The path of the association from the queried class
     * @param alias The alias of the join
     * @param block The criteria of the block
     * @param ofWholeQuery Whether the whole query requires the entity, not only the branch of an "or" that the block is
     */
    private void requireAssociated(String associationPath, String alias, LogicalExpression block, boolean ofWholeQuery) {
        AssociationRequirement associated = new AssociationRequirement(associationPath, alias, identifierNameOf(targetClass));
        associationRequirements.add(associated);
        if (ofWholeQuery || block.args.isEmpty()) {
            // a block without criteria is not a branch of the "or"
            criteria.add(associated);
            return;
        }
        LogicalExpression negation = negationInDisjunction();
        if (negation == null) {
            block.args.add(0, associated);
        }
        else {
            negation.required.add(associated);
        }
    }

    /**
     * The name of a property that is null exactly when the entity is missing: the identifier property, or the first
     * component of a composite identifier that Hibernate names no property for. An ordinary property named "id" is not
     * the identifier.
     */
    private String identifierNameOf(Class<?> type) {
        ClassMetadata metadata = sessionFactory.getClassMetadata(type);
        if (metadata == null) {
            return "id";
        }
        String name = metadata.getIdentifierPropertyName();
        if (name != null) {
            return name;
        }
        if (metadata.getIdentifierType() instanceof CompositeType composite && composite.getPropertyNames().length > 0) {
            return composite.getPropertyNames()[0];
        }
        return "id";
    }

    /** The outermost "not" around the current block that is inside the nearest "or", or null. */
    private LogicalExpression negationInDisjunction() {
        LogicalExpression negation = null;
        for (int i = logicalExpressionStack.size() - 1; i >= 0; i--) {
            LogicalExpression expression = logicalExpressionStack.get(i);
            if (OR.equals(expression.name)) {
                break;
            }
            if (NOT.equals(expression.name)) {
                negation = expression;
            }
        }
        return negation;
    }

    private void createAliasIfNeccessary(String associationName, String associationPath, int joinType) {
        String newAlias;
        if (aliasMap.containsKey(associationPath)) {
            newAlias = aliasMap.get(associationPath);
        }
        else {
            aliasCount++;
            newAlias = associationName + ALIAS + aliasCount;
            aliasMap.put(associationPath, newAlias);
            aliasInstanceStack.add(createAlias(associationPath, newAlias, joinType));
        }
        aliasStack.add(newAlias);
    }

    private String getAssociationPath() {
        StringBuilder fullPath = new StringBuilder();
        for (Object anAssociationStack : associationStack) {
            String propertyName = (String) anAssociationStack;
            if (fullPath.length() > 0) fullPath.append(".");
            fullPath.append(propertyName);
        }
        return fullPath.toString();
    }

    private boolean isCriteriaConstructionMethod(String name, Object[] args) {
        return (name.equals(LIST_CALL) && args.length == 2 && args[0] instanceof Map && args[1] instanceof Closure) ||
                (name.equals(ROOT_CALL) ||
                        name.equals(ROOT_DO_CALL) ||
                        name.equals(LIST_CALL) ||
                        name.equals(LIST_DISTINCT_CALL) ||
                        name.equals(GET_CALL) ||
                        name.equals(COUNT_CALL) ||
                        name.equals(SCROLL_CALL) && args.length == 1 && args[0] instanceof Closure);
    }

    public Criteria buildCriteria(Closure<?> criteriaClosure) {
        createCriteriaInstance();
        criteriaClosure.setDelegate(this);
        criteriaClosure.call();
        applyRequestedJoinTypes();
        applyRequestedOrders();
        requestedJoinTypes.clear();
        supersededJoinTypes.clear();
        return criteria;
    }

    protected abstract void createCriteriaInstance();

    protected abstract void cacheCriteriaMapping();

    private void invokeClosureNode(Object args) {
        Closure<?> callable = (Closure<?>) args;
        callable.setDelegate(this);
        callable.setResolveStrategy(Closure.DELEGATE_FIRST);
        callable.call();
    }

    /**
     * adds and returns the given criterion to the currently active criteria set.
     * this might be either the root criteria or a currently open
     * LogicalExpression.
     */
    protected Criterion addToCriteria(Criterion c) {
        if (!logicalExpressionStack.isEmpty()) {
            logicalExpressionStack.get(logicalExpressionStack.size() - 1).args.add(c);
        }
        else {
            criteria.add(c);
        }
        return c;
    }

    /**
     * Add order directly to criteria.
     */
    private static void addOrder(Criteria c, String sort, String order, boolean ignoreCase) {
        if (HibernateQueryConstants.ORDER_DESC.equals(order)) {
            c.addOrder(ignoreCase ? Order.desc(sort).ignoreCase() : Order.desc(sort));
        }
        else {
            c.addOrder(ignoreCase ? Order.asc(sort).ignoreCase() : Order.asc(sort));
        }
    }

    /**
     * Checks if the given property name refers to a Basic collection type
     * (e.g. hasMany: [schools: String]). Basic collections are stored in
     * a separate join table and require special handling for 'in' queries.
     */
    private boolean isBasicCollectionProperty(String propertyName) {
        if (basicCollectionBlock) {
            return false;
        }
        if (datastore == null) {
            return false;
        }
        PersistentEntity entity = datastore.getMappingContext().getPersistentEntity(targetClass.getName());
        if (entity == null) {
            return false;
        }
        PersistentProperty property = entity.getPropertyByName(propertyName);
        return property instanceof Basic;
    }

    /**
     * Returns the alias of the join to a collection of basic values. A join that this builder already
     * recorded for the collection is reused.
     *
     * @param propertyName The name of the collection, qualified with the alias of the association block it is in
     * @return The alias, which has no dot as Hibernate reads the part before a dot as another alias
     */
    private String basicCollectionAlias(String propertyName) {
        String alias = aliasMap.get(getWholeAssociationPath(propertyName));
        if (alias == null) {
            alias = propertyName.replace('.', '_') + ALIAS;
            createAlias(propertyName, alias);
        }
        return alias;
    }

    /**
     * Returns the criteria instance
     * @return The criteria instance
     */
    public Criteria getInstance() {
        return criteria;
    }

    /**
     * Set whether a unique result should be returned
     * @param uniqueResult True if a unique result should be returned
     */
    public void setUniqueResult(boolean uniqueResult) {
        this.uniqueResult = uniqueResult;
    }

    /**
     * Join an association using the specified join-type, assigning an alias
     * to the joined association.
     * sub
     * The joinType is expected to be one of CriteriaSpecification.INNER_JOIN (the default),
     * CriteriaSpecificationFULL_JOIN, or CriteriaSpecificationLEFT_JOIN.
     *
     * @param associationPath A dot-seperated property path
     * @param alias The alias to assign to the joined association (for later reference).
     * @param joinType The type of join to use.
     *
     * @return this (for method chaining)
     * @throws org.hibernate.HibernateException Indicates a problem creating the sub criteria
     */
    public abstract Criteria createAlias(String associationPath, String alias, int joinType);

    protected abstract Class getClassForAssociationType(Attribute<?, ?> type);

    /**
     * An order that the criteria request, see {@link #applyRequestedOrders()}: either the order
     * itself or, for a property of an association, the path of the property and where the order
     * was requested, from which the order is made once the joins of the criteria are known.
     */
    private static final class RequestedOrder {

        final Order order;
        final String[] tokens;
        final Function<String, Order> orderFactory;
        final Class<?> targetClass;
        final String associationPath;
        final String alias;

        RequestedOrder(Order order) {
            this.order = order;
            this.tokens = null;
            this.orderFactory = null;
            this.targetClass = null;
            this.associationPath = null;
            this.alias = null;
        }

        RequestedOrder(String[] tokens, Function<String, Order> orderFactory, Class<?> targetClass, String associationPath, String alias) {
            this.order = null;
            this.tokens = tokens;
            this.orderFactory = orderFactory;
            this.targetClass = targetClass;
            this.associationPath = associationPath;
            this.alias = alias;
        }
    }

    /**
     * instances of this class are pushed onto the logicalExpressionStack
     * to represent all the unfinished "and", "or", and "not" expressions.
     */
    protected class LogicalExpression {
        public final Object name;
        public final List<Criterion> args = new ArrayList<>();
        /** For a "not" inside an "or", what the blocks inside it require, which the negation must not turn around. */
        final List<Criterion> required = new ArrayList<>();

        public LogicalExpression(Object name) {
            this.name = name;
        }

        public Criterion toCriterion() {
            if (name.equals(NOT)) {
                if (args.isEmpty()) {
                    throwRuntimeException(new IllegalArgumentException("Logical expression [not] must contain at least 1 expression"));
                    return null;
                }
                // treat multiple sub-criteria as an implicit "OR"
                Criterion negation = Restrictions.not(args.size() == 1 ?
                        args.get(0) : buildJunction(Restrictions.disjunction(), args));
                return required.isEmpty() ? negation : buildJunction(Restrictions.conjunction(), required).add(negation);
            }

            if (name.equals(AND)) {
                return buildJunction(Restrictions.conjunction(), args);
            }

            if (name.equals(OR)) {
                return buildJunction(Restrictions.disjunction(), args);
            }

            throwRuntimeException(new IllegalStateException("Logical expression [" + name + "] not handled!"));
            return null;
        }

        // add the Criterion objects in the given list to the given junction.
        public Junction buildJunction(Junction junction, List<Criterion> criterions) {
            for (Criterion c : criterions) {
                junction.add(c);
            }

            return junction;
        }
    }

    /**
     * Throws a runtime exception where necessary to ensure the session gets closed
     */
    protected void throwRuntimeException(RuntimeException t) {
        closeSessionFollowingException();
        throw t;
    }

    private void closeSessionFollowingException() {
        closeSession();
        criteria = null;
    }

    /**
     * Closes the session if it is copen
     */
    protected void closeSession() {
        if (hibernateSession != null && hibernateSession.isOpen() && !participate) {
            hibernateSession.close();
        }
    }

    public int getDefaultFlushMode() {
        return defaultFlushMode;
    }

    public void setDefaultFlushMode(int defaultFlushMode) {
        this.defaultFlushMode = defaultFlushMode;
    }
}
