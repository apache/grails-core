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
package grails.orm;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import groovy.lang.Closure;
import groovy.lang.DelegatesTo;
import groovy.lang.GroovyObjectSupport;
import groovy.util.logging.Slf4j;

import jakarta.persistence.FetchType;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.PluralAttribute;

import org.hibernate.FetchMode;
import org.hibernate.SessionFactory;
import org.hibernate.type.BasicTypeReference;
import org.hibernate.type.StandardBasicTypes;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import grails.gorm.DetachedCriteria;
import grails.gorm.MultiTenant;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.BuildableCriteria;
import org.grails.datastore.mapping.query.api.Criteria;
import org.grails.datastore.mapping.query.api.ProjectionList;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.orm.hibernate.GrailsHibernateTemplate;
import org.grails.orm.hibernate.HibernateDatastore;
import org.grails.orm.hibernate.HibernateSession;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.query.Hibernate7CountProjection;
import org.grails.orm.hibernate.query.HibernateAlias;
import org.grails.orm.hibernate.query.HibernateQuery;
import org.grails.orm.hibernate.query.SqlGroupProjection;
import org.grails.orm.hibernate.query.SqlProjection;
import org.grails.orm.hibernate.query.SqlRestriction;
import org.grails.orm.hibernate.query.SqlSyntax;
import org.grails.orm.hibernate.support.hibernate7.SessionHolder;

/**
 * Implements the GORM criteria DSL for Hibernate 7+. The builder exposes a Groovy-closure DSL that
 * is translated into JPA Criteria queries via {@link HibernateQuery}. It is the backing
 * implementation for the {@code createCriteria()} and {@code withCriteria()} dynamic static methods
 * that GORM adds to every domain class.
 *
 * <h2>DSL usage via domain class</h2>
 *
 * <pre>
 *         def c = Account.createCriteria()
 *         def results = c.list {
 *             projections {
 *                 groupProperty("branch")
 *             }
 *             like("holderFirstName", "Fred%")
 *             and {
 *                 between("balance", 500, 1000)
 *                 eq("branch", "London")
 *             }
 *             maxResults(10)
 *             order("holderLastName", "desc")
 *             cache(true)
 *             readOnly(true)
 *         }
 * </pre>
 *
 * <h2>Advanced Features</h2>
 *
 * <p>The builder supports several advanced Hibernate features:
 *
 * <ul>
 *   <li><b>Pessimistic Locking:</b> Use {@code lock(true)} to obtain a pessimistic write lock.
 *   <li><b>Query Caching:</b> Use {@code cache(true)} to enable query caching for the results.
 *   <li><b>Read-Only Mode:</b> Use {@code readOnly(true)} to disable dirty checking for loaded
 *       entities.
 *   <li><b>Fetch Mode:</b> Use {@code fetchMode("association", FetchMode.JOIN)} to specify Eager/Lazy
 *       fetching strategies.
 * </ul>
 *
 * <h2>Programmatic instantiation</h2>
 *
 * <p>The builder requires a {@link SessionFactory}, the target persistent class, and the {@link
 * org.grails.orm.hibernate.HibernateDatastore} that owns the session:
 *
 * <pre>
 *      new HibernateCriteriaBuilder(Account, sessionFactory, datastore).list {
 *         eq("firstName", "Fred")
 *      }
 * </pre>
 *
 * <h2>Architecture</h2>
 *
 * <p>Closure method calls in the DSL are dispatched through {@code invokeMethod} → {@code
 * CriteriaMethodInvoker} → {@link HibernateQuery}, which translates each GORM constraint into the
 * equivalent JPA Criteria predicate. {@link DetachedCriteria} can also be passed in
 * place of a closure to support multi-tenant and reusable query fragments.
 *
 * To customise which methods are handled, either extend {@link CriteriaMethodInvoker} and inject it
 * via {@link #setCriteriaMethodInvoker(CriteriaMethodInvoker)}, or subclass this class directly.
 *
 * @author Graeme Rocher
 * @see HibernateQuery
 * @see DetachedCriteria
 */
@Slf4j
@SuppressWarnings("PMD.AvoidDuplicateLiterals")
public class HibernateCriteriaBuilder extends GroovyObjectSupport implements BuildableCriteria, ProjectionList {
    private final SessionFactory sessionFactory;
    private final boolean participate;
    private final org.hibernate.query.criteria.HibernateCriteriaBuilder cb;
    private HibernateQuery hibernateQuery;
    private Class<?> targetClass;
    private CriteriaQuery<?> criteriaQuery;
    private boolean uniqueResult = false;

    @SuppressWarnings("PMD.AvoidFieldNameMatchingMethodName")
    private boolean scroll;

    @SuppressWarnings("PMD.AvoidFieldNameMatchingMethodName")
    private boolean count;

    private boolean paginationEnabledList = false;
    private int defaultFlushMode;

    @SuppressWarnings("PMD.AvoidFieldNameMatchingMethodName")
    private boolean distinct = false;
    private CriteriaMethodInvoker criteriaMethodInvoker;

    @SuppressWarnings({"rawtypes", "PMD.CloseResource"})
    public HibernateCriteriaBuilder(Class targetClass, SessionFactory sessionFactory, HibernateDatastore datastore) {
        this.targetClass = targetClass;
        setDatastore(datastore);
        this.sessionFactory = sessionFactory;
        this.cb = sessionFactory.getCriteriaBuilder();
        if (TransactionSynchronizationManager.hasResource(sessionFactory)) {
            this.participate = true;
        } else {
            this.participate = false;
            var session = sessionFactory.openSession();
            TransactionSynchronizationManager.bindResource(sessionFactory, new SessionHolder(session));
        }
        HibernateSession session = (HibernateSession) datastore.connect();
        hibernateQuery = new HibernateQuery(
                session, (GrailsHibernatePersistentEntity) datastore.getMappingContext().getPersistentEntity(targetClass.getName()));
        hibernateQuery.setRowForEachElement(true);
        setDefaultFlushMode(GrailsHibernateTemplate.FLUSH_AUTO);
        criteriaMethodInvoker = new CriteriaMethodInvoker(this);
    }

    public static final String ALIAS_SEPARATOR = ":";

    // The types a sqlProjection or sqlGroupProjection takes in the criteria DSL, as on Hibernate 5
    public static final BasicTypeReference<?> BOOLEAN = StandardBasicTypes.BOOLEAN;
    public static final BasicTypeReference<?> YES_NO = StandardBasicTypes.YES_NO;
    public static final BasicTypeReference<?> BYTE = StandardBasicTypes.BYTE;
    public static final BasicTypeReference<?> CHARACTER = StandardBasicTypes.CHARACTER;
    public static final BasicTypeReference<?> SHORT = StandardBasicTypes.SHORT;
    public static final BasicTypeReference<?> INTEGER = StandardBasicTypes.INTEGER;
    public static final BasicTypeReference<?> LONG = StandardBasicTypes.LONG;
    public static final BasicTypeReference<?> FLOAT = StandardBasicTypes.FLOAT;
    public static final BasicTypeReference<?> DOUBLE = StandardBasicTypes.DOUBLE;
    public static final BasicTypeReference<?> BIG_DECIMAL = StandardBasicTypes.BIG_DECIMAL;
    public static final BasicTypeReference<?> BIG_INTEGER = StandardBasicTypes.BIG_INTEGER;
    public static final BasicTypeReference<?> STRING = StandardBasicTypes.STRING;
    public static final BasicTypeReference<?> NUMERIC_BOOLEAN = StandardBasicTypes.NUMERIC_BOOLEAN;
    public static final BasicTypeReference<?> TRUE_FALSE = StandardBasicTypes.TRUE_FALSE;
    public static final BasicTypeReference<?> URL = StandardBasicTypes.URL;
    public static final BasicTypeReference<?> TIME = StandardBasicTypes.TIME;
    public static final BasicTypeReference<?> DATE = StandardBasicTypes.DATE;
    public static final BasicTypeReference<?> TIMESTAMP = StandardBasicTypes.TIMESTAMP;
    public static final BasicTypeReference<?> CALENDAR = StandardBasicTypes.CALENDAR;
    public static final BasicTypeReference<?> CALENDAR_DATE = StandardBasicTypes.CALENDAR_DATE;
    public static final BasicTypeReference<?> CLASS = StandardBasicTypes.CLASS;
    public static final BasicTypeReference<?> LOCALE = StandardBasicTypes.LOCALE;
    public static final BasicTypeReference<?> CURRENCY = StandardBasicTypes.CURRENCY;
    public static final BasicTypeReference<?> TIMEZONE = StandardBasicTypes.TIMEZONE;
    public static final BasicTypeReference<?> UUID_BINARY = StandardBasicTypes.UUID_BINARY;
    public static final BasicTypeReference<?> UUID_CHAR = StandardBasicTypes.UUID_CHAR;
    public static final BasicTypeReference<?> BINARY = StandardBasicTypes.BINARY;
    public static final BasicTypeReference<?> WRAPPER_BINARY = StandardBasicTypes.BINARY_WRAPPER;
    public static final BasicTypeReference<?> IMAGE = StandardBasicTypes.IMAGE;
    public static final BasicTypeReference<?> BLOB = StandardBasicTypes.BLOB;
    public static final BasicTypeReference<?> MATERIALIZED_BLOB = StandardBasicTypes.MATERIALIZED_BLOB;
    public static final BasicTypeReference<?> CHAR_ARRAY = StandardBasicTypes.CHAR_ARRAY;
    public static final BasicTypeReference<?> CHARACTER_ARRAY = StandardBasicTypes.CHARACTER_ARRAY;
    public static final BasicTypeReference<?> TEXT = StandardBasicTypes.TEXT;
    public static final BasicTypeReference<?> CLOB = StandardBasicTypes.CLOB;
    public static final BasicTypeReference<?> MATERIALIZED_CLOB = StandardBasicTypes.MATERIALIZED_CLOB;
    public static final BasicTypeReference<?> SERIALIZABLE = StandardBasicTypes.SERIALIZABLE;

    private static String getFullyQualifiedColumn(String propertyName, String alias) {
        return (Objects.nonNull(alias) ? alias + ALIAS_SEPARATOR : "") + propertyName;
    }

    public Criteria exists(Closure subquery) {
        return exists(new DetachedCriteria(targetClass).build(subquery));
    }

    public Criteria notExists(Closure subquery) {
        return notExists(new DetachedCriteria(targetClass).build(subquery));
    }

    public final void setDatastore(HibernateDatastore datastore) {
        if (MultiTenant.class.isAssignableFrom(targetClass) &&
                datastore.getMultiTenancyMode() == MultiTenancySettings.MultiTenancyMode.DISCRIMINATOR) {
            datastore.enableMultiTenancyFilter();
        }
    }

    public Criteria createAlias(String associationPath, String alias) {
        var criteria = hibernateQuery.getDetachedCriteria();
        String path = pathFromDeclaredAlias(criteria, associationPath, alias);
        // an alias without a join type joins its association with the join type that the query requests for it, also
        // one that a later fetch mode replaced, as with Hibernate 5; the request and the fetch mode stay as they are.
        // The join type that an earlier alias of the path configured is the type of that alias, which has a join of
        // its own
        boolean aliased = criteria.getCriteria().stream()
                .anyMatch(criterion -> criterion instanceof HibernateAlias declared && declared.path().equals(path));
        JoinType requested = null;
        if (!aliased) {
            requested = criteria.getJoinTypes().get(path);
            if (requested == null) {
                requested = criteria.getSupersededJoinTypes().get(path);
            }
        }
        return requested != null ? addAlias(criteria, path, alias, requested, false) :
                addAlias(criteria, path, alias, JoinType.INNER, true);
    }

    public Criteria createAlias(
            String associationPath, String alias, int joinType) {
        var criteria = hibernateQuery.getDetachedCriteria();
        String path = pathFromDeclaredAlias(criteria, associationPath, alias);
        JoinType aliasJoinType = convertFromInt(joinType);
        if (!(criteria instanceof DetachedAssociationCriteria<?>)) {
            // the fetch argument of the query does not replace the join type of the alias
            criteriaMethodInvoker.typedJoin(path);
            JoinType requested = criteria.getJoinTypes().get(path);
            if (requested != null && requested != aliasJoinType && hibernateQuery.getFetchJoinPaths().contains(path)) {
                // the fetch that the earlier join asked for joins the path with the join type of the alias, in a
                // join of its own
                hibernateQuery.aliasReplacesJoinType(path);
            }
        }
        return addAlias(criteria, path, alias, aliasJoinType, true);
    }

    private Criteria addAlias(DetachedCriteria<?> criteria, String path, String alias, JoinType joinType, boolean requestJoinType) {
        criteria.getCriteria().add(new HibernateAlias(path, alias, joinType));
        if (path.contains(ALIAS_SEPARATOR) || criteria.getPersistentEntity().getPropertyByName(path) instanceof Basic) {
            return this;
        }
        criteria.createAlias(path, alias);
        if (requestJoinType) {
            criteria.join(path, joinType);
        }
        return this;
    }

    /**
     * Resolves the path of an alias that starts with an alias the criteria already declare, as
     * {@code createAlias('f.tag', 't')} does after {@code createAlias('favorite', 'f')}. The first alias of an
     * association path shares the join of that path, so the path continues the path of that alias
     * ({@code favorite.tag}) and shares its joins. A later alias of the same path has a join of its own: the
     * path then names that alias, followed by {@link #ALIAS_SEPARATOR} ({@code f2:tag}), and is joined from it.
     *
     * @return the path the alias is registered with, which is the given path when it starts with an association
     */
    private static String pathFromDeclaredAlias(DetachedCriteria<?> criteria, String associationPath, String alias) {
        int dot = associationPath.indexOf('.');
        if (dot < 0 || associationPath.substring(0, dot).equals(alias)) {
            return associationPath;
        }
        List<HibernateAlias> declared = new ArrayList<>();
        for (Query.Criterion criterion : criteria.getCriteria()) {
            if (criterion instanceof HibernateAlias declaredAlias) {
                declared.add(declaredAlias);
            }
        }
        int rootIndex = lastIndexOfAlias(declared, associationPath.substring(0, dot), declared.size());
        if (rootIndex < 0) {
            return associationPath;
        }
        String rest = associationPath.substring(dot + 1);
        PersistentEntity entity = aliasedEntity(criteria.getPersistentEntity(), declared, rootIndex);
        for (String segment : rest.split("\\.")) {
            if (entity == null || !(entity.getPropertyByName(segment) instanceof Association<?> association)) {
                throw new IllegalArgumentException("Argument [" + associationPath + "] is not an association");
            }
            entity = association.getAssociatedEntity();
        }
        HibernateAlias root = declared.get(rootIndex);
        boolean sharesPathJoin = declared.stream()
                .filter(declaredAlias -> declaredAlias.path().equals(root.path()))
                .findFirst().filter(root::equals).isPresent();
        return sharesPathJoin ? root.path() + '.' + rest : root.alias() + ALIAS_SEPARATOR + rest;
    }

    private static int lastIndexOfAlias(List<HibernateAlias> declared, String alias, int end) {
        for (int i = end - 1; i >= 0; i--) {
            if (declared.get(i).alias().equals(alias)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * @return the entity the alias declared at the given position refers to, or {@code null} when its path
     * does not lead to an entity
     */
    private static PersistentEntity aliasedEntity(PersistentEntity queried, List<HibernateAlias> declared, int index) {
        String path = declared.get(index).path();
        PersistentEntity entity = queried;
        int separator = path.indexOf(ALIAS_SEPARATOR);
        if (separator >= 0) {
            int rootIndex = lastIndexOfAlias(declared, path.substring(0, separator), index);
            entity = rootIndex < 0 ? null : aliasedEntity(queried, declared, rootIndex);
            path = path.substring(separator + ALIAS_SEPARATOR.length());
        }
        for (String segment : path.split("\\.")) {
            entity = entity != null && entity.getPropertyByName(segment) instanceof Association<?> association ?
                    association.getAssociatedEntity() : null;
        }
        return entity;
    }

    /**
     * A projection that selects a property name
     *
     * @param propertyName The name of the property
     */
    private final java.util.ArrayDeque<String> projectionPath = new java.util.ArrayDeque<>();
    private boolean inProjections;

    boolean isInProjections() {
        return inProjections;
    }

    void setInProjections(boolean inProjections) {
        this.inProjections = inProjections;
    }

    /**
     * Opens an association block inside {@code projections { }}: a projection declared in the block is a projection
     * of a property of that association, reached through the path of the blocks that enclose it.
     */
    void pushProjectionPath(String association) {
        projectionPath.addLast(association);
    }

    void popProjectionPath() {
        projectionPath.removeLast();
    }

    private String projectionProperty(String propertyName) {
        if (propertyName == null || projectionPath.isEmpty()) {
            return propertyName;
        }
        return String.join(".", projectionPath) + "." + propertyName;
    }

    @Override
    public ProjectionList property(String propertyName) {
        hibernateQuery.projections().property(projectionProperty(propertyName));
        return this;
    }

    public Query.ProjectionList projections() {
        return hibernateQuery.projections();
    }

    /**
     * A projection that selects a distince property name
     *
     * @param propertyName The property name
     */
    @Override
    public ProjectionList distinct(String propertyName) {
        hibernateQuery.projections().distinct(projectionProperty(propertyName));
        return this;
    }

    /**
     * Adds a projection that allows the criteria to return the property average value
     *
     * @param propertyName The name of the property
     */
    @Override
    public ProjectionList avg(String propertyName) {
        hibernateQuery.projections().avg(projectionProperty(propertyName));
        return this;
    }

    /**
     * Use a join query
     *
     * @param associationPath The path of the association
     */
    @Override
    public BuildableCriteria join(String associationPath) {
        if (criteriaMethodInvoker.isInJunction()) {
            // inside and, or and not, join neither fetches nor joins an association that the criteria leave lazy, as
            // when the criteria evaluated the closure of the junction themselves. It is still a fetch mode, which
            // takes the place of a join type that was requested for the association before it: a fetch stays one,
            // with a left join, and an inner join that join requested inside a junction is no longer made
            hibernateQuery.fetchModeRequested(associationPath);
            DetachedCriteria<?> criteria = hibernateQuery.getDetachedCriteria();
            // an alias requests its join type as a fetch, and fetches nothing unless join or the fetch argument does
            boolean aliasOnly = !hibernateQuery.getFetchJoinPaths().contains(associationPath) &&
                    criteria.getCriteria().stream().anyMatch(criterion -> criterion instanceof HibernateAlias alias &&
                            alias.explicit() && alias.path().equals(associationPath));
            if (criteria.getFetchStrategies().get(associationPath) == FetchType.EAGER && !aliasOnly) {
                hibernateQuery.join(associationPath);
            }
        } else {
            // a fetch mode: the association is fetched with a left join, which never leaves out an instance
            hibernateQuery.join(associationPath);
        }
        return this;
    }

    @Override
    public BuildableCriteria join(String property, JoinType joinType) {
        if (criteriaMethodInvoker.isInJunction()) {
            // inside and, or and not, join gives the criteria the join type of the association and fetches nothing,
            // as it did when the criteria evaluated the closure of the junction themselves, so the bags of two joins
            // are not fetched together. The query still makes an inner join of a to-one association, which leaves
            // out the instances without one
            CriteriaMethodInvoker.joinWithoutFetch(hibernateQuery.getDetachedCriteria(), property, joinType);
            criteriaMethodInvoker.joinRequestedInJunction(hibernateQuery.getDetachedCriteria(), property);
            hibernateQuery.joinedInJunction(property, joinType);
        } else {
            hibernateQuery.join(property, joinType);
        }
        return this;
    }

    /**
     * Whether a pessimistic lock should be obtained.
     *
     * @param shouldLock True if it should
     */
    public void lock(boolean shouldLock) {
        hibernateQuery.lock(shouldLock);
    }

    /**
     * Use a select query
     *
     * @param associationPath The path of the association
     */
    @Override
    public BuildableCriteria select(String associationPath) {
        hibernateQuery.fetchModeRequested(associationPath);
        if (criteriaMethodInvoker.isInJunction()) {
            // inside and, or and not, select is only the fetch mode of the criteria, as it was when the criteria
            // evaluated the closure of the junction themselves, so the query still returns the queried class
            hibernateQuery.getDetachedCriteria().select(associationPath);
        } else {
            hibernateQuery.select(associationPath);
        }
        return this;
    }

    /**
     * Whether to use the query cache
     *
     * @param shouldCache True if the query should be cached
     */
    @Override
    public BuildableCriteria cache(boolean shouldCache) {
        hibernateQuery.cache(shouldCache);
        return this;
    }

    public BuildableCriteria maxResults(int max) {
        hibernateQuery.maxResults(max);
        return this;
    }

    /**
     * Whether to check for changes on the objects loaded
     *
     * @param readOnly True to disable dirty checking
     */
    @Override
    public BuildableCriteria readOnly(boolean readOnly) {
        hibernateQuery.setReadOnly(readOnly);
        return this;
    }

    @Override
    public Class<?> getTargetClass() {
        return targetClass;
    }

    public void setTargetClass(Class<?> targetClass) {
        this.targetClass = targetClass;
    }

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
        hibernateQuery.projections().add(new Hibernate7CountProjection(getFullyQualifiedColumn(projectionProperty(propertyName), alias)));
    }

    @Override
    public ProjectionList id() {
        hibernateQuery.projections().id();
        return this;
    }

    @Override
    public ProjectionList count() {
        return hibernateQuery.projections().count();
    }

    /**
     * Adds a projection that allows the criteria to return the distinct property count
     *
     * @param propertyName The name of the property
     */
    @Override
    public ProjectionList countDistinct(String propertyName) {
        return countDistinct(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to return the distinct property count
     *
     * @param propertyName The name of the property
     */
    @Override
    public ProjectionList groupProperty(String propertyName) {
        return groupProperty(propertyName, null);
    }

    @Override
    public ProjectionList distinct() {
        hibernateQuery.projections().distinct();
        return this;
    }

    /**
     * Adds a projection that allows the criteria to return the distinct property count
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public ProjectionList countDistinct(String propertyName, String alias) {
        hibernateQuery.projections().countDistinct(getFullyQualifiedColumn(projectionProperty(propertyName), alias));
        return this;
    }

    /**
     * Adds a projection that allows the criteria's result to be grouped by a property
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public ProjectionList groupProperty(String propertyName, String alias) {
        hibernateQuery.projections().groupProperty(getFullyQualifiedColumn(projectionProperty(propertyName), alias));
        return this;
    }

    /**
     * Adds a projection that allows the criteria to retrieve a maximum property value
     *
     * @param propertyName The name of the property
     */
    @Override
    public ProjectionList max(String propertyName) {
        return max(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to retrieve a maximum property value
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public ProjectionList max(String propertyName, String alias) {
        hibernateQuery.projections().max(getFullyQualifiedColumn(projectionProperty(propertyName), alias));
        return this;
    }

    /**
     * Adds a projection that allows the criteria to retrieve a minimum property value
     *
     * @param propertyName The name of the property
     */
    @Override
    public ProjectionList min(String propertyName) {
        return min(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to retrieve a minimum property value
     *
     * @param alias The alias to use
     */
    public ProjectionList min(String propertyName, String alias) {
        hibernateQuery.projections().min(getFullyQualifiedColumn(projectionProperty(propertyName), alias));
        return this;
    }

    /** Adds a projection that allows the criteria to return the row count */
    @Override
    public ProjectionList rowCount() {
        return count();
    }

    /**
     * Adds a projection that allows the criteria to retrieve the sum of the results of a property
     *
     * @param propertyName The name of the property
     */
    @Override
    public ProjectionList sum(String propertyName) {
        return sum(propertyName, null);
    }

    /**
     * Adds a projection that allows the criteria to retrieve the sum of the results of a property
     *
     * @param propertyName The name of the property
     * @param alias The alias to use
     */
    public ProjectionList sum(String propertyName, String alias) {
        hibernateQuery.projections().sum(getFullyQualifiedColumn(projectionProperty(propertyName), alias));
        return this;
    }

    /**
     * Sets the fetch mode of an associated path
     *
     * @param associationPath The name of the associated path
     * @param fetchMode The fetch mode to set
     */
    public void fetchMode(String associationPath, FetchMode fetchMode) {
        hibernateQuery.fetchModeRequested(associationPath);
        // only the join mode fetches the association with the query, as the fetch argument of a dynamic finder reads it
        if (fetchMode.equals(FetchMode.JOIN)) {
            hibernateQuery.getDetachedCriteria().join(associationPath);
        } else {
            hibernateQuery.getDetachedCriteria().select(associationPath);
        }
    }

    /**
     * Creates a Criterion that compares to class properties for equality
     *
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    @Override
    public Criteria eqProperty(String propertyName, String otherPropertyName) {
        hibernateQuery.eqProperty(propertyName, otherPropertyName);
        return this;
    }

    /**
     * Creates a Criterion that compares to class properties for !equality
     *
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    @Override
    public Criteria neProperty(String propertyName, String otherPropertyName) {
        hibernateQuery.neProperty(propertyName, otherPropertyName);
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is greater than the second property
     *
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    @Override
    public Criteria gtProperty(String propertyName, String otherPropertyName) {
        hibernateQuery.gtProperty(propertyName, otherPropertyName);
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is greater than or equal to the second
     * property
     *
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    @Override
    public Criteria geProperty(String propertyName, String otherPropertyName) {
        hibernateQuery.geProperty(propertyName, otherPropertyName);
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is less than the second property
     *
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    @Override
    public Criteria ltProperty(String propertyName, String otherPropertyName) {
        hibernateQuery.ltProperty(propertyName, otherPropertyName);
        return this;
    }

    /**
     * Creates a Criterion that tests if the first property is less than or equal to the second
     * property
     *
     * @param propertyName The first property name
     * @param otherPropertyName The second property name
     * @return A Criterion instance
     */
    @Override
    public Criteria leProperty(String propertyName, String otherPropertyName) {
        hibernateQuery.leProperty(propertyName, otherPropertyName);
        return this;
    }

    @Override
    public Criteria allEq(Map<String, Object> propertyValues) {
        hibernateQuery.allEq(propertyValues);
        return this;
    }

    /**
     * Creates a subquery criterion that ensures the given property is equal to all the given returned
     * values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Criteria eqAll(String propertyName, Closure<?> propertyValue) {
        return eqAll(propertyName, new DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Criteria gtAll(String propertyName, Closure<?> propertyValue) {
        return gtAll(propertyName, new DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Criteria ltAll(String propertyName, Closure<?> propertyValue) {
        return ltAll(propertyName, new DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Criteria geAll(String propertyName, Closure<?> propertyValue) {
        return geAll(propertyName, new DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Criteria leAll(String propertyName, Closure<?> propertyValue) {
        return leAll(propertyName, new DetachedCriteria(targetClass).build(propertyValue));
    }

    /**
     * Creates a subquery criterion that ensures the given property is equal to all the given returned
     * values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria eqAll(String propertyName, @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        hibernateQuery.eqAll(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria gtAll(String propertyName, QueryableCriteria<?> propertyValue) {
        hibernateQuery.gtAll(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria gtSome(String propertyName, QueryableCriteria<?> propertyValue) {
        hibernateQuery.gtSome(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria gtSome(String propertyName, Closure<?> propertyValue) {
        return gtSome(propertyName, new DetachedCriteria<>(targetClass).build(propertyValue));
    }

    @Override
    public Criteria geSome(String propertyName, QueryableCriteria<?> propertyValue) {
        hibernateQuery.geSome(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria geSome(String propertyName, Closure<?> propertyValue) {
        return geSome(propertyName, new DetachedCriteria<>(targetClass).build(propertyValue));
    }

    @Override
    public Criteria ltSome(String propertyName, QueryableCriteria<?> propertyValue) {
        hibernateQuery.ltSome(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria ltSome(String propertyName, Closure<?> propertyValue) {
        return ltSome(propertyName, new DetachedCriteria<>(targetClass).build(propertyValue));
    }

    @Override
    public Criteria leSome(String propertyName, QueryableCriteria<?> propertyValue) {
        hibernateQuery.leSome(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria leSome(String propertyName, Closure<?> propertyValue) {
        return leSome(propertyName, new DetachedCriteria<>(targetClass).build(propertyValue));
    }

    @Override
    public Criteria in(String propertyName, QueryableCriteria<?> subquery) {
        return inList(propertyName, subquery);
    }

    @Override
    public Criteria inList(String propertyName, QueryableCriteria<?> subquery) {
        hibernateQuery.in(propertyName, subquery);
        return this;
    }

    @Override
    public Criteria in(String propertyName, Closure<?> subquery) {
        return inList(propertyName, new DetachedCriteria<>(targetClass).build(subquery));
    }

    @Override
    public Criteria inList(String propertyName, Closure<?> subquery) {
        return inList(propertyName, new DetachedCriteria<>(targetClass).build(subquery));
    }

    @Override
    public Criteria notIn(String propertyName, QueryableCriteria<?> subquery) {
        hibernateQuery.notIn(propertyName, subquery);
        return this;
    }

    @Override
    public Criteria notIn(String propertyName, Closure<?> subquery) {
        return notIn(propertyName, new DetachedCriteria<>(targetClass).build(subquery));
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria ltAll(String propertyName, @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        hibernateQuery.ltAll(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a subquery criterion that ensures the given property is greater than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria geAll(String propertyName, @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        hibernateQuery.geAll(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a subquery criterion that ensures the given property is less than all the given
     * returned values
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria leAll(String propertyName, @SuppressWarnings("rawtypes") QueryableCriteria propertyValue) {
        hibernateQuery.leAll(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a "greater than" Criterion based on the specified property name and value
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria gt(String propertyName, Object propertyValue) {
        hibernateQuery.gt(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria lte(String s, Object o) {
        return le(s, o);
    }

    /**
     * Creates a "greater than or equal to" Criterion based on the specified property name and value
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria ge(String propertyName, Object propertyValue) {
        hibernateQuery.ge(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a "less than" Criterion based on the specified property name and value
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria lt(String propertyName, Object propertyValue) {
        hibernateQuery.lt(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a "less than or equal to" Criterion based on the specified property name and value
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria le(String propertyName, Object propertyValue) {
        hibernateQuery.le(propertyName, propertyValue);
        return this;
    }

    @Override
    public Criteria idEquals(Object o) {
        return idEq(o);
    }

    @Override
    public Criteria exists(QueryableCriteria<?> subquery) {
        hibernateQuery.exists(subquery);
        return this;
    }

    @Override
    public Criteria notExists(QueryableCriteria<?> subquery) {
        hibernateQuery.notExits(subquery);
        return this;
    }

    @Override
    public Criteria isEmpty(String property) {
        hibernateQuery.isEmpty(property);
        return this;
    }

    @Override
    public Criteria isNotEmpty(String property) {
        hibernateQuery.isNotEmpty(property);
        return this;
    }

    @Override
    public Criteria isNull(String property) {
        hibernateQuery.isNull(property);
        return this;
    }

    @Override
    public Criteria isNotNull(String property) {
        hibernateQuery.isNotNull(property);
        return this;
    }

    @Override
    public Criteria and(Closure<?> callable) {
        hibernateQuery.and(criteriaMethodInvoker.evaluatedByBuilder(callable));
        return this;
    }

    @Override
    public Criteria or(Closure<?> callable) {
        hibernateQuery.or(criteriaMethodInvoker.evaluatedByBuilder(callable));
        return this;
    }

    @Override
    public Criteria not(Closure<?> callable) {
        hibernateQuery.not(criteriaMethodInvoker.evaluatedByBuilder(callable));
        return this;
    }

    /**
     * Creates an "equals" Criterion based on the specified property name and value. Case-sensitive.
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return A Criterion instance
     */
    @Override
    public Criteria eq(String propertyName, Object propertyValue) {
        return eq(propertyName, propertyValue, Collections.emptyMap());
    }

    @Override
    public Criteria idEq(Object o) {
        return eq("id", o);
    }

    /**
     * Creates an "equals" Criterion based on the specified property name and value. Supports
     * case-insensitive search if the <code>params</code> map contains <code>true</code> under the
     * 'ignoreCase' key.
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @param params optional map with customization parameters; currently only 'ignoreCase' is
     *     supported.
     * @return A Criterion instance
     */
    public Criteria eq(String propertyName, Object propertyValue, Map<?, ?> params) {
        if (Boolean.TRUE.equals(params.get("ignoreCase")) && propertyValue instanceof CharSequence) {
            hibernateQuery.eqIgnoreCase(propertyName, propertyValue.toString());
        } else {
            hibernateQuery.eq(propertyName, propertyValue);
        }
        return this;
    }

    @SuppressWarnings("rawtypes")
    public Criteria eq(Map params, String propertyName, Object propertyValue) {
        return eq(propertyName, propertyValue, params);
    }

    /**
     * Creates a Criterion with from the specified property name and "like" expression
     *
     * @param propertyName The property name
     * @param propertyValue The like value
     * @return A Criterion instance
     */
    @Override
    public Criteria like(String propertyName, Object propertyValue) {
        hibernateQuery.like(propertyName, propertyValue.toString());
        return this;
    }

    /**
     * Creates a Criterion with from the specified property name and "ilike" (a case sensitive version
     * of "like") expression
     *
     * @param propertyName The property name
     * @param propertyValue The ilike value
     * @return A Criterion instance
     */
    @Override
    public Criteria ilike(String propertyName, Object propertyValue) {
        hibernateQuery.ilike(propertyName, propertyValue.toString());
        return this;
    }

    /**
     * Applys a "in" contrain on the specified property
     *
     * @param propertyName The property name
     * @param values A collection of values
     * @return A Criterion instance
     */
    @Override
    @SuppressWarnings("rawtypes")
    public Criteria in(String propertyName, Collection values) {
        hibernateQuery.in(propertyName, values.stream().toList());
        return this;
    }

    /** Delegates to in as in is a Groovy keyword */
    @Override
    @SuppressWarnings("rawtypes")
    public Criteria inList(String propertyName, Collection values) {
        return in(propertyName, values);
    }

    /** Delegates to in as in is a Groovy keyword */
    @Override
    public Criteria inList(String propertyName, Object... values) {
        return in(propertyName, values);
    }

    /**
     * Applys a "in" contrain on the specified property
     *
     * @param propertyName The property name
     * @param values A collection of values
     * @return A Criterion instance
     */
    @Override
    public Criteria in(String propertyName, Object... values) {
        hibernateQuery.in(propertyName, List.of(values));
        return this;
    }

    /**
     * Orders by the specified property name (defaults to ascending)
     *
     * @param propertyName The property name to order by
     * @return A Order instance
     */
    @Override
    public Criteria order(String propertyName) {
        order(new Query.Order(propertyName));
        return this;
    }

    @Override
    public Criteria order(Query.Order o) {
        hibernateQuery.order(o);
        return this;
    }

    public Criteria firstResult(int offset) {
        hibernateQuery.firstResult(offset);
        return this;
    }

    /**
     * Orders by the specified property name and direction
     *
     * @param propertyName The property name to order by
     * @param directionString Either "asc" for ascending or "desc" for descending
     * @return A Order instance
     */
    @Override
    public Criteria order(String propertyName, String directionString) {
        Query.Order.Direction direction = Query.Order.Direction.DESC.name().equalsIgnoreCase(directionString) ?
                Query.Order.Direction.DESC :
                Query.Order.Direction.ASC;
        hibernateQuery.order(new Query.Order(propertyName, direction));
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property by size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     * @return A Criterion instance
     */
    @Override
    public Criteria sizeEq(String propertyName, int size) {
        hibernateQuery.sizeEq(propertyName, size);
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be greater than the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     * @return A Criterion instance
     */
    @Override
    public Criteria sizeGt(String propertyName, int size) {
        hibernateQuery.sizeGt(propertyName, size);
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be greater than or equal to the
     * given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     * @return A Criterion instance
     */
    @Override
    public Criteria sizeGe(String propertyName, int size) {
        hibernateQuery.sizeGe(propertyName, size);
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be less than or equal to the given
     * size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     * @return A Criterion instance
     */
    @Override
    public Criteria sizeLe(String propertyName, int size) {
        hibernateQuery.sizeLe(propertyName, size);
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be less than to the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     * @return A Criterion instance
     */
    @Override
    public Criteria sizeLt(String propertyName, int size) {
        hibernateQuery.sizeLt(propertyName, size);
        return this;
    }

    /**
     * Projects the value of a native SQL expression. {@code {alias}} in the SQL stands for the table alias of the
     * queried entity.
     *
     * @param sql SQL projecting a single value, optionally followed by {@code as} and the column alias
     * @param columnAlias the column alias of the projected value
     * @param type the type of the projected value: a {@code StandardBasicTypes} constant such as {@link #INTEGER},
     *     an {@code org.hibernate.type.Type} or a Java class
     * @return this projection list
     */
    public ProjectionList sqlProjection(String sql, String columnAlias, Object type) {
        return sqlProjection(sql, Collections.singletonList(columnAlias), Collections.singletonList(type));
    }

    /**
     * Projects the values of native SQL expressions, separated by commas. {@code {alias}} in the SQL stands for the
     * table alias of the queried entity.
     *
     * @param sql SQL projecting the values, each one optionally followed by {@code as} and its column alias
     * @param columnAliases the column alias of each projected value, in order
     * @param types the type of each projected value, in order: a {@code StandardBasicTypes} constant such as
     *     {@link #INTEGER}, an {@code org.hibernate.type.Type} or a Java class
     * @return this projection list
     * @throws IllegalArgumentException if the numbers of projected values, column aliases and types differ
     */
    public ProjectionList sqlProjection(String sql, List<String> columnAliases, List<?> types) {
        for (SqlProjection projection : closingSessionOnError(() -> SqlProjection.of(sql, columnAliases, types, sqlSyntax()))) {
            hibernateQuery.projections().add(projection);
        }
        return this;
    }

    /**
     * Projects the values of native SQL expressions, separated by commas, and groups the results by a native SQL
     * group by clause. {@code {alias}} in the SQL stands for the table alias of the queried entity.
     *
     * @param sql SQL projecting the values, each one optionally followed by {@code as} and its column alias
     * @param groupBy the group by clause: a single expression or a comma separated list of them
     * @param columnAliases the column alias of each projected value, in order
     * @param types the type of each projected value, in order: a {@code StandardBasicTypes} constant such as
     *     {@link #INTEGER}, an {@code org.hibernate.type.Type} or a Java class
     * @return this projection list
     * @throws IllegalArgumentException if the numbers of projected values, column aliases and types differ, or the
     *     group by clause is empty
     */
    public ProjectionList sqlGroupProjection(String sql, String groupBy, List<String> columnAliases, List<?> types) {
        List<SqlProjection> projections = closingSessionOnError(() -> SqlProjection.of(sql, columnAliases, types, sqlSyntax()));
        for (SqlGroupProjection groupProjection : closingSessionOnError(() -> SqlGroupProjection.of(groupBy, sqlSyntax()))) {
            hibernateQuery.projections().add(groupProjection);
        }
        for (SqlProjection projection : projections) {
            hibernateQuery.projections().add(projection);
        }
        return this;
    }

    /**
     * Returns the projections a DSL method creates, closing the session the builder opened if their arguments are
     * invalid, as {@link #throwRuntimeException(RuntimeException)} does.
     */
    private <T> T closingSessionOnError(Supplier<T> projections) {
        try {
            return projections.get();
        } catch (IllegalArgumentException e) {
            closeSessionFollowingException();
            throw e;
        }
    }

    /**
     * Restricts the results with a native SQL condition. {@code {alias}} in the SQL stands for the table alias of
     * the queried entity.
     *
     * @param sqlRestriction the SQL condition
     * @return this criteria
     */
    public Criteria sqlRestriction(String sqlRestriction) {
        return sqlRestriction(sqlRestriction, Collections.emptyList());
    }

    /**
     * Restricts the results with a native SQL condition whose {@code ?} placeholders are bound to the given values.
     * {@code {alias}} in the SQL stands for the table alias of the queried entity.
     *
     * @param sqlRestriction the SQL condition
     * @param values the values of the {@code ?} placeholders, in order, none of them {@code null}
     * @return this criteria
     * @throws IllegalArgumentException if the number of {@code ?} placeholders differs from the number of values,
     *     or a value is {@code null}
     */
    public Criteria sqlRestriction(String sqlRestriction, List<?> values) {
        hibernateQuery.add(closingSessionOnError(() -> SqlRestriction.of(sqlRestriction, values, sqlSyntax())));
        return this;
    }

    /** The syntax of the native SQL of the database the session factory connects to, in which the DSL's SQL is read. */
    private SqlSyntax sqlSyntax() {
        return SqlSyntax.forSessionFactory(sessionFactory);
    }

    /**
     * Creates a Criterion with from the specified property name and "rlike" (a regular expression
     * version of "like") expression
     *
     * @param propertyName The property name
     * @param propertyValue The ilike value
     * @return A Criterion instance
     */
    @Override
    public Criteria rlike(String propertyName, Object propertyValue) {
        hibernateQuery.rlike(propertyName, propertyValue.toString());
        return this;
    }

    /**
     * Creates a Criterion that contrains a collection property to be not equal to the given size
     *
     * @param propertyName The property name
     * @param size The size to constrain by
     * @return A Criterion instance
     */
    @Override
    public Criteria sizeNe(String propertyName, int size) {
        hibernateQuery.sizeNe(propertyName, size);
        return this;
    }

    /**
     * Creates a "not equal" Criterion based on the specified property name and value
     *
     * @param propertyName The property name
     * @param propertyValue The property value
     * @return The criterion object
     */
    @Override
    public Criteria ne(String propertyName, Object propertyValue) {
        hibernateQuery.ne(propertyName, propertyValue);
        return this;
    }

    /**
     * Creates a "between" Criterion based on the property name and specified lo and hi values
     *
     * @param propertyName The property name
     * @param lo The low value
     * @param hi The high value
     * @return A Criterion instance
     */
    @Override
    public Criteria between(String propertyName, Object lo, Object hi) {
        hibernateQuery.between(propertyName, lo, hi);
        return this;
    }

    @Override
    public Criteria gte(String s, Object o) {
        return ge(s, o);
    }

    @Override
    public Object list(@DelegatesTo(Criteria.class) Closure<?> c) {
        return invokeMethod(CriteriaMethods.LIST_CALL.getName(), new Object[] {c});
    }

    public List<?> list() {
        try {
            return hibernateQuery.list();
        } finally {
            resetQueryState();
        }
    }

    public Object singleResult() {
        try {
            return hibernateQuery.singleResult();
        } finally {
            resetQueryState();
        }
    }

    @Override
    public Object list(Map<String, ?> params, @DelegatesTo(Criteria.class) Closure<?> c) {
        return invokeMethod(CriteriaMethods.LIST_CALL.getName(), new Object[] {params, c});
    }

    @Override
    public Object listDistinct(@DelegatesTo(Criteria.class) Closure<?> c) {
        return invokeMethod(CriteriaMethods.LIST_DISTINCT_CALL.getName(), new Object[] {c});
    }

    @Override
    public Object get(@DelegatesTo(Criteria.class) Closure<?> c) {
        return invokeMethod(CriteriaMethods.GET_CALL.getName(), new Object[] {c});
    }

    @Override
    public Object scroll(@DelegatesTo(Criteria.class) Closure<?> c) {
        return invokeMethod(CriteriaMethods.SCROLL_CALL.getName(), new Object[] {c});
    }

    public JoinType convertFromInt(Integer from) {
        return switch (from) {
            case 1 -> JoinType.LEFT;
            case 2 -> JoinType.RIGHT;
            default -> JoinType.INNER;
        };
    }

    @SuppressWarnings("rawtypes")
    @Override
    public Object invokeMethod(String name, Object obj) {
        Object[] args = obj.getClass().isArray() ?
                (Object[]) obj :
                (obj instanceof Collection ? ((Collection) obj).toArray() : new Object[] {obj});
        return criteriaMethodInvoker.invokeMethod(name, args);
    }

    /**
     * Set this to customize the methods being supported
     * @param criteriaMethodInvoker
     */
    public void setCriteriaMethodInvoker(CriteriaMethodInvoker criteriaMethodInvoker) {
        this.criteriaMethodInvoker = criteriaMethodInvoker;
    }

    @Override
    public Object getProperty(String propertyName) {
        return super.getProperty(propertyName);
    }

    @Override
    public void setProperty(String propertyName, Object newValue) {
        super.setProperty(propertyName, newValue);
    }

    /**
     * Returns the criteria instance
     *
     * @return The criteria instance
     */
    public CriteriaQuery<?> getInstance() {
        return criteriaQuery;
    }

    /**
     * Ends a call: replaces the query with a new one and clears the result mode the call selected, so
     * nothing a call set, in its closure or through the builder, reaches the next call. A call runs with
     * what the builder holds when it starts. The query is replaced and not cleared because a paged
     * result list keeps the query it was built from, to count its total later.
     */
    void resetQueryState() {
        hibernateQuery = new HibernateQuery(
                (HibernateSession) hibernateQuery.getSession(), hibernateQuery.getEntity());
        hibernateQuery.setRowForEachElement(true);
        criteriaMethodInvoker.resetQueryState();
        uniqueResult = false;
        scroll = false;
        count = false;
        distinct = false;
        paginationEnabledList = false;
    }

    /** Set whether a unique result should be returned */
    public boolean isUniqueResult() {
        return uniqueResult;
    }

    public void setUniqueResult(boolean uniqueResult) {
        this.uniqueResult = uniqueResult;
    }

    public boolean isDistinct() {
        return distinct;
    }

    public void setDistinct(boolean distinct) {
        this.distinct = distinct;
    }

    public boolean isCount() {
        return count;
    }

    public void setCount(boolean count) {
        this.count = count;
    }

    public boolean isPaginationEnabledList() {
        return paginationEnabledList;
    }

    public void setPaginationEnabledList(boolean paginationEnabledList) {
        this.paginationEnabledList = paginationEnabledList;
    }

    public boolean isScroll() {
        return scroll;
    }

    public void setScroll(boolean scroll) {
        this.scroll = scroll;
    }

    public HibernateQuery getHibernateQuery() {
        return hibernateQuery;
    }

    public boolean isParticipate() {
        return participate;
    }

    public SessionFactory getSessionFactory() {
        return sessionFactory;
    }

    public org.hibernate.query.criteria.HibernateCriteriaBuilder getCriteriaBuilder() {
        return cb;
    }

    public Class<?> getClassForAssociationType(Attribute<?, ?> type) {
        if (type instanceof PluralAttribute) {
            return ((PluralAttribute<?, ?, ?>) type).getElementType().getJavaType();
        }
        return type.getJavaType();
    }

    /** Throws a runtime exception where necessary to ensure the session gets closed */
    public void throwRuntimeException(RuntimeException t) {
        closeSessionFollowingException();
        throw t;
    }

    @SuppressWarnings("PMD.NullAssignment")
    private void closeSessionFollowingException() {
        closeSession();
        criteriaQuery = null;
    }

    /** Closes the session if it is copen */
    public void closeSession() {
        if (!participate) {
            SessionHolder sessionHolder =
                    (SessionHolder) TransactionSynchronizationManager.unbindResource(sessionFactory);
            if (sessionHolder.getSession().isOpen()) {
                sessionHolder.getSession().close();
            }
        }
        hibernateQuery.getSession().disconnect();
    }

    public int getDefaultFlushMode() {
        return defaultFlushMode;
    }

    public final void setDefaultFlushMode(int defaultFlushMode) {
        this.defaultFlushMode = defaultFlushMode;
    }
}
