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

import java.beans.PropertyDescriptor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import groovy.lang.Closure;
import groovy.lang.GroovyObjectSupport;
import groovy.lang.MetaMethod;
import org.codehaus.groovy.runtime.InvokerHelper;

import jakarta.persistence.FetchType;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;

import org.hibernate.Hibernate;
import org.hibernate.NonUniqueResultException;

import org.springframework.beans.BeanUtils;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.gorm.finders.DynamicFinder;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.query.Query;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.query.ElementsInAll;
import org.grails.orm.hibernate.query.HibernateAlias;
import org.grails.orm.hibernate.query.HibernatePagedResultList;
import org.grails.orm.hibernate.query.HibernateQuery;
import org.grails.orm.hibernate.query.HibernateQueryArgument;

/**
 * If you want to extend functionality of the HibernateCriteriaBuilder
 * extend this class and override the methods you want
 */
public class CriteriaMethodInvoker {

    private static final Object UNHANDLED = new Object();

    private final HibernateCriteriaBuilder builder;

    // the associations of the queried class whose block or alias is given a join type, which the fetch argument keeps
    private final Set<String> typedJoins = new HashSet<>();

    // the number of and, or and not closures that the builder is evaluating, see evaluatedByBuilder
    private int junctionDepth;

    // the path from the queried class of the association block that the builder is evaluating
    private String blockPath = "";

    // the paths from the queried class of the association blocks that named no join type while the query requested
    // none for their association, which a later block inside a junction does not replace with a join type of its own
    private final Set<String> defaultBlockPaths = new HashSet<>();

    // the joins of the association blocks inside a junction inside another block, see joinBlocksInJunctions
    private final List<BlockJoin> blockJoinsInJunctions = new ArrayList<>();

    // the joins that the association blocks of the queried class inside a junction made with a join type of their own,
    // see joinBlocksInJunctions
    private final List<BlockJoin> typedBlockJoinsInJunctions = new ArrayList<>();

    /**
     * The join that an association block inside a junction inside another block makes, with the criteria of the
     * enclosing block, the path of the association from the queried class, and whether the block names the join type.
     */
    private record BlockJoin(DetachedCriteria<?> container, String association, JoinType joinType, String path, boolean typed) {
    }

    public CriteriaMethodInvoker(HibernateCriteriaBuilder builder) {
        this.builder = builder;
    }

    public Object invokeMethod(String name, Object... args) {
        CriteriaMethods method = CriteriaMethods.fromName(name);

        Object result = tryCriteriaConstruction(method, args);
        if (result != UNHANDLED) return result;

        result = tryMetaMethod(name, args);
        if (result != UNHANDLED) return result;

        result = tryAssociationOrJunction(name, method, args);
        if (result != UNHANDLED) return result;

        result = trySimpleCriteria(name, method, args);
        if (result != UNHANDLED) return result;

        result = tryPropertyCriteria(method, args);
        if (result != UNHANDLED) return result;

        return CriteriaMethods.fromName(name, HibernateCriteriaBuilder.class, args);
    }

    protected Object tryCriteriaConstruction(CriteriaMethods method, Object... args) {
        if (method == null || !isCriteriaConstructionMethod(method, args)) {
            return UNHANDLED;
        }
        try {
            return runCriteria(method, args);
        } catch (RuntimeException | Error e) {
            // the session the builder opened is closed when the call throws, as it is when the call returns
            builder.closeSessionAfterFailure();
            throw e;
        }
    }

    private Object runCriteria(CriteriaMethods method, Object... args) {
        try {
            return runCriteriaConstruction(method, args);
        } finally {
            builder.resetQueryState();
        }
    }

    /**
     * Forgets the joins of the query that has run, also when the builder ran it without a closure, so that they
     * do not reach the next query of the builder.
     */
    void resetQueryState() {
        typedJoins.clear();
        defaultBlockPaths.clear();
        blockJoinsInJunctions.clear();
        typedBlockJoinsInJunctions.clear();
    }

    private Object runCriteriaConstruction(CriteriaMethods method, Object... args) {
        HibernateQuery hibernateQuery = builder.getHibernateQuery();
        switch (method) {
            case GET_CALL -> builder.setUniqueResult(true);
            case SCROLL_CALL -> builder.setScroll(true);
            case COUNT_CALL -> builder.setCount(true);
            case LIST_DISTINCT_CALL -> builder.setDistinct(true);
            default -> { }
        }

        // Check for pagination params
        if (method == CriteriaMethods.LIST_CALL && args.length == 2) {
            builder.setPaginationEnabledList(true);
            if (args[0] instanceof Map<?, ?> map) {
                hibernateQuery.setArguments(map);
                if (map.get("max") instanceof Number max) {
                    hibernateQuery.maxResults(max.intValue());
                }
                if (map.get("offset") instanceof Number offset) {
                    hibernateQuery.firstResult(offset.intValue());
                }
            }
            invokeClosureNode(args[1]);
            joinBlocksInJunctions(hibernateQuery);
            if (args[0] instanceof Map<?, ?> map) {
                // the fetch argument is read last, so it replaces what the criteria request for the same association
                applyFetchArgument(hibernateQuery, map.get(HibernateQueryArgument.FETCH.value()), typedJoins);
            }
        } else {
            invokeClosureNode(args[0]);
            joinBlocksInJunctions(hibernateQuery);
        }

        Object result = builder.isUniqueResult() ? uniqueResult(hibernateQuery) : manyResult(hibernateQuery, args);
        if (!builder.isParticipate()) {
            builder.closeSession();
        }
        return result;
    }

    /** The one row that matches: null for none, and an exception for several. */
    private Object uniqueResult(HibernateQuery hibernateQuery) {
        if (Integer.valueOf(1).equals(hibernateQuery.getMax())) {
            // one row cannot be several, and the query for a single instance does not join two collections that repeat each other
            return Hibernate.unproxy(hibernateQuery.singleResult());
        }
        List<?> rows = hibernateQuery.list();
        if (rows.size() > 1) {
            throw new NonUniqueResultException(rows.size());
        }
        // the row may be a proxy that the session already held; a get answers with the instance, as on Hibernate 5
        return rows.isEmpty() ? null : Hibernate.unproxy(rows.get(0));
    }

    /** The result of a call that can find several rows, in the form that the call asks for. */
    private Object manyResult(HibernateQuery hibernateQuery, Object[] args) {
        if (builder.isDistinct()) {
            hibernateQuery.distinct();
            return hibernateQuery.list();
        }
        if (builder.isCount()) {
            // countResults() never pages, so firstResult/maxResults in the closure do not skip the count row
            return hibernateQuery.countResults();
        }
        if (builder.isPaginationEnabledList()) {
            return pagedResult(hibernateQuery, (Map<?, ?>) args[0]);
        }
        return builder.isScroll() ? hibernateQuery.scroll() : hibernateQuery.list();
    }

    private static HibernatePagedResultList pagedResult(HibernateQuery hibernateQuery, Map<?, ?> argMap) {
        // the same checks list() and the dynamic finders apply, so sort arguments taken
        // from request parameters fail the same way on every entry point; the direction
        // is checked even without a sort key rather than being silently ignored
        final String direction = DynamicFinder.normalizeDirection(
                (String) argMap.get(HibernateQueryArgument.ORDER.value()));
        final String sortField = (String) argMap.get(HibernateQueryArgument.SORT.value());
        if (sortField != null) {
            final boolean ignoreCase =
                    !(argMap.get(HibernateQueryArgument.IGNORE_CASE.value()) instanceof Boolean b) || b;
            DynamicFinder.validateSortProperty(hibernateQuery.getEntity(), sortField);
            final Query.Order order = DynamicFinder.ORDER_DESC.equals(direction) ?
                    Query.Order.desc(sortField) :
                    Query.Order.asc(sortField);
            if (ignoreCase) {
                order.ignoreCase();
            }
            hibernateQuery.order(order);
        }
        return new HibernatePagedResultList(hibernateQuery);
    }

    /**
     * Applies the {@code fetch} argument of {@code list}: a join type joins and fetches the association with that
     * join type, and a fetch mode fetches it with a left join or leaves it to be loaded when it is read. A join type
     * does not replace one given to a block or an alias of the association of the queried class.
     */
    private static void applyFetchArgument(HibernateQuery hibernateQuery, Object fetch, Set<String> typedJoins) {
        if (!(fetch instanceof Map<?, ?> fetchMap)) {
            return;
        }
        fetchMap.forEach((association, value) -> {
            String path = String.valueOf(association);
            if (value instanceof JoinType joinType) {
                if (!typedJoins.contains(path)) {
                    hibernateQuery.join(path, joinType);
                    hibernateQuery.fetchedByArgument(path);
                }
            }
            else if ((value instanceof FetchType fetchType ? fetchType : DynamicFinder.getFetchMode(value)) == FetchType.EAGER) {
                hibernateQuery.join(path);
                hibernateQuery.fetchedByArgument(path);
            }
            else {
                hibernateQuery.getDetachedCriteria().select(path);
            }
        });
    }

    protected Object tryMetaMethod(String name, Object... args) {
        MetaMethod metaMethod = builder.getMetaClass().getMetaMethod(name, args);
        if (metaMethod != null) {
            return metaMethod.invoke(builder, args);
        }
        return UNHANDLED;
    }

    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    protected Object tryAssociationOrJunction(String name, CriteriaMethods method, Object... args) {
        // inside and, or and not, a block may name an alias for its association before its closure, as it could
        // when the criteria that open the junction evaluated the closure of the junction themselves. Those criteria
        // read nothing between the alias and the closure, so a join type given there is ignored, and they give the
        // association no join type of their own, so such a block keeps the join type that the query requests for
        // its association, and otherwise the inner join of its criteria, also for a self-referencing association
        final String alias = method == null && isInJunction() && args.length > 1 &&
                args[0] instanceof CharSequence && args[args.length - 1] instanceof Closure ? args[0].toString() : null;
        if (alias == null && !isAssociationQueryMethod(args) && !isAssociationQueryWithJoinSpecificationMethod(args)) {
            return UNHANDLED;
        }

        final boolean hasMoreThanOneArg = args.length > 1;
        final Closure<?> callable = (Closure<?>) args[args.length - 1];
        final HibernateQuery hibernateQuery = builder.getHibernateQuery();

        if (method != null) {
            switch (method) {
                case AND:
                    hibernateQuery.and(evaluatedByBuilder(callable));
                    return name;
                case OR:
                    hibernateQuery.or(evaluatedByBuilder(callable));
                    return name;
                case NOT:
                    hibernateQuery.not(evaluatedByBuilder(callable));
                    return name;
                case PROJECTIONS:
                    if (args.length == 1 && (args[0] instanceof Closure)) {
                        if (isInJunction()) {
                            // inside and, or and not, projections are those of the criteria, as they were when the
                            // criteria evaluated the closure of the junction themselves, so the query still returns
                            // the queried class
                            hibernateQuery.getDetachedCriteria().projections(callable);
                        } else {
                            invokeClosureNode(callable);
                        }
                        return name;
                    }
                    break;
                default:
                    break;
            }
        }

        final PropertyDescriptor pd = BeanUtils.getPropertyDescriptor(builder.getTargetClass(), name);
        if (pd != null && pd.getReadMethod() != null) {
            final Metamodel metamodel = builder.getSessionFactory().getMetamodel();
            final EntityType<?> entityType = metamodel.entity(builder.getTargetClass());
            final Attribute<?, ?> attribute = entityType.getAttribute(name);
            // The JPA metamodel does not consider an embedded component an association, but the
            // GORM model does - an embedded block must build a DetachedAssociationCriteria so its
            // properties resolve against the component. It needs no join: its columns live in the
            // owning entity's table, so an explicit join-type argument on the block is
            // intentionally ignored.
            final boolean embedded =
                    attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED;

            // a block over a collection of basic values joins the collection, as an association block does
            final boolean elements =
                    attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.ELEMENT_COLLECTION;

            if (attribute.isAssociation() || embedded || elements) {
                Class<?> oldTargetClass = builder.getTargetClass();
                Class<?> associationClass = builder.getClassForAssociationType(attribute);
                builder.setTargetClass(associationClass);
                try {
                    DetachedCriteria<?> oldDetachedCriteria = hibernateQuery.getDetachedCriteria();
                    boolean requestedJoinType = requestsJoinType(oldDetachedCriteria, name);
                    String enclosingPath = blockPath;
                    String path = enclosingPath.isEmpty() ? name : enclosingPath + '.' + name;
                    // a block inside a junction inside another block is joined once the closure of the query has
                    // been evaluated, see joinBlocksInJunctions
                    boolean joinedLater = junctionDepth > 0 && oldDetachedCriteria instanceof DetachedAssociationCriteria<?>;
                    // a block inside a junction does not replace the join of an earlier block of its association
                    // that named no join type with a join type of its own, as with Hibernate 5: every block of an
                    // association uses one join, so the earlier block would no longer require the association
                    boolean joinedByEarlierBlock = hasMoreThanOneArg && junctionDepth > 0 && defaultBlockPaths.contains(path);
                    if (alias != null && !requestedJoinType) {
                        // a block that names an alias names no join type either
                        defaultBlockPaths.add(path);
                    }
                    if (joinedByEarlierBlock && alias == null && !(oldDetachedCriteria instanceof DetachedAssociationCriteria<?>)) {
                        // the block names a join type, so the fetch argument does not replace the join of its
                        // association, which is the join of the earlier block. A block that names an alias names no
                        // join type
                        typedJoins.add(name);
                    }
                    if (!embedded && alias == null && !joinedByEarlierBlock) {
                        if (hasMoreThanOneArg) {
                            // a block inside a junction keeps the join type that the query already requests for its
                            // association, also over a join type of its own, so the junction can match the rows of
                            // that join
                            if (joinedLater) {
                                blockJoinsInJunctions.add(new BlockJoin(oldDetachedCriteria, name,
                                        builder.convertFromInt((Integer) args[0]), path, true));
                            } else if (junctionDepth == 0 || !requestedJoinType) {
                                if (junctionDepth > 0) {
                                    JoinType joinType = builder.convertFromInt((Integer) args[0]);
                                    joinWithoutFetch(oldDetachedCriteria, name, joinType);
                                    typedBlockJoinsInJunctions.add(new BlockJoin(oldDetachedCriteria, name, joinType, path, true));
                                } else {
                                    joinBlock(hibernateQuery, oldDetachedCriteria, name, builder.convertFromInt((Integer) args[0]));
                                }
                                if (!(oldDetachedCriteria instanceof DetachedAssociationCriteria<?>)) {
                                    typedJoins.add(name);
                                }
                            } else if (!(oldDetachedCriteria instanceof DetachedAssociationCriteria<?>)) {
                                // the block keeps the join type that the query requests, and its own join type
                                // still keeps the fetch argument from replacing that one
                                typedJoins.add(name);
                            }
                        } else if (!requestedJoinType) {
                            defaultBlockPaths.add(path);
                            if (associationClass.equals(oldTargetClass) && joinedLater) {
                                blockJoinsInJunctions.add(new BlockJoin(oldDetachedCriteria, name, JoinType.LEFT, path, false));
                            } else if (associationClass.equals(oldTargetClass) && junctionDepth > 0) {
                                joinWithoutFetch(oldDetachedCriteria, name, JoinType.LEFT);
                            } else if (associationClass.equals(oldTargetClass)) {
                                // default to left join on the same table
                                joinBlock(hibernateQuery, oldDetachedCriteria, name, JoinType.LEFT);
                            } else if (!(oldDetachedCriteria instanceof DetachedAssociationCriteria<?>) && junctionDepth == 0) {
                                // The block declares its default inner join in the plan. Do not record that
                                // default as a caller-requested type that could override a root path request.
                                // A block inside another block is joined for its criteria and fetches nothing.
                                hibernateQuery.join(name);
                            }
                        }
                    }

                    GrailsHibernatePersistentEntity parentEntity = (GrailsHibernatePersistentEntity)
                            hibernateQuery.getSession().getMappingContext().getPersistentEntity(oldTargetClass.getName());
                    PersistentProperty<?> property = parentEntity.getPropertyByName(name);
                    if (property instanceof Association<?> association) {
                        DetachedAssociationCriteria<?> associationCriteria = alias == null ?
                                new DetachedAssociationCriteria<>(associationClass, association) :
                                new DetachedAssociationCriteria<>(associationClass, association, alias);
                        if (hasMoreThanOneArg && alias == null && (joinedLater || joinedByEarlierBlock)) {
                            // such a block may configure no join: an earlier block or a dotted property can leave the
                            // join to the planner, which has to know that the block named a join type, as
                            // grails.gorm.leftJoinAssociationInOr does not cover it. Beside an earlier block only an
                            // inner join is kept, as a left join needs nothing more than that block's join
                            JoinType named = builder.convertFromInt(((Number) args[0]).intValue());
                            if (!joinedByEarlierBlock || named == JoinType.INNER) {
                                associationCriteria.setRequestedJoinType(named);
                            }
                        }
                        hibernateQuery.setDetachedCriteria(associationCriteria);
                        blockPath = path;
                        try {
                            if (elements) {
                                restrictElements(hibernateQuery, name, callable);
                            } else {
                                invokeClosureNode(callable);
                            }
                        } finally {
                            hibernateQuery.setDetachedCriteria(oldDetachedCriteria);
                            blockPath = enclosingPath;
                        }
                        if (!embedded) {
                            // the orders of the block sort the query, in the place they were declared in
                            moveOrdersOutOf(associationCriteria, hibernateQuery);
                        }
                        hibernateQuery.add((Query.Criterion) associationCriteria);
                    } else {
                        // Fallback for non-GORM associations if any
                        hibernateQuery.in(name, new DetachedCriteria<>(associationClass).build(callable));
                    }

                } finally {
                    builder.setTargetClass(oldTargetClass);
                }

                return name;
            }
        }
        return UNHANDLED;
    }

    /**
     * Whether criteria request a join type for a path, also one that a later join, select or fetch mode replaced.
     */
    private static boolean requestsJoinType(DetachedCriteria<?> criteria, String path) {
        return criteria.getJoinTypes().containsKey(path) || criteria.getSupersededJoinTypes().containsKey(path);
    }

    /**
     * Joins the association of each block inside a junction inside another block with the join type of the block,
     * once the closure of the query has been evaluated, unless the query requests a join type for the path of the
     * block from the queried class, or the enclosing block for its association, before or after the junction. The
     * request then takes the place of the join type of the block, as it does for a block of an association of the
     * queried class, whose join type the query keeps for the same path. The join type is given to the criteria of
     * the enclosing block only, not through the query, which would also fetch an association of the queried class
     * that has the name of the association of the block.
     */
    private void joinBlocksInJunctions(HibernateQuery hibernateQuery) {
        DetachedCriteria<?> criteria = hibernateQuery.getDetachedCriteria();
        try {
            for (BlockJoin join : blockJoinsInJunctions) {
                // a criterion on a dotted property takes the place of a join type that the block names only, not of
                // the left join of a self-referencing block, which the junction needs to match a null association
                if (!requestsJoinType(criteria, join.path()) && !requestsJoinType(join.container(), join.association()) &&
                        (!join.typed() || !namesPropertyThroughAssociation(join.container(), join.association()) &&
                        !namesPropertyThroughAssociation(criteria, join.path()))) {
                    joinWithoutFetch(join.container(), join.association(), join.joinType());
                }
            }
            // a criterion on a dotted property through the association, such as isNull('club.name'), requires the
            // association, before or after the junction, and it uses the join of the blocks. So the join type of a
            // block inside a junction is not applied next to one, as on 8.0.0, unless the query has requested
            // another join type for the association since
            for (BlockJoin join : typedBlockJoinsInJunctions) {
                if (join.joinType() != JoinType.INNER &&
                        join.container().getSupersededJoinTypes().get(join.association()) == join.joinType() &&
                        namesPropertyThroughAssociation(join.container(), join.association())) {
                    joinWithoutFetch(join.container(), join.association(), JoinType.INNER);
                }
            }
        } finally {
            blockJoinsInJunctions.clear();
            typedBlockJoinsInJunctions.clear();
        }
    }

    /**
     * Records that {@code join} requests a join type for an association inside a junction. The request takes the
     * place of the join type that an earlier block inside a junction gave the association, so it is not the join
     * type of that block any more, which a criterion on a dotted property would have replaced with an inner join.
     */
    void joinRequestedInJunction(DetachedCriteria<?> criteria, String association) {
        typedBlockJoinsInJunctions.removeIf(join -> join.container() == criteria && join.association().equals(association));
    }

    /**
     * Whether a criterion names a property through the association at the path. A property whose first name is an
     * alias that the criteria declare for another path is a property of that alias, not of the association.
     */
    private static boolean namesPropertyThroughAssociation(DetachedCriteria<?> criteria, String path) {
        int dot = path.indexOf('.');
        String first = dot < 0 ? path : path.substring(0, dot);
        for (Query.Criterion criterion : criteria.getCriteria()) {
            if (criterion instanceof HibernateAlias declared && first.equals(declared.alias()) && !declared.path().equals(first)) {
                return false;
            }
        }
        return namesPropertyThrough(criteria.getCriteria(), path + '.');
    }

    /**
     * Whether one of the criteria, or of the criteria of their junctions, names a property that starts with the
     * prefix. The criteria of an association block name the properties of its association, so they are not looked at.
     */
    private static boolean namesPropertyThrough(List<Query.Criterion> criteria, String prefix) {
        for (Query.Criterion criterion : criteria) {
            if (criterion instanceof Query.Junction junction) {
                if (namesPropertyThrough(junction.getCriteria(), prefix)) {
                    return true;
                }
            } else if (criterion instanceof Query.PropertyNameCriterion named) {
                String property = named.getProperty();
                String other = criterion instanceof Query.PropertyComparisonCriterion comparison ? comparison.getOtherProperty() : null;
                if (property != null && property.startsWith(prefix) || other != null && other.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Joins the association of a block, or of a join, inside a junction, or inside a junction inside another block,
     * with a join type for the criteria only, so that it fetches nothing, as on 8.0.0: a fetch would fill a bag once for each element
     * that the block matches, and two blocks of bags would fetch two bags. The join type is recorded as one that a
     * fetch mode replaced, which the join that the criteria make keeps, unless the query fetches the association.
     */
    static void joinWithoutFetch(DetachedCriteria<?> criteria, String name, JoinType joinType) {
        boolean fetched = criteria.getFetchStrategies().get(name) == FetchType.EAGER;
        criteria.join(name, joinType);
        if (!fetched) {
            criteria.select(name);
        }
    }

    /**
     * Joins the association of a block with a join type. A block inside another block is joined for its criteria and
     * fetches nothing, as on 8.0.x: its join type is recorded as one that a fetch mode replaced, which the join that the
     * criteria of the block make keeps. An association that the query fetches already stays fetched.
     */
    private static void joinBlock(HibernateQuery hibernateQuery, DetachedCriteria<?> container, String name, JoinType joinType) {
        boolean joinedWithoutFetch = container instanceof DetachedAssociationCriteria<?> &&
                container.getFetchStrategies().get(name) != FetchType.EAGER;
        hibernateQuery.join(name, joinType);
        if (joinedWithoutFetch) {
            container.select(name);
        }
    }

    /**
     * Moves the orders of an association block to the criteria that enclose the block. Only the orders of the root
     * criteria reach the query, so an order that stayed in its block had no effect. The order sorts by the property
     * through the association, as with Hibernate 5, and reuses the join of the block.
     */
    private static void moveOrdersOutOf(DetachedAssociationCriteria<?> block, HibernateQuery hibernateQuery) {
        String associationPath = block.getAssociationPath();
        String alias = block.getAlias();
        for (Query.Order order : block.getOrders()) {
            // an order that names the alias of its block names the property through the association already
            String property = alias != null && order.getProperty().startsWith(alias + '.') ? order.getProperty() :
                    associationPath + '.' + order.getProperty();
            Query.Order enclosing = new Query.Order(property, order.getDirection());
            if (order.isIgnoreCase()) {
                enclosing.ignoreCase();
            }
            hibernateQuery.order(enclosing);
        }
        block.getOrders().clear();
    }

    /**
     * Records that an alias of an association of the queried class is given a join type.
     */
    void typedJoin(String path) {
        typedJoins.add(path);
    }

    /**
     * Returns a closure that has the builder evaluate the closure of {@code and}, {@code or} or {@code not}, as it
     * evaluates every other closure of a criteria query. The criteria that open the junction would evaluate it
     * themselves, so an association block inside the junction would not be a block of the builder: a join type
     * given to it would be ignored, and its orders would stay in the block. A block still keeps the join type that
     * the query requests for its association, or for its path when it is inside another block, also over a join type
     * of its own, see joinBlocksInJunctions.
     */
    Closure<?> evaluatedByBuilder(Closure<?> callable) {
        return new Closure<Object>(builder) {

            private static final long serialVersionUID = 1L;

            @SuppressWarnings("unused") // called reflectively by the Groovy runtime as the closure body
            public Object doCall() {
                junctionDepth++;
                try {
                    invokeClosureNode(callable);
                } finally {
                    junctionDepth--;
                }
                return null;
            }
        };
    }

    /**
     * Whether the builder is evaluating the closure of {@code and}, {@code or} or {@code not}, see evaluatedByBuilder.
     */
    boolean isInJunction() {
        return junctionDepth > 0;
    }

    @SuppressWarnings("PMD.DataflowAnomalyAnalysis")
    protected Object trySimpleCriteria(String name, CriteriaMethods method, Object... args) {
        if (method != null) {
            switch (method) {
                case ID_EQUALS:
                    if (args.length == 1 && args[0] != null) {
                        return builder.eq("id", args[0]);
                    }
                    break;
                case CACHE:
                    if (args.length == 1 && args[0] instanceof Boolean b) {
                        builder.cache(b);
                        return name;
                    }
                    break;
                case READ_ONLY:
                    if (args.length == 1 && args[0] instanceof Boolean b) {
                        builder.readOnly(b);
                        return name;
                    }
                    break;
                case SINGLE_RESULT:
                    return builder.singleResult();
                case CREATE_ALIAS:
                    if (args.length == 2 && args[0] instanceof String s && args[1] instanceof String a) {
                        return builder.createAlias(s, a);
                    } else if (args.length == 3 &&
                            args[0] instanceof String s &&
                            args[1] instanceof String a &&
                            args[2] instanceof Number jt) {
                        builder.createAlias(s, a, jt.intValue());
                        return builder;
                    }
                    return name;
                case IS_NULL, IS_NOT_NULL, IS_EMPTY, IS_NOT_EMPTY:
                    if (args.length == 1 && args[0] instanceof String value) {
                        switch (method) {
                            case IS_NULL -> builder.getHibernateQuery().isNull(value);
                            case IS_NOT_NULL -> builder.getHibernateQuery().isNotNull(value);
                            case IS_EMPTY -> builder.getHibernateQuery().isEmpty(value);
                            case IS_NOT_EMPTY -> builder.getHibernateQuery().isNotEmpty(value);
                            default -> { }
                        }
                        return name;
                    } else if (args.length == 1 && args[0] != null) {
                        builder.throwRuntimeException(new IllegalArgumentException(
                                "call to [" + name + "] with value [" + args[0] + "] requires a String value."));
                    }
                    break;
                default:
                    break;
            }
        }
        return UNHANDLED;
    }

    @SuppressWarnings("PMD.AvoidLiteralsInIfCondition")
    protected Object tryPropertyCriteria(CriteriaMethods method, Object... args) {
        if (method == CriteriaMethods.FETCH_MODE) {
            if (args.length == 2 && args[0] instanceof String s && args[1] instanceof org.hibernate.FetchMode fm) {
                builder.fetchMode(s, fm);
                return "fetchMode";
            }
        }

        if (method == null || args.length < 2 || !(args[0] instanceof String propertyName)) {
            return UNHANDLED;
        }

        switch (method) {
            case RLIKE:
                return builder.rlike(propertyName, args[1]);
            case BETWEEN:
                if (args.length >= 3) {
                    return builder.between(propertyName, args[1], args[2]);
                }
                break;
            case EQUALS:
                if (args.length == 3 && args[2] instanceof Map<?, ?> map) {
                    return builder.eq(propertyName, args[1], map);
                }
                return builder.eq(propertyName, args[1]);
            case EQUALS_PROPERTY:
                return builder.eqProperty(propertyName, args[1].toString());
            case GREATER_THAN:
                return builder.gt(propertyName, args[1]);
            case GREATER_THAN_PROPERTY:
                return builder.gtProperty(propertyName, args[1].toString());
            case GREATER_THAN_OR_EQUAL:
                return builder.ge(propertyName, args[1]);
            case GREATER_THAN_OR_EQUAL_PROPERTY:
                return builder.geProperty(propertyName, args[1].toString());
            case ILIKE:
                return builder.ilike(propertyName, args[1]);
            case IN:
                if (args[1] instanceof Collection) {
                    return builder.in(propertyName, (Collection<?>) args[1]);
                } else if (args[1] instanceof Object[]) {
                    return builder.in(propertyName, (Object[]) args[1]);
                }
                break;
            case LESS_THAN:
                return builder.lt(propertyName, args[1]);
            case LESS_THAN_PROPERTY:
                return builder.ltProperty(propertyName, args[1].toString());
            case LESS_THAN_OR_EQUAL:
                return builder.le(propertyName, args[1]);
            case LESS_THAN_OR_EQUAL_PROPERTY:
                return builder.leProperty(propertyName, args[1].toString());
            case LIKE:
                return builder.like(propertyName, args[1]);
            case NOT_EQUAL:
                return builder.ne(propertyName, args[1]);
            case NOT_EQUAL_PROPERTY:
                return builder.neProperty(propertyName, args[1].toString());
            case SIZE_EQUALS:
                if (args[1] instanceof Number) {
                    return builder.sizeEq(propertyName, ((Number) args[1]).intValue());
                }
                break;
            default:
                break;
        }
        return UNHANDLED;
    }

    protected boolean isAssociationQueryMethod(Object... args) {
        return args.length == 1 && args[0] instanceof Closure;
    }

    protected boolean isAssociationQueryWithJoinSpecificationMethod(Object... args) {
        return args.length == 2 && (args[0] instanceof Number) && (args[1] instanceof Closure);
    }

    protected boolean isCriteriaConstructionMethod(CriteriaMethods method, Object... args) {
        return (method == CriteriaMethods.LIST_CALL &&
                        args.length == 2 &&
                        args[0] instanceof Map<?, ?> &&
                        args[1] instanceof Closure) ||
                (method == CriteriaMethods.ROOT_CALL ||
                        method == CriteriaMethods.ROOT_DO_CALL ||
                        method == CriteriaMethods.LIST_CALL ||
                        method == CriteriaMethods.LIST_DISTINCT_CALL ||
                        method == CriteriaMethods.GET_CALL ||
                        method == CriteriaMethods.COUNT_CALL ||
                        (method == CriteriaMethods.SCROLL_CALL && args.length == 1 && args[0] instanceof Closure));
    }

    protected void invokeClosureNode(Object args) {
        Closure<?> callable = (Closure<?>) args;
        callable.setDelegate(builder);
        callable.setResolveStrategy(Closure.DELEGATE_FIRST);
        callable.call();
    }

    /**
     * Evaluates a block over a collection of basic values and restricts the joined elements with its restrictions.
     */
    private static void restrictElements(HibernateQuery query, String collection, Closure<?> callable) {
        ElementCollectionRestrictions restrictions = new ElementCollectionRestrictions(collection, callable.getThisObject());
        callable.setDelegate(restrictions);
        callable.setResolveStrategy(Closure.DELEGATE_ONLY);
        callable.call();
        if (!restrictions.restrictions.isEmpty()) {
            query.getDetachedCriteria().add(new ElementsInAll(restrictions.restrictions));
        }
    }

    /**
     * The criteria available inside a block over a collection of basic values (for example enums):
     * the values are addressed through the {@code elements} pseudo property, as in Hibernate 5.
     * Any other name is one of the class around the block, never one of the query of the owner of the collection.
     */
    private static final class ElementCollectionRestrictions extends GroovyObjectSupport {

        private static final String ELEMENTS = "elements";

        private final String collection;
        private final Object caller;
        // The values that each restriction of the block accepts: every restriction is a test of the same element, as in
        // Hibernate 5, so an element has to satisfy all of them and no element has to be found for each.
        private final java.util.List<Collection<?>> restrictions = new java.util.ArrayList<>();

        private ElementCollectionRestrictions(String collection, Object caller) {
            this.collection = collection;
            this.caller = caller;
        }

        public Object eq(String property, Object value) {
            return in(property, java.util.Collections.singletonList(value));
        }

        public Object in(String property, Collection<?> values) {
            if (!ELEMENTS.equals(property)) {
                throw new IllegalArgumentException("Only the [" + ELEMENTS + "] property can be queried on the collection of basic values [" +
                        collection + "], not [" + property + "]");
            }
            // no element of a collection is null, so a null among the values matches nothing
            restrictions.add(values.stream().filter(Objects::nonNull).toList());
            return this;
        }

        public Object in(String property, Object[] values) {
            return in(property, java.util.Arrays.asList(values));
        }

        public Object inList(String property, Collection<?> values) {
            return in(property, values);
        }

        public Object inList(String property, Object[] values) {
            return in(property, values);
        }

        @Override
        public Object invokeMethod(String name, Object args) {
            return InvokerHelper.invokeMethod(caller, name, args);
        }

        @Override
        public Object getProperty(String name) {
            return InvokerHelper.getProperty(caller, name);
        }

        @Override
        public void setProperty(String name, Object value) {
            InvokerHelper.setProperty(caller, name, value);
        }
    }
}
