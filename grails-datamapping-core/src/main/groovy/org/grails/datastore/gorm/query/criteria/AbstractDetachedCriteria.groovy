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

package org.grails.datastore.gorm.query.criteria

import groovy.transform.CompileDynamic
import groovy.transform.CompileStatic
import groovy.transform.Internal
import groovy.transform.TypeCheckingMode

import jakarta.persistence.FetchType
import jakarta.persistence.criteria.JoinType

import org.grails.datastore.gorm.finders.FinderMethod
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.query.Projections
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.Restrictions
import org.grails.datastore.mapping.query.api.Criteria
import org.grails.datastore.mapping.query.api.ProjectionList
import org.grails.datastore.mapping.query.api.QueryableCriteria

/**
 * Abstract super class for DetachedCriteria implementations
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@CompileStatic
abstract class AbstractDetachedCriteria<T> implements Criteria, Cloneable {

    protected List<Query.Criterion> criteria = []
    protected List<Query.Order> orders = []
    protected List<Query.Projection> projections = []
    protected Class targetClass
    protected List<FinderMethod> dynamicFinders
    protected Integer defaultOffset
    protected Integer defaultMax

    protected List<Query.Junction> junctions = []
    protected PersistentEntity persistentEntity
    protected Map<String, FetchType> fetchStrategies = [:]
    protected Map<String, JoinType> joinTypes = [:]
    protected Map<String, JoinType> supersededJoinTypes = [:]
    protected Closure lazyQuery
    protected String alias
    protected String connectionName = ConnectionSource.DEFAULT
    protected Map<String, DetachedAssociationCriteria> associationCriteriaMap = [:]

    ProjectionList projectionList = new DetachedProjections(projections)

    /**
     * Constructs a DetachedCriteria instance target the given class and alias for the name
     * @param targetClass The target class
     * @param alias The root alias to be used in queries
     */
    AbstractDetachedCriteria(Class<T> targetClass, String alias = null) {
        this.targetClass = targetClass
        this.alias = alias
    }

    /**
     * @return Obtain the fetch strategies for each property
     */
    Map<String, FetchType> getFetchStrategies() {
        return Collections.unmodifiableMap(fetchStrategies)
    }

    /**
     * @return Obtain the join types
     */
    Map<String, JoinType> getJoinTypes() {
        return Collections.unmodifiableMap(joinTypes)
    }

    /**
     * The join types that were requested for an association before a fetch mode was requested for it
     * with {@link #join(String)} or {@link #select(String)}. The fetch mode replaces the join type,
     * but a datastore can still use the join type for the join that criteria on the association make.
     * The datastore implementations read it; it is not meant to be called by applications.
     *
     * @return The join types that a later fetch mode replaced
     */
    @Internal
    Map<String, JoinType> getSupersededJoinTypes() {
        return Collections.unmodifiableMap(supersededJoinTypes)
    }
    /**
     * @return The root alias to be used for the query
     */
    String getAlias() {
        return this.alias
    }

    /**
     * Sets the root alias to be used for the query
     * @param alias The alias
     * @return The alias
     */
    Criteria setAlias(String alias) {
        this.alias = alias
        return this
    }

    /**
     * If the underlying datastore supports aliases, then an alias is created for the given association
     *
     * @param associationPath The name of the association
     * @param alias The alias
     * @return This create
     */
    Criteria createAlias(String associationPath, String alias) {
        initialiseIfNecessary(targetClass)
        String writtenPath = associationPath
        DetachedAssociationCriteria startingAlias = declaredAliasStarting(associationPath)
        associationPath = pathFromDeclaredAlias(associationPath)
        // the first alias of an association names the path itself, so a path that starts with it is that path; a
        // later alias is a join of its own, and a path that starts with it has to continue from that join
        String pathFromAlias = null
        if (startingAlias != null) {
            if (startingAlias.pathFromAlias != null) {
                // the alias continues from a join that is not the first one of its path, so its own path continues
                // from that join too, as r.leaf does after createAlias('c2.related', 'r'): c2.related.leaf
                pathFromAlias = startingAlias.pathFromAlias + writtenPath.substring(writtenPath.indexOf('.'))
            }
            else if (!startingAlias.is(associationCriteriaMap[startingAlias.associationPath])) {
                pathFromAlias = writtenPath
            }
        }
        PersistentProperty prop
        if (associationPath.contains('.')) {
            def tokens = associationPath.split(/\./)
            def entity = this.persistentEntity
            for (t in tokens) {
                prop = entity.getPropertyByName(t)
                if (!(prop instanceof Association)) {
                    throw new IllegalArgumentException("Argument [$associationPath] is not an association")
                }
                else {
                    entity = ((Association) prop).associatedEntity
                }
            }
        }
        else {
            prop = persistentEntity.getPropertyByName(associationPath)
        }
        if (!(prop instanceof Association)) {
            throw new IllegalArgumentException("Argument [$associationPath] is not an association")
        }

        Association a = (Association) prop
        DetachedAssociationCriteria associationCriteria = associationCriteriaMap[associationPath]
        if (associationCriteria == null) {
            associationCriteria = new DetachedAssociationCriteria(a.associatedEntity.javaClass, a, associationPath, alias)
            associationCriteria.pathFromAlias = pathFromAlias
            associationCriteriaMap[associationPath] = associationCriteria
            add(associationCriteria)
        }
        else if (associationCriteria.alias == null || associationCriteria.alias == alias) {
            associationCriteria.setAlias(alias)
        }
        else if (keepsEveryAlias()) {
            // A second alias of a path that already has one is another declaration, not a rename of the first: it
            // is kept next to it, so both aliases reach the datastore, which decides whether they share a join.
            associationCriteria = new DetachedAssociationCriteria(a.associatedEntity.javaClass, a, associationPath, alias)
            associationCriteria.pathFromAlias = pathFromAlias
            add(associationCriteria)
        }
        else {
            associationCriteria.setAlias(alias)
        }
        return associationCriteria
    }

    /**
     * A path that starts with an alias this criteria declared earlier continues the path of that alias, so after
     * {@code createAlias('children', 'c')} the path {@code c.related} is {@code children.related}. A first segment
     * that is both an alias and a property of the entity names the alias.
     */
    private String pathFromDeclaredAlias(String associationPath) {
        DetachedAssociationCriteria starting = declaredAliasStarting(associationPath)
        starting == null ? associationPath : starting.associationPath + associationPath.substring(associationPath.indexOf('.'))
    }

    private DetachedAssociationCriteria declaredAliasStarting(String associationPath) {
        int dot = associationPath.indexOf('.')
        if (dot < 0) {
            return null
        }
        String head = associationPath.substring(0, dot)
        DetachedAssociationCriteria declared = aliasDeclaredIn(criteria, head)
        for (int i = 0; declared == null && i < junctions.size(); i++) {
            declared = aliasDeclaredIn(junctions[i].criteria, head)
        }
        declared
    }

    /**
     * An alias belongs to the whole query, so one declared inside an {@code and}, {@code or} or {@code not} block,
     * whether the block is still open or closed, is found as well.
     */
    private static DetachedAssociationCriteria aliasDeclaredIn(Collection<Query.Criterion> candidates, String head) {
        for (Query.Criterion criterion in candidates) {
            if (criterion instanceof DetachedAssociationCriteria && ((DetachedAssociationCriteria) criterion).alias == head) {
                return (DetachedAssociationCriteria) criterion
            }
            if (criterion instanceof Query.Junction) {
                DetachedAssociationCriteria inner = aliasDeclaredIn(((Query.Junction) criterion).criteria, head)
                if (inner != null) {
                    return inner
                }
            }
        }
        null
    }

    /**
     * Whether the datastore of the entity joins an association once for each alias declared for it. A datastore that
     * does not say so keeps the latest alias of an association path, as it always has.
     */
    protected boolean keepsEveryAlias() {
        def context = getPersistentEntity().mappingContext
        context instanceof MultipleAliasesMappingContext && ((MultipleAliasesMappingContext) context).multipleAliasesPerAssociationSupported
    }

    /**
     * Specifies whether a join query should be used (if join queries are supported by the underlying datastore)
     *
     * @param property The property
     * @return The query
     */
    Criteria join(String property) {
        fetchStrategies[property] = FetchType.EAGER
        supersedeJoinType(property)
        return this
    }

    /**
     * Specifies whether a join query should be used (if join queries are supported by the underlying datastore)
     *
     * @param property The property
     * @param joinType The join type
     * @return The query
     */
    Criteria join(String property, JoinType joinType) {
        fetchStrategies[property] = FetchType.EAGER
        joinTypes[property] = joinType
        supersededJoinTypes.remove(property)
        return this
    }

    /**
     * Specifies whether a select (lazy) query should be used (if join queries are supported by the underlying datastore)
     *
     * @param property The property
     * @return The query
     */
    Criteria select(String property) {
        fetchStrategies[property] = FetchType.LAZY
        supersedeJoinType(property)
        return this
    }

    /**
     * Replaces a join type that was requested for an association with the fetch mode that is now
     * requested for it, see {@link #getSupersededJoinTypes()}.
     */
    private void supersedeJoinType(String property) {
        JoinType joinType = joinTypes.remove(property)
        if (joinType != null) {
            supersededJoinTypes[property] = joinType
        }
    }

    T getPersistentClass() {
        (T) getPersistentEntity().getJavaClass()
    }

    PersistentEntity getPersistentEntity() {
        if (persistentEntity == null) initialiseIfNecessary(targetClass)
        return persistentEntity
    }

    @CompileStatic(TypeCheckingMode.SKIP)
    protected initialiseIfNecessary(Class<T> targetClass) {
        if (dynamicFinders != null) {
            return
        }

        try {
            dynamicFinders = targetClass.gormDynamicFinders
            persistentEntity = targetClass.gormPersistentEntity
        } catch (MissingPropertyException mpe) {
            throw new IllegalArgumentException("Class [$targetClass.name] is not a domain class")
        }
    }

    void add(Query.Criterion criterion) {
        applyLazyCriteria()
        if (criterion instanceof Query.PropertyCriterion) {
            if (criterion.value instanceof Closure) {
                criterion.value = buildQueryableCriteria((Closure) criterion.value)
            }
        }
        if (junctions)  {
            junctions[-1].add(criterion)
        }
        else {
            criteria << criterion
        }
    }

    List<Query.Criterion> getCriteria() { criteria }

    List<Query.Projection> getProjections() { projections }

    List<Query.Order> getOrders() { orders }

    /**
     * Evaluate projections within the context of the given closure
     *
     * @param callable The callable
     * @return  The projection list
     */
    Criteria projections(@DelegatesTo(value = ProjectionList, strategy = Closure.DELEGATE_FIRST) Closure callable) {
        callable.delegate = projectionList
        callable.resolveStrategy = Closure.DELEGATE_FIRST
        callable.call()
        return this
    }

    /**
     * Handles a conjunction
     * @param callable Callable closure
     * @return This criterion
     */
    Criteria and(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure callable) {
        junctions << new Query.Conjunction()
        handleJunction((Closure) callable)
        return this
    }

    /**
     * Handles a disjunction
     * @param callable Callable closure
     * @return This criterion
     */
    Criteria or(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure callable) {
        junctions << new Query.Disjunction()
        handleJunction((Closure) callable)
        return this
    }

    /**
     * Handles a disjunction
     * @param callable Callable closure
     * @return This criterion
     */
    Criteria not(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure callable) {
        junctions << new Query.Negation()
        handleJunction((Closure) callable)
        return this
    }

    /**
     * @see Criteria
     */
    Criteria 'in'(String propertyName, Collection values) {
        inList(propertyName, values)
    }

    /**
     * @see Criteria
     */
    Criteria 'in'(String propertyName, QueryableCriteria subquery) {
        inList(propertyName, subquery)
    }

    @Override
    Criteria inList(String propertyName, QueryableCriteria<?> subquery) {
        add(Restrictions.in(propertyName, subquery))
        return this
    }

    @Override
    Criteria 'in'(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> subquery) {
        inList(propertyName, buildQueryableCriteria((Closure) subquery))
    }

    @Override
    Criteria inList(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> subquery) {
        inList(propertyName, buildQueryableCriteria((Closure) subquery))
    }

    /**
     * @see Criteria
     */
    Criteria 'in'(String propertyName, Object[] values) {
        inList(propertyName, values)
    }

    @Override
    Criteria notIn(String propertyName, QueryableCriteria<?> subquery) {
        add(Restrictions.notIn(propertyName, subquery))
        return this
    }

    @Override
    Criteria notIn(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> subquery) {
        notIn(propertyName, buildQueryableCriteria((Closure) subquery))
    }

    /**
     * @see Criteria
     */
    Criteria order(String propertyName) {
        orders << new Query.Order(propertyName)
        return this
    }

    @Override
    Criteria order(Query.Order o) {
        orders << o
        return this
    }

    /**
     * @see Criteria
     */
    Criteria order(String propertyName, String direction) {
        orders << new Query.Order(propertyName, Query.Order.Direction.valueOf(direction.toUpperCase()))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria inList(String propertyName, Collection values) {
        add(Restrictions.in(propertyName, convertArgumentList(values)))
        return this
    }

    protected List convertArgumentList(Collection argList) {
        List convertedList = new ArrayList(argList.size())
        for (Object item : argList) {
            if (item instanceof CharSequence) {
                item = item.toString()
            }
            convertedList.add(item)
        }
        return convertedList
    }
    /**
     * @see Criteria
     */
    Criteria inList(String propertyName, Object[] values) {
        add(Restrictions.in(propertyName, convertArgumentList(Arrays.asList(values))))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria sizeEq(String propertyName, int size) {
        add(Restrictions.sizeEq(propertyName, size))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria sizeGt(String propertyName, int size) {
        add(Restrictions.sizeGt(propertyName, size))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria sizeGe(String propertyName, int size) {
        add(Restrictions.sizeGe(propertyName, size))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria sizeLe(String propertyName, int size) {
        add(Restrictions.sizeLe(propertyName, size))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria sizeLt(String propertyName, int size) {
        add(Restrictions.sizeLt(propertyName, size))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria sizeNe(String propertyName, int size) {
        add(Restrictions.sizeNe(propertyName, size))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria eqProperty(String propertyName, String otherPropertyName) {
        add(Restrictions.eqProperty(propertyName, otherPropertyName))
        return this
    }

    /**
     * @see Criteria#neProperty(java.lang.String, java.lang.String)
     */
    Criteria neProperty(String propertyName, String otherPropertyName) {
        add(Restrictions.neProperty(propertyName, otherPropertyName))
        return this
    }

    /**
     * @see Criteria#allEq(java.util.Map)
     */
    @Override
    Criteria allEq(Map<String, Object> propertyValues) {
        Query.Conjunction conjunction = new Query.Conjunction()
        for (property in propertyValues.keySet()) {
            conjunction.add(Restrictions.eq(property, propertyValues.get(property)))
        }
        add(conjunction)
        return this
    }

    /**
     * @see Criteria
     */
    Criteria gtProperty(String propertyName, String otherPropertyName) {
        add(Restrictions.gtProperty(propertyName, otherPropertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria geProperty(String propertyName, String otherPropertyName) {
        add(Restrictions.geProperty(propertyName, otherPropertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria ltProperty(String propertyName, String otherPropertyName) {
        add(Restrictions.ltProperty(propertyName, otherPropertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria leProperty(String propertyName, String otherPropertyName) {
        add(Restrictions.leProperty(propertyName, otherPropertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria idEquals(Object value) {
        add(Restrictions.idEq(value))
        return this
    }

    /**
     * @see Criteria#exists(org.grails.datastore.mapping.query.api.QueryableCriteria)
     */
    @Override
    Criteria exists(QueryableCriteria<?> subquery) {
        add(new Query.Exists(subquery))
        return this
    }

    /**
     * @see Criteria#notExists(org.grails.datastore.mapping.query.api.QueryableCriteria)
     */
    @Override
    Criteria notExists(QueryableCriteria<?> subquery) {
        add(new Query.NotExists(subquery))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria isEmpty(String propertyName) {
        add(Restrictions.isEmpty(propertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria isNotEmpty(String propertyName) {
        add(Restrictions.isNotEmpty(propertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria isNull(String propertyName) {
        add(Restrictions.isNull(propertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria isNotNull(String propertyName) {
        add(Restrictions.isNotNull(propertyName))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria eq(String propertyName, Object propertyValue) {
        add(Restrictions.eq(propertyName, propertyValue))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria idEq(Object propertyValue) {
        add(Restrictions.idEq(propertyValue))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria ne(String propertyName, Object propertyValue) {
        add(Restrictions.ne(propertyName, propertyValue))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria between(String propertyName, Object start, Object finish) {
        add(Restrictions.between(propertyName, start, finish))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria gte(String property, Object value) {
        add(Restrictions.gte(property, value))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria ge(String property, Object value) {
        gte(property, value)
    }

    /**
     * @see Criteria
     */
    Criteria gt(String property, Object value) {
        add(Restrictions.gt(property, value))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria lte(String property, Object value) {
        add(Restrictions.lte(property, value))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria le(String property, Object value) {
        lte(property, value)
    }

    /**
     * @see Criteria
     */
    Criteria lt(String property, Object value) {
        add(Restrictions.lt(property, value))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria like(String propertyName, Object propertyValue) {
        add(Restrictions.like(propertyName, propertyValue.toString()))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria ilike(String propertyName, Object propertyValue) {
        add(Restrictions.ilike(propertyName, propertyValue.toString()))
        return this
    }

    /**
     * @see Criteria
     */
    Criteria rlike(String propertyName, Object propertyValue) {
        add(Restrictions.rlike(propertyName, propertyValue.toString()))
        return this
    }

    Criteria eqAll(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        eqAll(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    Criteria gtAll(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        gtAll(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    Criteria ltAll(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        ltAll(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    Criteria geAll(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        geAll(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    Criteria leAll(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        leAll(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    @Override
    Criteria eqAll(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.EqualsAll(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria gtAll(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.GreaterThanAll(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria gtSome(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.GreaterThanSome(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria gtSome(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        gtSome(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    @Override
    Criteria geSome(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.GreaterThanEqualsSome(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria geSome(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        geSome(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    @Override
    Criteria ltSome(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.LessThanSome(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria ltSome(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        ltSome(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    @Override
    Criteria leSome(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.LessThanEqualsSome(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria leSome(String propertyName, @DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure<?> propertyValue) {
        leSome(propertyName, buildQueryableCriteria((Closure) propertyValue))
    }

    @Override
    Criteria ltAll(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.LessThanAll(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria geAll(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.GreaterThanEqualsAll(propertyName, propertyValue))
        return this
    }

    @Override
    Criteria leAll(String propertyName, QueryableCriteria propertyValue) {
        add(new Query.LessThanEqualsAll(propertyName, propertyValue))
        return this
    }

    class DetachedProjections implements ProjectionList {

        List<Query.Projection> projections

        DetachedProjections(List<Query.Projection> projections) {
            this.projections = projections
        }

        ProjectionList avg(String name) {
            projections << Projections.avg(name)
            return this
        }

        ProjectionList max(String name) {
            projections << Projections.max(name)
            return this
        }

        ProjectionList min(String name) {
            projections << Projections.min(name)
            return this
        }

        ProjectionList sum(String name) {
            projections << Projections.sum(name)
            return this
        }

        ProjectionList property(String name) {
            projections << Projections.property(name)
            return this
        }

        ProjectionList rowCount() {
            projections << Projections.count()
            return this
        }

        ProjectionList distinct(String property) {
            projections << Projections.distinct(property)
            return this
        }

        ProjectionList distinct() {
            projections << Projections.distinct()
            return this
        }

        ProjectionList countDistinct(String property) {
            projections << Projections.countDistinct(property)
            return this
        }

        @Override
        ProjectionList groupProperty(String property) {
            projections << Projections.groupProperty(property)
            return this
        }

        ProjectionList count() {
            projections << Projections.count()
            return this
        }

        ProjectionList id() {
            projections << Projections.id()
            return this
        }
    }

    /**
     * Where method derives a new query from this query. This method will not mutate the original query, but instead return a new one.
     *
     * @param additionalQuery The additional query
     * @return A new query
     */
    AbstractDetachedCriteria<T> where(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure additionalQuery) {
        AbstractDetachedCriteria<T> newQuery = clone()
        return newQuery.build(additionalQuery)
    }

    /**
     * Where method derives a new query from this query. This method will not mutate the original query, but instead return a new one.
     *
     * @param additionalQuery The additional query
     * @return A new query
     */
    AbstractDetachedCriteria<T> whereLazy(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure additionalQuery) {
        AbstractDetachedCriteria<T> newQuery = clone()
        return newQuery.build(additionalQuery)
    }

    /**
     * Enable the builder syntax for constructing Criteria
     *
     * @param callable The callable closure
     * @return A new criteria instance
     */

    AbstractDetachedCriteria<T> build(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure callable) {
        AbstractDetachedCriteria newCriteria = this.clone()
        final Closure clonedClosure = (Closure) callable.clone()
        clonedClosure.setResolveStrategy(Closure.DELEGATE_FIRST)
        newCriteria.with(clonedClosure)
        return newCriteria
    }

    /**
     * Enable the builder syntax for constructing Criteria
     *
     * @param callable The callable closure
     * @return A new criteria instance
     */

    AbstractDetachedCriteria<T> buildLazy(@DelegatesTo(value = AbstractDetachedCriteria, strategy = Closure.DELEGATE_FIRST) Closure callable) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.lazyQuery = callable
        return newCriteria
    }

    /**
     * Create a return a new DetachedCriteria that uses the given connection
     *
     * @param name The connection name
     * @param callable The callable closure
     * @return A new criteria instance
     * @since 6.1
     */

    AbstractDetachedCriteria<T> withConnection(String name) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.connectionName = name
        return newCriteria
    }

    @Override
    @CompileStatic
    AbstractDetachedCriteria<T> clone() {
        AbstractDetachedCriteria criteria = newInstance()
        criteria.@criteria = new ArrayList(this.criteria)
        final projections = new ArrayList(this.projections)
        criteria.@projections = projections
        criteria.projectionList = new DetachedProjections(projections)
        criteria.@orders = new ArrayList(this.orders)
        criteria.defaultMax = defaultMax
        criteria.defaultOffset = defaultOffset
        criteria.@fetchStrategies = new LinkedHashMap<>(this.fetchStrategies)
        criteria.@joinTypes = new HashMap<>(this.joinTypes)
        criteria.@supersededJoinTypes = new HashMap<>(this.supersededJoinTypes)
        criteria.@junctions = new ArrayList(this.junctions)
        criteria.@connectionName = this.connectionName
        criteria.@lazyQuery = this.lazyQuery
        criteria.@associationCriteriaMap = new LinkedHashMap<>(this.associationCriteriaMap)
        return criteria
    }

    protected abstract AbstractDetachedCriteria newInstance()

    /**
     * Sets the default max to use and returns a new criteria instance. This method does not mutate the original criteria!
     *
     * @param max The max to use
     * @return A new DetachedCriteria instance derived from this
     */
    AbstractDetachedCriteria<T> max(int max) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.defaultMax = max
        return newCriteria
    }

    /**
     * Sets the default offset to use and returns a new criteria instance. This method does not mutate the original criteria!
     *
     * @param offset The offset to use
     * @return A new DetachedCriteria instance derived from this
     */
    AbstractDetachedCriteria<T> offset(int offset) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.defaultOffset = offset
        return newCriteria
    }

    /**
     * Adds a sort order to this criteria instance
     *
     * @param property The property to sort by
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> sort(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.orders.add(new Query.Order(property))
        return newCriteria
    }

    /**
     * Adds a sort order to this criteria instance
     *
     * @param property The property to sort by
     * @param direction The direction to sort by
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> sort(String property, String direction) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.orders.add(new Query.Order(property, 'desc'.equalsIgnoreCase(direction) ? Query.Order.Direction.DESC : Query.Order.Direction.ASC))
        return newCriteria
    }

    /**
     * Adds a property projection
     *
     * @param property The property to project
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> property(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.property(property)
        return newCriteria
    }

    /**
     * Adds an id projection
     *
     * @param property The property to project
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> id() {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.id()
        return newCriteria
    }

    /**
     * Adds a avg projection
     *
     * @param property The property to avg by
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> avg(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.avg(property)
        return newCriteria
    }

    /**
     * Adds a sum projection
     *
     * @param property The property to sum by
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> sum(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.sum(property)
        return newCriteria
    }

    /**
     * Adds a sum projection
     *
     * @param property The property to min by
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> min(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.min(property)
        return newCriteria
    }

    /**
     * Adds a min projection
     *
     * @param property The property to max by
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> max(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.max(property)
        return newCriteria
    }

    def propertyMissing(String name) {
        final entity = getPersistentEntity()
        final p = entity.getPropertyByName(name)
        if (p == null) {
            throw new MissingPropertyException(name, AbstractDetachedCriteria)
        }
        return property(name)
    }

    /**
     * Adds a distinct property projection
     *
     * @param property The property to obtain the distinct value for
     * @return This criteria instance
     */
    AbstractDetachedCriteria<T> distinct(String property) {
        AbstractDetachedCriteria newCriteria = this.clone()
        newCriteria.projectionList.distinct(property)
        return newCriteria
    }

    /**
     * Method missing handler that deals with the invocation of dynamic finders
     *
     * @param methodName The method name
     * @param args The arguments
     * @return The result of the method call
     */
    @CompileDynamic
    def methodMissing(String methodName, args) {
        initialiseIfNecessary(targetClass)
        def method = dynamicFinders.find { FinderMethod f -> f.isMethodMatch(methodName) }
        if (method != null) {
            applyLazyCriteria()
            return method.invoke(targetClass, methodName, this, args)
        }

        if (!args) {
            throw new MissingMethodException(methodName, AbstractDetachedCriteria, args)
        }

        final prop = persistentEntity.getPropertyByName(methodName)
        if (!(prop instanceof Association)) {
            throw new MissingMethodException(methodName, AbstractDetachedCriteria, args)
        }

        def alias = args[0] instanceof CharSequence ? args[0].toString() : null

        // Explicit null checks: Groovy truth on a DetachedCriteria invokes asBoolean(),
        // which executes the criteria as a query - a spurious query for a repeated
        // reference to a persistent association, and an outright failure for a repeated
        // reference to an embedded component (its class is not a queryable root entity).
        DetachedAssociationCriteria existing = associationCriteriaMap[methodName]
        if (alias == null && existing != null) {
            alias = existing.alias
        }
        DetachedAssociationCriteria associationCriteria = alias ? new DetachedAssociationCriteria(prop.associatedEntity.javaClass, prop, alias)
                : new DetachedAssociationCriteria(prop.associatedEntity.javaClass, prop)

        associationCriteriaMap[methodName] = associationCriteria
        add(associationCriteria)

        def lastArg = args[-1]
        if (lastArg instanceof Closure) {
            Closure callable = lastArg
            callable.resolveStrategy = Closure.DELEGATE_FIRST

            Closure parentCallable = callable
            while (parentCallable.delegate instanceof Closure) {
                parentCallable = (Closure) parentCallable.delegate
            }

            def previous = parentCallable.delegate

            try {
                parentCallable.delegate = associationCriteria
                callable.call()
            } finally {
                parentCallable.delegate = previous
            }
        }
    }

    protected void handleJunction(Closure callable) {
        try {
            callable.delegate = this
            callable.resolveStrategy = Closure.DELEGATE_FIRST
            callable.call()
        }
        finally {
            def lastJunction = junctions.remove(junctions.size() - 1)
            add(lastJunction)
        }
    }

    protected abstract QueryableCriteria buildQueryableCriteria(Closure queryClosure)

    protected void applyLazyCriteria() {
        if (lazyQuery == null) {
            return
        }

        def criteria = lazyQuery
        lazyQuery = null
        this.with(criteria)
    }

    @Override
    Criteria cache(boolean shouldCache) {
        // no-op for now
        this
    }

    @Override
    Criteria readOnly(boolean readOnly) {
        // no-op for now
        this
    }
}
