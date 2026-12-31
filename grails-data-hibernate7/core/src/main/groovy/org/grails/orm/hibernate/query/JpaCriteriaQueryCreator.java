/*
 * Copyright 2024-2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.grails.orm.hibernate.query;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.persistence.FetchType;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Fetch;
import jakarta.persistence.criteria.FetchParent;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.persistence.metamodel.Attribute;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCriteriaQuery;
import org.hibernate.query.criteria.JpaSubQuery;

import org.springframework.core.convert.ConversionService;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.model.types.ToOne;
import org.grails.datastore.mapping.query.Query;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty;

/**
 * A class that creates a JPA {@link CriteriaQuery} from a GORM {@link Query} and {@link DetachedCriteria}.
 *
 * @since 8.0
 */
public class JpaCriteriaQueryCreator<T> {

    private final Query.ProjectionList projections;
    private final HibernateCriteriaBuilder criteriaBuilder;
    private final GrailsHibernatePersistentEntity entity;
    private final DetachedCriteria<?> detachedCriteria;
    private final ConversionService conversionService;
    private final HibernateQuery hibernateQuery;
    private final QueryAliasRegistrar aliasRegistrar;
    private JpaQueryContext parentContext;
    private JpaQueryContext context;
    private boolean distinctInMemory;
    // the collections that the list loads after the query; the set is created with the first one
    private Set<String> deferredCollectionFetches = Collections.emptySet();
    // whether the list that a count is made for fetches a collection, so that Hibernate lists each instance once
    private boolean listsInstancesOnce;
    private boolean pagedByInstance;
    // the restrictions of the join types that the query requests for a path through a collection
    private final List<Predicate> requestedJoinRestrictions = new ArrayList<>();
    private boolean sortedByCollection;
    // whether the query is read with a cursor, see setScrolled
    private boolean scrolled;
    // whether the query reads a single instance that it is limited to, see setSingleInstance
    private boolean singleInstance;
    // whether the subquery compares as the statement of an update or a delete, see setComparedAsStatement
    private boolean comparedAsStatement;

    public JpaCriteriaQueryCreator(
            Query.ProjectionList projections,
            CriteriaBuilder criteriaBuilder,
            PersistentEntity entity,
            DetachedCriteria<?> detachedCriteria,
            ConversionService conversionService) {
        this(projections, (HibernateCriteriaBuilder) criteriaBuilder, (GrailsHibernatePersistentEntity) entity, detachedCriteria, conversionService, null);
    }

    public JpaCriteriaQueryCreator(
            Query.ProjectionList projections,
            HibernateCriteriaBuilder criteriaBuilder,
            GrailsHibernatePersistentEntity entity,
            DetachedCriteria<?> detachedCriteria,
            ConversionService conversionService,
            HibernateQuery hibernateQuery) {
        this.projections = projections;
        this.criteriaBuilder = criteriaBuilder;
        this.entity = entity;
        this.detachedCriteria = detachedCriteria;
        this.conversionService = conversionService;
        this.hibernateQuery = hibernateQuery;
        this.aliasRegistrar = new QueryAliasRegistrar(detachedCriteria, hibernateQuery);
    }

    public void setParentContext(JpaQueryContext parentContext) {
        this.parentContext = parentContext;
    }

    /**
     * Returns the values of the criteria parameters in the query or subquery last built by this creator, which
     * must be bound to the query once it is created. A subquery built under a parent context records its values
     * in the parent's context, so they are bound with the query that contains it.
     *
     * @return the value of each parameter
     */
    public Map<ParameterExpression<?>, Object> getParameterValues() {
        return context != null ? context.getParameterValues() : Collections.emptyMap();
    }

    /**
     * Returns the parameter values to bind to the query that was just built, without creating a map for a query that
     * has none. Unlike {@link #getParameterValues()}, the map may not show a value that is recorded later.
     */
    Map<ParameterExpression<?>, Object> getParameterValuesToBind() {
        return context != null && context.hasParameterValues() ? context.getParameterValues() : Collections.emptyMap();
    }

    /**
     * Whether the query last built by {@link #createQuery()} selects distinct entities without the SQL keyword,
     * because it is ordered by a value that is not among the columns of the entity. Its results are then to be
     * made distinct once they are read, as Hibernate 5 did for a distinct list.
     *
     * @return whether the entities of the result are to be made distinct in memory
     */
    public boolean isDistinctInMemory() {
        return distinctInMemory;
    }

    /**
     * Whether the query last built by {@link #createQuery()} lists entities sorted by a property of a
     * collection, so that it has a row for each element of the collection.
     *
     * @return whether an order of the query reads a collection
     */
    public boolean isSortedByCollection() {
        return sortedByCollection;
    }

    /**
     * Sets whether the query is read with a cursor. A cursor returns an instance once for each row of a join that does
     * not fetch, so it fetches with the query a bag that the join of an alias of another collection repeats the elements
     * of, and returns the instance once, as on 8.0.x; a list loads such a bag after the query.
     *
     * @param scrolled whether the query is read with a cursor
     */
    void setScrolled(boolean scrolled) {
        this.scrolled = scrolled;
    }

    /**
     * Sets whether the query reads a single instance that it is limited to, as that of {@code findWhere} is. Such a
     * query loads a {@code List} that Hibernate maps as a bag after it when it fetches another collection, whose join
     * would repeat the elements of the bag, so the instance holds each element once, as with GORM for Hibernate 5,
     * whose {@code findWhere} fetches nothing. A list, and a single result of another call, fetch the bag with the
     * query, as Hibernate 5 does, and hold each element once for each element of the other collection.
     *
     * @param singleInstance whether the query reads a single instance that it is limited to
     */
    void setSingleInstance(boolean singleInstance) {
        this.singleInstance = singleInstance;
    }

    /**
     * Sets whether the criteria of a subquery compare as the statement of an update or a delete does, as those of the
     * query that the subquery belongs to do, see {@link HibernateQuery#setComparedAsStatement(boolean)}.
     *
     * @param comparedAsStatement whether the criteria compare as the statement of an update or a delete
     */
    void setComparedAsStatement(boolean comparedAsStatement) {
        this.comparedAsStatement = comparedAsStatement;
    }

    public JpaCriteriaQuery<?> createQuery() {
        distinctInMemory = false;
        sortedByCollection = false;
        var projectionList = collectProjections();
        var cq = createCriteriaQuery(projectionList);
        Class<?> javaClass = entity.getJavaClass();
        Root<?> root = cq.from(javaClass);

        context = aliasRegistrar.createContext(parentContext, root);

        applyRequestedJoins(cq, root, allDistinct(projectionList),
                isEntityCount() && (hibernateQuery == null || !hibernateQuery.isListSelectingProperties()));

        selectProjections((AbstractQuery<?>) cq, projectionList);
        assignGroupBy(cq, context);

        // the criteria come first, so that an order reuses the join the criteria have for an association
        assignCriteria(cq, root, context, entity);
        assignOrderBy(cq, context, isCountOnly());
        if (isEntityCount() && !listsInstancesOnce && JpaProjectionTranslator.hasRightJoin(root)) {
            // the criteria or the orders made the right join, as an alias inside an association block does, after the
            // count was selected; the count of the root would leave out the rows of the associated instances it has no
            // row for
            @SuppressWarnings("unchecked")
            JpaCriteriaQuery<Long> count = (JpaCriteriaQuery<Long>) cq;
            count.select(criteriaBuilder.count(criteriaBuilder.literal(1)));
        }
        return cq;
    }

    /**
     * Applies the joins that the query requests for an association, with the {@code fetch} argument or with
     * {@code join}. A fetch mode alone, and a requested left join, fetch the association with a left join, which
     * never leaves out an instance. Any other requested join type also decides which instances the query returns
     * and counts, whether or not anything else in the query uses the association:
     * <ul>
     * <li>For a path of associations to a single instance, every association on the path is joined, the last one
     * with the requested join type, so an inner join leaves out the instances for which the path ends early.</li>
     * <li>A path that ends in a collection, or passes through one, restricts the query to the instances for which
     * an inner join of the path returns a row, with a correlated subquery: a join through a collection would
     * return an instance once for each of its elements, and a collection fetched from such rows would lack the
     * elements that the rest of the path leaves out.</li>
     * </ul>
     * A query that selects entities fetches the associations on the path as well. The count of such a query joins
     * the paths that the list fetches in the same way, without fetching them, so that a sort reads the same joins,
     * and records whether the list fetches a collection. A path that names a property that is not an association is
     * left alone.
     *
     * @param countsList whether the query counts the instances that the query with the same criteria lists
     */
    private void applyRequestedJoins(AbstractQuery<?> query, Root<?> root, boolean entitySelect, boolean countsList) {
        requestedJoinRestrictions.clear();
        deferredCollectionFetches = Collections.emptySet();
        listsInstancesOnce = false;
        pagedByInstance = false;
        // most queries request no fetch, and have no joins, bags, aliases or graphs to work out
        Map<String, JoinType> requested = requestedFetches();
        if (!requested.isEmpty()) {
            applyRequestedFetches(query, root, entitySelect, countsList, requested);
        }
        applyJunctionInnerJoins(requested);
    }

    /**
     * The join type of each path that the query requests a fetch for, in the order they were requested.
     */
    private Map<String, JoinType> requestedFetches() {
        // only the query and its criteria query blocks request a fetch, see collectRequestedFetches
        if (detachedCriteria.getFetchStrategies().isEmpty() &&
                (hibernateQuery == null || !hibernateQuery.hasCriteriaQueryBlocks())) {
            return Collections.emptyMap();
        }
        // a fetch mode that is requested after a join type replaces it, so the fetch strategies say what is joined
        Map<String, JoinType> requested = new LinkedHashMap<>();
        collectRequestedFetches(detachedCriteria, "", requested);
        return requested;
    }

    /**
     * Applies the requested fetches of a query that has at least one, see {@link #applyRequestedJoins}.
     */
    private void applyRequestedFetches(AbstractQuery<?> query, Root<?> root, boolean entitySelect, boolean countsList,
            Map<String, JoinType> requested) {
        // a path that names no association is left alone below, so it neither joins a collection nor fetches a bag
        List<String> associationPaths = new ArrayList<>(requested.size());
        Set<String> joinedCollections = new HashSet<>();
        Set<String> requestedBags = new HashSet<>();
        for (String path : requested.keySet()) {
            if (firstCollection(path.split("\\.", -1)) != NOT_AN_ASSOCIATION_PATH) {
                associationPaths.add(path);
                collectCollectionPaths(path, joinedCollections);
                requestedBags.addAll(bagsOnPath(path));
            }
        }
        int bags = requestedBags.size();
        Map<String, String> aliasPaths = new HashMap<>();
        if (hibernateQuery != null) {
            hibernateQuery.getAliases().forEach(alias -> aliasPaths.put(alias.alias(), pathFromRoot(alias.path(), "", aliasPaths)));
        }
        collectAliasPaths(detachedCriteria, "", aliasPaths);
        Set<String> fetchedCollections = new HashSet<>(joinedCollections);
        Set<String> sortedCollections = new HashSet<>();
        Set<String> sortedPaths = new HashSet<>();
        for (Query.Order order : sortOrders(countsList)) {
            String sortPath = withoutRootPrefix(order.getProperty());
            int dot = sortPath.lastIndexOf('.');
            if (dot > 0) {
                // an order through an alias sorts through the association that the alias names
                String sortedPath = pathFromRoot(sortPath.substring(0, dot), "", aliasPaths);
                collectCollectionPaths(sortedPath, joinedCollections);
                collectCollectionPaths(sortedPath, sortedCollections);
                sortedPaths.add(sortedPath);
            }
        }
        // A collection fetch makes Hibernate deduplicate entity results, including unmatched null rows of a
        // right join. Load those collections separately, retaining the existing two-bag restriction. A right join
        // that a fetch mode replaced, as the join type of a block inside a block is, is still the join that
        // criteria and an alias make for the association, and an order through it that the query does not fetch;
        // without them, the query has no right join
        Map<String, JoinType> replaced = new HashMap<>();
        collectReplacedJoinTypes(detachedCriteria, "", replaced);
        Set<String> criteriaPaths = new HashSet<>();
        collectCriteriaPaths(detachedCriteria, "", aliasPaths, referredNames(), criteriaPaths);
        // a to-one fetch joins every association on its path, so a replaced right join on that path is a fetch
        Set<String> toOneFetches = new HashSet<>();
        requested.keySet().forEach(path -> {
            String[] tokens = path.split("\\.", -1);
            int collection = firstCollection(tokens);
            if (collection == -1) {
                toOneFetches.add(path);
            } else if (collection > 0) {
                // the fetch of a collection of an associated instance joins the associations before the collection
                toOneFetches.add(String.join(".", Arrays.copyOf(tokens, collection)));
            }
        });
        replaced.keySet().removeIf(path -> !goesThrough(criteriaPaths, path) &&
                (goesThrough(toOneFetches, path) || !goesThrough(sortedPaths, path)));
        Map<String, Set<JoinType>> aliasJoinTypes = new HashMap<>();
        collectAliasedPaths(detachedCriteria, "", aliasJoinTypes);
        // an alias after the first of an association, and an alias of a path that starts at such an alias, makes a
        // join of its own with its own join type, whatever is requested for the association later. The first alias
        // shares the join of the association, whose type a later join or alias replaces, so the plan is asked for it
        Set<String> independentRightJoins = new HashSet<>();
        collectIndependentRightJoins(detachedCriteria, "", new HashMap<>(), new HashSet<>(), independentRightJoins);
        boolean deferForRightJoin = bags < 2 && (rightJoinsToOne(requested) || rightJoinsToOne(replaced) ||
                plansRightJoinToOne(aliasJoinTypes.keySet()) || anyToOne(independentRightJoins));
        // the paths that join or the fetch argument fetch, which an alias of the path does not replace, as on 8.0.x
        Set<String> joinedPaths = hibernateQuery != null ? hibernateQuery.getFetchJoinPaths() : Collections.emptySet();
        Set<String> fetchArgumentPaths = hibernateQuery != null ? hibernateQuery.getFetchArgumentPaths() : Collections.emptySet();
        // the join of an alias that the query declares fetches nothing, see below, so the bag of such an alias is not
        // fetched together with a bag that the query fetches, but its join repeats the elements of that bag
        Set<String> fetchedBagPaths = new HashSet<>();
        for (String path : associationPaths) {
            if (!aliasJoinTypes.containsKey(path) || joinedPaths.contains(path)) {
                fetchedBagPaths.addAll(bagsOnPath(path));
            }
        }
        int fetchedBags = fetchedBagPaths.size();
        // an association block of a criteria query that is not inside a junction or another block fetches its
        // association, so the bag of such a block is fetched together with a bag that join or the fetch argument
        // fetches, which Hibernate refuses for two bags. A block of a detached criteria or a where query fetches nothing
        Set<String> blockPaths = new HashSet<>();
        for (Query.Criterion criterion : detachedCriteria.getCriteria()) {
            if (criterion instanceof DetachedAssociationCriteria<?> block && block.getAlias() == null &&
                    hibernateQuery != null && hibernateQuery.isCriteriaQueryBlock(block)) {
                blockPaths.add(block.getAssociationPath());
            }
        }
        blockPaths.retainAll(associationPaths);
        // the path of an alias that fetches nothing is not fetched by a block either
        blockPaths.removeIf(path -> aliasJoinTypes.containsKey(path) && !joinedPaths.contains(path));
        Set<String> blockBags = new HashSet<>();
        for (String path : blockPaths) {
            blockBags.addAll(bagsOnPath(path));
        }
        // the collections that the criteria of the query join, with an association block, an alias or a property of a
        // collection: the pages of the list go through the rows of those joins
        Set<String> criteriaJoinedCollections = new HashSet<>();
        criteriaPaths.forEach(path -> collectCollectionPaths(path, criteriaJoinedCollections));
        // those that only the criteria of a criteria query join, as a block inside a junction and a property of a
        // collection do: such a join fetches nothing, and repeats the elements of a bag that the query fetches
        Set<String> criteriaCollections = new HashSet<>(criteriaJoinedCollections);
        criteriaCollections.removeAll(joinedCollections);
        boolean criteriaQuery = hibernateQuery != null && hibernateQuery.isRowForEachElement();
        Set<String> bagPathsOutsideBlocks = new HashSet<>();
        for (String path : associationPaths) {
            if (!blockPaths.contains(path)) {
                bagPathsOutsideBlocks.addAll(bagsOnPath(path));
            }
        }
        bagPathsOutsideBlocks.removeAll(blockBags);
        int bagsOutsideBlocks = bagPathsOutsideBlocks.size();
        // An alias joins its path with its own join type, or with the join type that the query requests for the path
        // after the alias, so when the join of the alias has the requested join type, the fetch of the path joins it
        // with a left join, which keeps the rows of the alias's join. A second right join would leave out the
        // unmatched rows of the first one, and a criterion on the alias the unmatched rows of the second. A join type that was requested before an alias with another join type is
        // replaced by the join type of the alias, and the fetch that it asked for joins the path with that join type
        // in a join of its own, as on 8.0.x
        Set<String> replacedByAlias = hibernateQuery != null ? hibernateQuery.getJoinTypesReplacedByAlias() : Collections.emptySet();
        Map<String, JoinType> fetchTypes = new HashMap<>(requested);
        aliasJoinTypes.forEach((path, types) -> fetchTypes.computeIfPresent(path, (fetched, type) ->
                !replacedByAlias.contains(path) &&
                        (types.contains(type) || type == context.getJoinTracker().plannedType(path)) ? JoinType.LEFT : type));
        // The right join of an alias keeps the rows without an instance of the query, which the fetch of a longer path
        // joins from the root and would leave out with an inner join below the alias. The join type of an association
        // below such an alias is applied through the join of the alias, as GORM for Hibernate 5 joins it, and the
        // fetch joins the association with a left join
        requested.forEach((path, joinType) -> {
            String[] tokens = path.split("\\.", -1);
            if (joinType == JoinType.LEFT || aliasJoinTypes.containsKey(path) || firstCollection(tokens) != -1) {
                return;
            }
            for (int i = 1; i < tokens.length; i++) {
                String prefix = String.join(".", Arrays.copyOf(tokens, i));
                if (aliasJoinTypes.containsKey(prefix) && context.getJoinTracker().plannedType(prefix) == JoinType.RIGHT) {
                    context.resolveAssociation(path);
                    fetchTypes.put(path, JoinType.LEFT);
                    return;
                }
            }
        });
        // only a hint names an entity graph
        boolean hinted = hibernateQuery != null && hibernateQuery.hasHints();
        Set<String> graphBags = hinted ? new HashSet<>() : Collections.emptySet();
        Set<String> graphCollections = hinted ? new HashSet<>() : Collections.emptySet();
        if (hinted) {
            hibernateQuery.collectEntityGraphCollections(graphCollections, graphBags);
        }
        Map<String, Fetch<?, ?>> fetches = new HashMap<>();
        Map<String, From<?, ?>> projectionJoins = new HashMap<>();
        requested.forEach((path, joinType) -> {
            if (aliasJoinTypes.containsKey(path) && !joinedPaths.contains(path) && !replacedByAlias.contains(path)) {
                // the join of an alias that the query declares, which the criteria that use the alias make; the join
                // type of an alias is requested for its path, and fetches nothing by itself. The total of a page
                // does not know what the list fetches, and joins the path of a join that came before the alias
                return;
            }
            // a path that ends with a dot has an empty last name, which names no association
            String[] tokens = path.split("\\.", -1);
            int collection = firstCollection(tokens);
            if (collection == NOT_AN_ASSOCIATION_PATH) {
                return;
            }
            boolean restricts = joinType != JoinType.LEFT;
            // a right join of the association that has the collection has rows without an instance of the query,
            // which a restriction to the instances with an element would leave out, so the join type of the
            // collection is left alone there, as on 8.0.x
            String collectionOwner = collection > 0 ? String.join(".", Arrays.copyOf(tokens, collection)) : null;
            boolean ownerRightJoined = collectionOwner != null && (requested.get(collectionOwner) == JoinType.RIGHT ||
                    context.getJoinTracker().plannedType(collectionOwner) == JoinType.RIGHT);
            if (restricts && collection >= 0 && !ownerRightJoined) {
                requestedJoinRestrictions.add(joinedInSubquery(query, root, tokens));
            }
            List<String> bagsOfPath = bagsOnPath(path);
            String bag = bagsOfPath.isEmpty() ? null : bagsOfPath.get(0);
            boolean multiplied = bag != null && containsOtherThan(joinedCollections, bag);
            // The collection of an association block stays with the query when only a sort joins another collection,
            // as on 8.0.x: Hibernate then pages through the instances, and the total counts them
            boolean blockSortedByOther = blockPaths.contains(path) && collection >= 0 &&
                    fetchedCollections.stream().allMatch(collectionPath -> blockPaths.contains(collectionPath)) &&
                    sortedCollections.stream().anyMatch(collectionPath -> !blockPaths.contains(collectionPath));
            // a sort through an association of the elements of a collection that the query fetches joins that
            // association from the fetch, and an inner join there would leave the elements without one out of the
            // collection, so the list loads the collection after the query
            // the fetch of a longer path through the collection joins the association of the sort on that path with
            // a left join, which leaves no element out
            String fetchedCollection = collection >= 0 ? String.join(".", Arrays.copyOf(tokens, collection + 1)) : null;
            // A cursor returns a row of the query as it reads it, so it fetches the collection with the query, as
            // on 8.0.x, and returns an instance once
            boolean sortedThroughElements = !scrolled && collection >= 0 &&
                    sortsThroughElements(sortedPaths, fetchedCollection, path);
            // but a cursor leaves a collection that join requests without a join type or with an inner join, also on a
            // longer path through it, to be read when the sort joins an association of its elements, as GORM for
            // Hibernate 5 does, whose sort would leave elements out of it; a left join still fetches it with the query
            JoinType topLevelJoinType = detachedCriteria.getJoinTypes().get(path);
            if (scrolled && collection >= 0 && detachedCriteria.getFetchStrategies().get(path) == FetchType.EAGER &&
                    (topLevelJoinType == null || topLevelJoinType == JoinType.INNER) &&
                    sortsThroughElements(sortedPaths, fetchedCollection, path)) {
                return;
            }
            boolean deferred = deferForRightJoin && collection >= 0 || bags == 1 && multiplied && !blockSortedByOther ||
                    sortedThroughElements;
            // the join of an alias of another collection repeats the elements of the bag as well, so the list loads
            // the bag after the query, and a cursor fetches it, see setScrolled
            boolean deferredNextToAlias = !scrolled && !deferred && fetchedBags == 1 && multiplied && !blockSortedByOther;
            // the only bag that the query fetches next to the bag of an association block is loaded after the query
            // too, where the fetch argument of a criteria list was ignored on 8.0.x; the count joins it as before
            boolean deferredNextToBlock = !scrolled && !deferred && bag != null && bagsOutsideBlocks == 1 &&
                    !blockBags.isEmpty() && !blockBags.contains(bag);
            // and so is the only bag that a criteria query fetches next to a collection that only its criteria join
            // or that its fetch argument or a fetch mode fetches while its criteria join the bag as well, outside a
            // block of it: 8.0.x did not fetch the bag there, so it held each element once. After join of the bag, it
            // holds each element once for each row of the join of the criteria, as on 8.0.x
            boolean fetchedAsOn80x = joinedPaths.contains(path) && !fetchArgumentPaths.contains(path);
            boolean deferredNextToCriteria = criteriaQuery && !scrolled && !deferred && !deferredNextToAlias && bag != null &&
                    bags == 1 && (containsOtherThan(criteriaCollections, bag) ||
                    criteriaJoinedCollections.contains(bag) && !blockBags.contains(bag) && !fetchedAsOn80x);
            // The count of a query whose criteria join a collection counts the rows of the joins that its criteria make,
            // which the pages go through, as on 8.0.x: it leaves the collection of a block to the join of the block,
            // and does not join a collection that the list fetches, unless the query sorts by it. A sort through a
            // collection that the list fetches with the query and that the criteria join as well goes through the rows
            // of the join of the criteria too, also for a longer path through that collection
            boolean loadedAfter = deferred || deferredNextToAlias || deferredNextToBlock || deferredNextToCriteria;
            boolean fetchedOnly = !criteriaJoinedCollections.isEmpty() && (!goesThrough(sortedPaths, path) ||
                    !loadedAfter && fetchedCollection != null && goesThrough(criteriaPaths, fetchedCollection));
            // The pages of a list that loads the collection after the query because it sorts by an association of
            // its elements go through its instances, as when the query fetched the collection, unless its criteria
            // join that collection or a block fetches it: those pages go through the rows of that join
            boolean byInstance = sortedThroughElements && !criteriaJoinedCollections.contains(fetchedCollection) &&
                    !blockPaths.contains(path);
            if (countsList && collection >= 0 && !byInstance && (blockPaths.contains(path) || fetchedOnly)) {
                // the pages of a block sorted by another collection go through the instances, unless a right join loads
                // the collection of the block after the query, or the criteria join another collection
                listsInstancesOnce |= blockSortedByOther && !deferred && blockPaths.containsAll(criteriaJoinedCollections);
                if (sortedPaths.stream().anyMatch(sortedPath -> path.startsWith(sortedPath + '.'))) {
                    // the sort joins an association that the path goes through, which the list fetches with the
                    // join types of the path, so the count joins it as the list does and counts the same instances
                    planFetchJoins(tokens, collection, fetchTypes);
                }
                return;
            }
            // and so is a bag that the query fetches next to another collection that an entity graph hint names, which
            // Hibernate fetches with the query: the join of another collection, also of a set, repeats the elements
            // of a bag, and so does the join of a collection that the query fetches for a bag of the graph
            // a List that Hibernate maps as a bag is a bag next to a graph as well
            String mappedBag = graphCollections.isEmpty() ? null : firstMappedBag(path);
            boolean deferredNextToGraph = collection >= 0 && (
                    mappedBag != null && containsOtherThan(graphCollections, mappedBag) ||
                    containsOtherThan(graphBags, fetchedCollection));
            // and so is such a List that the single instance of findWhere fetches next to another collection, see
            // setSingleInstance
            String singleInstanceBag = singleInstance && bag == null && collection >= 0 ? firstMappedBag(path) : null;
            boolean deferredForSingleInstance = singleInstanceBag != null &&
                    containsOtherThan(joinedCollections, singleInstanceBag);
            deferredNextToBlock |= deferredNextToCriteria || deferredNextToGraph || deferredForSingleInstance;
            if (countsList && (deferredNextToBlock || deferredNextToAlias) && goesThrough(sortedPaths, path)) {
                // the pages of a list sorted by the bag go through the rows of its join, so the total counts those
                // rows, as for any sort by a collection; the sort joins the bag as the fetch would have
                planFetchJoins(tokens, collection, fetchTypes);
                return;
            }
            // the list of such a sort still lists each instance once, as when the query fetched the collection
            listsInstancesOnce |= countsList && byInstance;
            pagedByInstance |= entitySelect && byInstance;
            if (deferred && (entitySelect || countsList) || (deferredNextToAlias || deferredNextToBlock) && entitySelect) {
                // the list loads the collection after the query, so a sort through it joins it as the fetch would
                // have, and keeps the instances without elements and the rows of a right join, in the list and its count
                planFetchJoins(tokens, collection, fetchTypes);
            }
            if (entitySelect) {
                if (deferred || deferredNextToAlias || deferredNextToBlock) {
                    if (deferredCollectionFetches.isEmpty()) {
                        deferredCollectionFetches = new HashSet<>();
                    }
                    deferredCollectionFetches.add(path);
                    return;
                }
                // a path through a collection is fetched with left joins, so that the collection holds all of its
                // elements; the subquery decides which instances the query returns
                fetchPath(root, tokens, collection, fetchTypes, fetches);
            }
            else if (collection < 0 || countsList && !deferred) {
                // A count joins what the list fetches. The list fetches a collection, so Hibernate lists each of its
                // instances once, and the count counts instances
                joinProjectionPath(root, tokens, collection, fetchTypes, projectionJoins);
                listsInstancesOnce |= countsList && collection >= 0;
            }
        });
    }

    /**
     * An inner join that join requests for a to-one association inside and, or and not fetches nothing, and still
     * decides which instances the query has, as on 8.0.x, unless a later fetch mode or join type of the association
     * took its place.
     */
    private void applyJunctionInnerJoins(Map<String, JoinType> requested) {
        if (hibernateQuery == null) {
            return;
        }
        Set<String> junctionInnerJoins = hibernateQuery.getJunctionInnerJoins();
        if (junctionInnerJoins.isEmpty()) {
            return;
        }
        Map<String, JoinType> superseded = detachedCriteria.getSupersededJoinTypes();
        for (String path : junctionInnerJoins) {
            if (superseded.get(path) == JoinType.INNER && !requested.containsKey(path) && path.indexOf('.') < 0 &&
                    entity.getPropertyByName(path) instanceof ToOne<?> toOne && !(toOne instanceof Embedded)) {
                context.resolveAssociation(path);
            }
        }
    }

    /**
     * Whether a path of associations to a single instance is requested with a right join.
     */
    private boolean rightJoinsToOne(Map<String, JoinType> joinTypes) {
        for (Map.Entry<String, JoinType> entry : joinTypes.entrySet()) {
            if (entry.getValue() == JoinType.RIGHT && isToOnePath(entry.getKey())) {
                return true;
            }
        }
        return false;
    }

    private boolean plansRightJoinToOne(Set<String> paths) {
        for (String path : paths) {
            if (isToOnePath(path) && context.getJoinTracker().plannedType(path) == JoinType.RIGHT) {
                return true;
            }
        }
        return false;
    }

    private boolean anyToOne(Set<String> paths) {
        for (String path : paths) {
            if (isToOnePath(path)) {
                return true;
            }
        }
        return false;
    }

    private boolean isToOnePath(String path) {
        return firstCollection(path.split("\\.", -1)) == -1;
    }

    private static boolean containsOtherThan(Set<String> paths, String path) {
        for (String other : paths) {
            if (!other.equals(path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a sort joins an association of the elements of a collection that the fetch of the path does not join.
     */
    private static boolean sortsThroughElements(Set<String> sortedPaths, String fetchedCollection, String path) {
        for (String sortedPath : sortedPaths) {
            if (sortedPath.startsWith(fetchedCollection + '.') && !path.equals(sortedPath) &&
                    !path.startsWith(sortedPath + '.')) {
                return true;
            }
        }
        return false;
    }

    private static final int NOT_AN_ASSOCIATION_PATH = -2;

    /**
     * The orders of the query. A count also has the orders that it cleared, which still join what they sort by.
     */
    private List<Query.Order> sortOrders(boolean counting) {
        if (!counting || hibernateQuery == null || hibernateQuery.getClearedOrders().isEmpty()) {
            return detachedCriteria.getOrders();
        }
        List<Query.Order> orders = new ArrayList<>(detachedCriteria.getOrders());
        orders.addAll(hibernateQuery.getClearedOrders());
        return orders;
    }

    /**
     * Plans the joins of a path for the sorts of a query as {@link #fetchPath} would fetch them, for the associations on
     * the path whose join types the criteria of the query do not decide.
     */
    private void planFetchJoins(String[] tokens, int collection, Map<String, JoinType> requested) {
        String path = "";
        for (int i = 0; i < tokens.length; i++) {
            path = path.isEmpty() ? tokens[i] : path + '.' + tokens[i];
            JoinType type = collection < 0 || i < collection ? requested.getOrDefault(path, JoinType.LEFT) : JoinType.LEFT;
            context.getJoinTracker().planIfUndecided(path, type);
        }
    }

    /**
     * Collects the paths of the aliases that the query declares with {@code createAlias}, also inside association
     * blocks, whose paths start at the block, as {@link #collectRequestedFetches} names them, with the join types of
     * those aliases.
     */
    private static void collectAliasedPaths(DetachedCriteria<?> owner, String prefix, Map<String, Set<JoinType>> paths) {
        CriteriaVisitor.walk(owner.getCriteria(), new CriteriaVisitor() {
            @Override
            public void alias(HibernateAlias alias) {
                if (alias.explicit()) {
                    paths.computeIfAbsent(prefix + alias.path(), path -> EnumSet.noneOf(JoinType.class)).add(alias.joinType());
                }
            }

            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                collectAliasedPaths(block, prefix + block.getAssociationPath() + '.', paths);
            }
        });
    }

    /**
     * Collects the paths, from the entity of the query, of the aliases that make a right join of their own: an
     * alias of an association that an earlier alias already names, and an alias whose path starts at another alias.
     */
    private static void collectIndependentRightJoins(DetachedCriteria<?> owner, String prefix, Map<String, String> aliasPaths,
            Set<String> aliased, Set<String> rightJoins) {
        CriteriaVisitor.walk(owner.getCriteria(), new CriteriaVisitor() {
            @Override
            public void alias(HibernateAlias alias) {
                if (!alias.explicit()) {
                    return;
                }
                String path = alias.path();
                // the builder names the path of an alias that starts at another alias with a separator
                int separator = path.indexOf(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR);
                int dot = separator >= 0 ? separator : path.indexOf('.');
                String parent = aliasPaths.get(dot < 0 ? path : path.substring(0, dot));
                boolean fromAlias = parent != null && dot >= 0;
                String rest = !fromAlias ? "" : separator >= 0 ?
                        path.substring(separator + grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR.length()) : path.substring(dot + 1);
                String resolved = fromAlias ? parent + '.' + rest : prefix + path;
                aliasPaths.put(alias.alias(), resolved);
                boolean first = aliased.add(resolved);
                if (alias.joinType() == JoinType.RIGHT && (fromAlias || !first)) {
                    rightJoins.add(resolved);
                }
            }

            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                collectIndependentRightJoins(block, prefix + block.getAssociationPath() + '.', aliasPaths, aliased, rightJoins);
            }
        });
    }

    /**
     * Collects the join types that a fetch mode replaced, also inside association blocks, whose paths start at the
     * block, as {@link #collectRequestedFetches} names them. A block replaces the join type of a path after the
     * criteria that enclose it, as the join plan of the query reads them.
     */
    private static void collectReplacedJoinTypes(DetachedCriteria<?> owner, String prefix, Map<String, JoinType> replaced) {
        owner.getSupersededJoinTypes().forEach((path, joinType) -> replaced.put(prefix + path, joinType));
        CriteriaVisitor.walk(owner.getCriteria(), new CriteriaVisitor() {
            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                collectReplacedJoinTypes(block, prefix + block.getAssociationPath() + '.', replaced);
            }
        });
    }

    /**
     * Collects the paths of the associations that the criteria of the query join, for an association block, an alias
     * or a property of an association, also inside association blocks, whose paths start at the block. A path that
     * starts with an alias is the path of the association that the alias names. An alias of a collection of a basic
     * type is joined only when the query refers to it, see {@link QueryAliasRegistrar}, so one that nothing refers to
     * joins nothing.
     */
    private void collectCriteriaPaths(DetachedCriteria<?> owner, String prefix, Map<String, String> aliasPaths,
            Set<String> referredNames, Set<String> paths) {
        CriteriaVisitor.walk(owner.getCriteria(), new CriteriaVisitor() {
            @Override
            public void alias(HibernateAlias alias) {
                String path = pathFromRoot(alias.path(), prefix, aliasPaths);
                if (!alias.explicit() || referredNames.contains(alias.alias()) || !namesBasicCollection(path)) {
                    paths.add(path);
                }
            }

            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                paths.add(prefix + block.getAssociationPath());
                collectCriteriaPaths(block, prefix + block.getAssociationPath() + '.', aliasPaths, referredNames, paths);
            }

            @Override
            public void property(String property) {
                String path = property == null ? null : withoutRootPrefix(property);
                int dot = path == null ? -1 : path.lastIndexOf('.');
                if (dot > 0) {
                    paths.add(pathFromRoot(path.substring(0, dot), prefix, aliasPaths));
                }
            }
        });
    }

    /**
     * The names that the property paths of the criteria, also inside association blocks, of the orders and of the
     * projections of the query start with, which is how the query refers to an alias.
     */
    private Set<String> referredNames() {
        Set<String> names = new HashSet<>();
        collectReferredNames(detachedCriteria.getCriteria(), null, names);
        for (Query.Order order : sortOrders(true)) {
            names.add(firstName(order.getProperty()));
        }
        for (Query.Projection projection : projections.getProjectionList()) {
            if (projection instanceof Query.PropertyProjection property) {
                names.add(firstName(property.getPropertyName()));
            }
        }
        return names;
    }

    /**
     * Collects the first names of the property paths of the criteria. Inside an association block, a name of a property
     * of the associated entity is that property, and refers to no alias.
     *
     * @param blockEntity the entity of the association block that the criteria are in, or {@code null}
     */
    private static void collectReferredNames(List<Query.Criterion> criteria, PersistentEntity blockEntity, Set<String> names) {
        CriteriaVisitor.walk(criteria, new CriteriaVisitor() {
            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                collectReferredNames(block.getCriteria(), block.getAssociation() != null ? block.getAssociation().getAssociatedEntity() : null, names);
            }

            @Override
            public void associationQuery(HibernateAssociationQuery query) {
                collectReferredNames(query.getAssociationCriteria(), null, names);
            }

            @Override
            public void property(String property) {
                if (property != null && (blockEntity == null || blockEntity.getPropertyByName(firstName(property)) == null)) {
                    names.add(firstName(property));
                }
            }
        });
    }

    /**
     * The first name of a property path, before a dot or the separator of an alias.
     */
    private static String firstName(String path) {
        String name = withoutRootPrefix(path);
        int dot = name.indexOf('.');
        int separator = name.indexOf(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR);
        int end = dot < 0 ? separator : separator < 0 ? dot : Math.min(dot, separator);
        return end < 0 ? name : name.substring(0, end);
    }

    /**
     * Whether a path of associations from the entity ends with a collection of a basic type.
     */
    private boolean namesBasicCollection(String path) {
        PersistentEntity current = entity;
        String[] tokens = path.split("\\.");
        for (int i = 0; i < tokens.length; i++) {
            if (current == null || !(current.getPropertyByName(tokens[i]) instanceof Association<?> association)) {
                return false;
            }
            if (i == tokens.length - 1) {
                return association instanceof Basic;
            }
            current = association.getAssociatedEntity();
        }
        return false;
    }

    /**
     * Collects the path from the root of the query of each alias that the criteria declare, with {@code createAlias}
     * or on an association block, also inside association blocks, as the join plan of the query resolves an alias.
     */
    private static void collectAliasPaths(DetachedCriteria<?> owner, String prefix, Map<String, String> aliasPaths) {
        CriteriaVisitor.walk(owner.getCriteria(), new CriteriaVisitor() {
            @Override
            public void alias(HibernateAlias alias) {
                if (alias.explicit()) {
                    aliasPaths.put(alias.alias(), pathFromRoot(alias.path(), prefix, aliasPaths));
                }
            }

            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                String path = prefix + block.getAssociationPath();
                if (block.getAlias() != null) {
                    aliasPaths.put(block.getAlias(), path);
                }
                collectAliasPaths(block, path + '.', aliasPaths);
            }
        });
    }

    /**
     * The path from the root of the query of a path that starts at an alias, or else at the given prefix, as the join
     * plan of the query resolves it.
     */
    private static String pathFromRoot(String path, String prefix, Map<String, String> aliasPaths) {
        int separator = path.indexOf(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR);
        if (separator >= 0) {
            String base = aliasPaths.get(path.substring(0, separator));
            return base != null ?
                    base + '.' + path.substring(separator + grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR.length()) :
                    prefix + path;
        }
        int dot = path.indexOf('.');
        String base = aliasPaths.get(dot < 0 ? path : path.substring(0, dot));
        if (base != null) {
            return dot < 0 ? base : base + path.substring(dot);
        }
        return prefix + path;
    }

    /**
     * Whether one of the paths is the path or goes on from it.
     */
    private static boolean goesThrough(Set<String> paths, String path) {
        return paths.stream().anyMatch(other -> other.equals(path) || other.startsWith(path + '.'));
    }

    private void collectRequestedFetches(DetachedCriteria<?> owner, String prefix, Map<String, JoinType> requested) {
        owner.getFetchStrategies().forEach((path, fetchType) -> {
            String wholePath = prefix + path;
            if (fetchType == FetchType.EAGER) {
                requested.put(wholePath, owner.getJoinTypes().getOrDefault(path, JoinType.LEFT));
            }
            else {
                requested.remove(wholePath);
            }
        });
        // the blocks after the paths that their owner requests, so that the join type that a block gives to a block
        // inside it is the join type of that path, as it is for the join that the criteria of the block make
        CriteriaVisitor.walk(owner.getCriteria(), new CriteriaVisitor() {
            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                // a join that an association block of a detached criteria or a where query requests is left alone, as
                // with Hibernate 5, which applies only one that a block of a criteria query requests
                if (hibernateQuery != null && hibernateQuery.isCriteriaQueryBlock(block)) {
                    collectRequestedFetches(block, prefix + block.getAssociationPath() + '.', requested);
                }
            }
        });
    }

    /**
     * Whether the pages of the list last built by {@link #createQuery()} go through its instances although the query
     * has a row for each element of a collection: the list fetches the collection, which it loads after the query
     * because it sorts by an association of the elements, so its pages are those of a query that fetches the
     * collection, and its total counts the instances.
     */
    boolean isPagedByInstance() {
        return pagedByInstance;
    }

    Set<String> getDeferredCollectionFetches() {
        return Collections.unmodifiableSet(deferredCollectionFetches);
    }

    private void collectCollectionPaths(String path, Set<String> paths) {
        PersistentEntity current = entity;
        String prefix = "";
        for (String token : path.split("\\.")) {
            if (current == null || !(current.getPropertyByName(token) instanceof Association<?> association)) {
                return;
            }
            prefix = prefix.isEmpty() ? token : prefix + '.' + token;
            if (association instanceof ToMany) {
                paths.add(prefix);
            }
            current = association.getAssociatedEntity();
        }
    }

    private List<String> bagsOnPath(String path) {
        List<String> bags = new ArrayList<>();
        PersistentEntity current = entity;
        String prefix = "";
        for (String token : path.split("\\.")) {
            if (current == null || !(current.getPropertyByName(token) instanceof Association<?> association)) {
                return bags;
            }
            prefix = prefix.isEmpty() ? token : prefix + '.' + token;
            if (association instanceof ToMany && association.getType() == Collection.class) {
                // a path through two bags fetches both of them
                bags.add(prefix);
            }
            current = association.getAssociatedEntity();
        }
        return bags;
    }

    /**
     * Returns the first collection on a path of associations that Hibernate maps as a bag, also a {@code List} without
     * an index column, see {@link HibernateQuery#isBag}, or {@code null}.
     */
    private String firstMappedBag(String path) {
        PersistentEntity current = entity;
        String prefix = "";
        for (String token : path.split("\\.")) {
            if (current == null || !(current.getPropertyByName(token) instanceof Association<?> association)) {
                return null;
            }
            prefix = prefix.isEmpty() ? token : prefix + '.' + token;
            if (association instanceof ToMany && hibernateQuery.isBag(current, association)) {
                return prefix;
            }
            current = association.getAssociatedEntity();
        }
        return null;
    }

    /**
     * Returns the index of the first collection on a path of associations from the entity, {@code -1} when the
     * path has none, or {@link #NOT_AN_ASSOCIATION_PATH} when the path names something else than associations.
     */
    private int firstCollection(String[] tokens) {
        PersistentEntity current = entity;
        int collection = -1;
        for (int i = 0; i < tokens.length; i++) {
            if (current == null || !(current.getPropertyByName(tokens[i]) instanceof Association<?> association)) {
                return NOT_AN_ASSOCIATION_PATH;
            }
            if (association instanceof Embedded) {
                // a join type requested through an embedded component is left alone, as with Hibernate 5
                return NOT_AN_ASSOCIATION_PATH;
            }
            if (association instanceof ToMany && association instanceof HibernatePersistentProperty mapped &&
                    !HibernateToManyProperty.isBoundAsCollection(mapped)) {
                // a collection that is mapped to a column of its owner, as a serializable one is, has nothing to join
                return NOT_AN_ASSOCIATION_PATH;
            }
            if (association instanceof ToMany && collection < 0) {
                collection = i;
            }
            if (association instanceof Basic) {
                // a collection of a basic type has no entity to go on from
                return i == tokens.length - 1 ? collection : NOT_AN_ASSOCIATION_PATH;
            }
            current = association.getAssociatedEntity();
        }
        return collection;
    }

    /**
     * Fetches each to-one prefix with its own requested type, or LEFT when none was requested, independently of
     * which path reaches it first. From the first collection onwards, LEFT keeps every fetched element.
     */
    private void fetchPath(Root<?> root, String[] tokens, int collection, Map<String, JoinType> requested, Map<String, Fetch<?, ?>> fetches) {
        FetchParent<?, ?> parent = root;
        StringBuilder path = new StringBuilder();
        for (int i = 0; i < tokens.length; i++) {
            path.append(i == 0 ? "" : ".").append(tokens[i]);
            Fetch<?, ?> fetch = fetches.get(path.toString());
            if (fetch == null) {
                try {
                    JoinType type = collection < 0 || i < collection ? requested.getOrDefault(path.toString(), JoinType.LEFT) : JoinType.LEFT;
                    fetch = parent.fetch(tokens[i], type);
                }
                catch (IllegalArgumentException ignored) {
                    // not a fetchable association; the plain join handling remains in place
                    return;
                }
                fetches.put(path.toString(), fetch);
            }
            parent = fetch;
        }
    }

    /**
     * A projection and a count join a path as the entity fetch does: each to-one prefix with its requested type, and
     * from the first collection onwards with left joins.
     */
    private static void joinProjectionPath(Root<?> root, String[] tokens, int collection, Map<String, JoinType> requested, Map<String, From<?, ?>> joins) {
        From<?, ?> parent = root;
        String path = "";
        for (int i = 0; i < tokens.length; i++) {
            path = path.isEmpty() ? tokens[i] : path + '.' + tokens[i];
            From<?, ?> join = joins.get(path);
            if (join == null) {
                JoinType type = collection < 0 || i < collection ? requested.getOrDefault(path, JoinType.LEFT) : JoinType.LEFT;
                join = parent.join(tokens[i], type);
                joins.put(path, join);
            }
            parent = join;
        }
    }

    /**
     * Returns the restriction to the instances for which an inner join of an association path returns a row.
     */
    private Predicate joinedInSubquery(AbstractQuery<?> query, Root<?> root, String[] tokens) {
        Subquery<Integer> subquery = query.subquery(Integer.class);
        Root<?> correlated = subquery.from(entity.getJavaClass());
        From<?, ?> from = correlated;
        for (String token : tokens) {
            from = from.join(token, JoinType.INNER);
        }
        subquery.select(criteriaBuilder.literal(1)).where(criteriaBuilder.equal(correlated, root));
        return criteriaBuilder.exists(subquery);
    }

    public <T> void populateSubquery(JpaSubQuery<T> subquery) {
        populateSubquery(subquery, false);
    }

    /**
     * Populates the subquery that the rows of a query with projections are counted from. Unlike a subquery of
     * the criteria, it has the inner joins that the query requests and the joins of its sort, which decide the
     * rows that the query lists, so that the count is the number of those rows.
     *
     * @param subquery the subquery to count the rows of
     */
    public <T> void populateCountSubquery(JpaSubQuery<T> subquery) {
        populateSubquery(subquery, true);
    }

    @SuppressWarnings("unchecked")
    private <T> void populateSubquery(JpaSubQuery<T> subquery, boolean counted) {
        var projectionList = collectProjections();
        Class<?> javaClass = entity.getJavaClass();
        Root<?> root = subquery.from(javaClass);

        context = aliasRegistrar.createContext(parentContext, root);

        // a subquery fetches nothing, so the joins that it requests only decide which rows it selects; the subquery
        // that counts a list of distinct entities joins what that list fetches, so that it counts what the list returns
        applyRequestedJoins(subquery, root, false, counted && isDistinctEntities());

        selectProjections((AbstractQuery<?>) subquery, projectionList);

        assignGroupBy(subquery, context);

        assignCriteria(subquery, root, context, entity);
        if (counted) {
            assignOrderBy(null, context, true);
        }
    }

    private List<Query.Projection> collectProjections() {
        return projections.getProjectionList();
    }

    private void selectProjections(AbstractQuery<?> query, List<Query.Projection> projectionList) {
        if (projectionList.isEmpty()) {
            JpaProjectionAdapter.selectRoot(context, query);
        } else {
            new JpaProjectionAdapter(criteriaBuilder, context, entity).adapt(projections, query);
        }
    }

    private JpaCriteriaQuery<?> createCriteriaQuery(List<Query.Projection> projections) {
        Query.Projection first = null;
        for (Query.Projection projection : projections) {
            if (!(projection instanceof Query.DistinctProjection) && !(projection instanceof SqlGroupProjection)) {
                if (first != null) {
                    return (JpaCriteriaQuery<?>) criteriaBuilder.createTupleQuery();
                }
                first = projection;
            }
        }

        if (first == null) {
            return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(entity.getJavaClass());
        } else {
            if (first instanceof Query.CountProjection || first instanceof Query.CountDistinctProjection) {
                return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(Long.class);
            } else if (first instanceof Query.AvgProjection) {
                return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(Double.class);
            } else if (first instanceof Query.IdProjection) {
                var identity = entity.getIdentity();
                Class<?> projectionType = identity != null ? identity.getType() : Object.class;
                return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(projectionType);
            } else if (first instanceof Query.PropertyProjection propertyProjection) {
                return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(resolveProjectionType(propertyProjection));
            } else if (first instanceof SqlProjection sqlProjection) {
                return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(sqlProjection.getType());
            }
            return (JpaCriteriaQuery<?>) criteriaBuilder.createQuery(entity.getJavaClass());
        }
    }

    private void assignGroupBy(AbstractQuery<?> query, JpaQueryContext context) {
        if (!hasGroupProjection()) {
            return;
        }
        var translator = new JpaProjectionTranslator(criteriaBuilder, context, entity);
        var groupByExpressions = projections.getProjectionList().stream()
                .map(projection -> {
                    if (projection instanceof Query.GroupPropertyProjection groupPropertyProjection) {
                        return context.getFullyQualifiedExpression(groupPropertyProjection.getPropertyName());
                    } else if (projection instanceof SqlGroupProjection sqlGroupProjection) {
                        // the column alias of a SQL projection does not reach the SQL, so a group by clause that
                        // names one, quoted or not, groups by the SQL it stands for; as in standard SQL, a name in
                        // double quotes is case sensitive, while backquotes (MySQL) and square brackets (SQL Server)
                        // leave a column alias case insensitive
                        String groupBy = sqlGroupProjection.getSql().trim();
                        String name = SqlText.of(groupBy, SqlSyntax.forCriteriaBuilder(criteriaBuilder)).unquoted();
                        boolean caseSensitive = groupBy.startsWith("\"") && !name.equals(groupBy);
                        SqlProjection aliased = findSqlProjection(name, !caseSensitive);
                        return translator.translateSql(aliased != null ? aliased.getSql() : sqlGroupProjection.getSql(), null);
                    }
                    return null;
                })
                .filter(Objects::nonNull)
                .toArray(Expression[]::new);
        if (groupByExpressions.length > 0) {
            query.groupBy(groupByExpressions);
        }
    }

    private boolean hasGroupProjection() {
        for (Query.Projection projection : projections.getProjectionList()) {
            if (projection instanceof Query.GroupPropertyProjection || projection instanceof SqlGroupProjection) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the SQL projection whose column alias is the given name, or {@code null}.
     */
    private SqlProjection findSqlProjection(String name, boolean ignoreCase) {
        for (Query.Projection projection : projections.getProjectionList()) {
            if (projection instanceof SqlProjection sqlProjection && sqlProjection.getColumnAlias() != null &&
                    (ignoreCase ? sqlProjection.getColumnAlias().equalsIgnoreCase(name) : sqlProjection.getColumnAlias().equals(name))) {
                return sqlProjection;
            }
        }
        return null;
    }

    private Class<?> resolveProjectionType(Query.PropertyProjection projection) {
        PersistentEntity persistentEntity = entity.getMappingContext().getPersistentEntity(entity.getJavaClass().getName());
        String propertyName = projection.getPropertyName();
        if (propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
            propertyName = propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR, 2)[1];
        }

        var property = persistentEntity.getPropertyByName(propertyName);
        if (property == null) {
            return Object.class;
        }
        return property.getType();
    }

    @SuppressWarnings("unchecked")
    private void assignOrderBy(CriteriaQuery<?> cq, JpaQueryContext context, boolean countOnly) {
        // a handler can change the orders of the criteria, so the query is ordered by those it had before the handlers
        // ran; a count runs no handler, and the copy of an empty list allocates nothing
        List<Query.Order> orders = countOnly ? sortOrders(true) : List.copyOf(sortOrders(false));
        if (orders.isEmpty() && !countOnly) {
            return;
        }
        boolean distinctEntities = isDistinctEntities();
        List<jakarta.persistence.criteria.Order> jpaOrders = new ArrayList<>();
        for (Query.Order order : orders) {
            PredicateGenerator.OrderHandler customHandler = PredicateGenerator.orderHandler(order.getClass());
            if (customHandler != null) {
                if (countOnly) {
                    // a count leaves the orders out, handled ones too: a handler builds an order and no join
                    continue;
                }
                // the handler of a Query.Order subclass builds its JPA order, or leaves the order out
                jakarta.persistence.criteria.Order customOrder =
                        customHandler.handle(cq, context.getRoot(), criteriaBuilder, order, context);
                if (customOrder != null) {
                    if (distinctEntities && !context.isColumnOfRoot(customOrder.getExpression())) {
                        distinctInMemory = true;
                    }
                    jpaOrders.add(customOrder);
                }
                continue;
            }
            var propertyName = order.getProperty();
            SqlProjection sqlProjection = findSqlProjection(propertyName, false);
            Expression<?> expression;
            if (sqlProjection != null) {
                expression = context.getSelectionAlias(sqlProjection.getColumnAlias());
            } else if (isSelected(withoutRootPrefix(propertyName))) {
                // a distinct or grouped query can only be ordered by what it selects, so an order by what a
                // projection selects sorts by the expression of the projection and not through a join of its own
                expression = context.getFullyQualifiedExpression(withoutRootPrefix(propertyName));
            } else {
                expression = context.getSortExpression(propertyName, endsWithForeignKey(entity, propertyName, context), countOnly);
            }
            if (expression == null) {
                // an order that names nothing is a mistake that ignoring would hide, in a count as well
                throw new IllegalArgumentException("Invalid " + HibernateQueryArgument.SORT.value() + " property");
            }
            if (countOnly) {
                // Keep the joins of the sort without ordering the aggregate: they decide the rows that the
                // list pages through, so the count has a row for each element of a collection that it sorts by
                continue;
            }
            if (distinctEntities && !context.isColumnOfRoot(expression)) {
                distinctInMemory = true;
            }
            sortedByCollection |= projections.getProjectionList().isEmpty() && readsCollection(expression);
            boolean ascending = order.getDirection().equals(Query.Order.Direction.ASC);
            if (order.isIgnoreCase() && expression.getJavaType().equals(String.class)) {
                // a static list folds the case as its HQL does, with upper, which sorts other characters than lower
                Expression<String> folded = hibernateQuery != null && hibernateQuery.isSortedByUpperCase() ?
                        criteriaBuilder.upper((Expression<String>) expression) : criteriaBuilder.lower((Expression<String>) expression);
                jpaOrders.add(ascending ? criteriaBuilder.asc(folded) : criteriaBuilder.desc(folded));
            } else {
                jpaOrders.add(ascending ? criteriaBuilder.asc(expression) : criteriaBuilder.desc(expression));
            }
        }
        if (countOnly) {
            if (listsInstancesOnce && cq != null && isEntityCount()) {
                // The list fetches a collection, and Hibernate lists each instance of such a query once, so its total
                // counts instances and not the rows of the joins
                Expression<Long> instances = criteriaBuilder.countDistinct(context.getRoot());
                if (context.getRoot() instanceof From<?, ?> from && JpaProjectionTranslator.hasRightJoin(from)) {
                    // the list has one null for the rows of a right join without an instance, which the count of
                    // the distinct instances leaves out
                    Expression<Long> unmatched = criteriaBuilder.count(criteriaBuilder.<Integer>selectCase()
                            .when(criteriaBuilder.isNull(from), 1).otherwise(criteriaBuilder.nullLiteral(Integer.class)));
                    instances = criteriaBuilder.sum(instances, criteriaBuilder.<Long>selectCase()
                            .when(criteriaBuilder.gt(unmatched, 0L), 1L).otherwise(0L));
                }
                ((CriteriaQuery<Long>) cq).select(instances);
            }
            // a count has the joins of its orders and no order
            return;
        }
        if (distinctInMemory) {
            // SQL only orders a distinct query by what it selects, and an order through a join is not among
            // the columns of the entity; without the keyword the entities are made distinct once they are read
            cq.distinct(false);
        }
        if (!jpaOrders.isEmpty()) {
            cq.orderBy(jpaOrders);
        }
    }

    /**
     * A sort path without the {@code root.} prefix, which names the queried class, as the sort of a list reads it.
     */
    private static String withoutRootPrefix(String propertyName) {
        return propertyName.startsWith("root.") ? propertyName.substring(5) : propertyName;
    }

    /**
     * Whether an expression is read from a collection, through a join of the collection or through its path.
     */
    private static boolean readsCollection(Expression<?> expression) {
        Path<?> path = expression instanceof Path<?> p ? p : null;
        while (path != null) {
            if (path.getModel() instanceof Attribute<?, ?> attribute && attribute.isCollection()) {
                return true;
            }
            path = path instanceof Join<?, ?> join ? join.getParent() : path.getParentPath();
        }
        return false;
    }

    /**
     * Whether the query selects distinct entities and nothing else, as {@code listDistinct} does.
     */
    private boolean isDistinctEntities() {
        List<Query.Projection> projectionList = projections.getProjectionList();
        return !projectionList.isEmpty() && allDistinct(projectionList);
    }

    private static boolean allDistinct(List<Query.Projection> projectionList) {
        for (Query.Projection projection : projectionList) {
            if (!(projection instanceof Query.DistinctProjection)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a sort path from an entity ends with a foreign key: the identifier of an association that has its
     * key in the table before it on the path. An explicit alias starts at its associated entity.
     */
    private static boolean endsWithForeignKey(PersistentEntity from, String propertyName, JpaQueryContext context) {
        String[] tokens = withoutRootPrefix(propertyName).split("\\.");
        PersistentEntity current = from;
        int first = 0;
        HibernateAlias alias = context.getAliasRegistry().getDefinition(tokens[0]);
        if (alias != null && alias.explicit()) {
            Expression<?> expression = context.getAliasedExpression(tokens[0]);
            current = expression == null ? null : from.getMappingContext().getPersistentEntity(expression.getJavaType().getName());
            first = 1;
        }
        for (int i = first; i < tokens.length - 1 && current != null; i++) {
            if (!(current.getPropertyByName(tokens[i]) instanceof Association<?> association)) {
                return false;
            }
            if (i == tokens.length - 2) {
                return HqlListQueryBuilder.isForeignKey(association, tokens[i + 1]);
            }
            current = association.getAssociatedEntity();
        }
        return false;
    }

    /**
     * Whether the query selects what an order by the property sorts by: the property itself, or the association
     * or component that the property belongs to, as {@code distinct('club')} does for an order by
     * {@code club.name}. Such an order sorts by the expression of the projection, which is read from the join
     * that the projection has made.
     */
    private boolean isSelected(String propertyName) {
        int owner = propertyName.lastIndexOf('.');
        return isSelectedProperty(propertyName) || owner > 0 && isSelectedProperty(propertyName.substring(0, owner));
    }

    /**
     * Whether a projection of the query selects the property as it is, as {@code property()}, {@code distinct()}
     * and {@code groupProperty()} do, and not an aggregate of it.
     */
    private boolean isSelectedProperty(String propertyName) {
        for (Query.Projection projection : projections.getProjectionList()) {
            if (projection instanceof Query.PropertyProjection selected &&
                    !(projection instanceof Query.CountDistinctProjection || projection instanceof Query.AvgProjection ||
                            projection instanceof Query.MaxProjection || projection instanceof Query.MinProjection ||
                            projection instanceof Query.SumProjection)) {
                String selectedName = selected.getPropertyName();
                int separator = selectedName.indexOf(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR);
                if (propertyName.equals(separator < 0 ? selectedName : selectedName.substring(separator + 1))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether the query selects nothing but counts, as {@code count()} and {@code countDistinct()} do: such a query
     * has one row, so the criteria's orders do not apply to it. A query that groups and counts keeps its orders.
     */
    private boolean isCountOnly() {
        List<Query.Projection> projectionList = projections.getProjectionList();
        for (Query.Projection projection : projectionList) {
            if (!(projection instanceof Query.CountProjection || projection instanceof Query.CountDistinctProjection)) {
                return false;
            }
        }
        return !projectionList.isEmpty();
    }

    /**
     * Whether the query counts its instances and selects nothing else, as {@code count()} and the total of a paged list
     * do. Such a count joins what the list with the same criteria fetches, so that it counts the instances that the list
     * returns. A count of a property, or a count next to another projection, counts the values of the rows that the
     * criteria select, which a join of a fetched collection would repeat.
     */
    private boolean isEntityCount() {
        List<Query.Projection> projectionList = projections.getProjectionList();
        return projectionList.size() == 1 && projectionList.get(0).getClass() == Query.CountProjection.class;
    }

    private void assignCriteria(
            AbstractQuery<?> cq, Root<?> root, JpaQueryContext context, GrailsHibernatePersistentEntity entity) {
        List<Query.Criterion> criteriaList = detachedCriteria.getCriteria();
        if (!criteriaList.isEmpty()) {
            aliasRegistrar.discover(criteriaList, context);
            var predicateGenerator = new PredicateGenerator(criteriaBuilder, conversionService);
            predicateGenerator.setComparedAsStatement(comparedAsStatement || hibernateQuery != null && hibernateQuery.isComparedAsStatement());
            var predicate = predicateGenerator.generate(cq, root, criteriaList, context, entity);
            if (predicate != null) {
                requestedJoinRestrictions.add(0, predicate);
            }
        }
        if (!requestedJoinRestrictions.isEmpty()) {
            cq.where(requestedJoinRestrictions.toArray(new Predicate[0]));
            requestedJoinRestrictions.clear();
        }
    }
}
