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

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.persistence.criteria.JoinType;

import grails.gorm.DetachedCriteria;
import grails.orm.HibernateCriteriaBuilder;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.query.Query;

/**
 * Builds the {@link JoinPlan} of a query: it reads every alias, association block, dotted property and configured
 * join type of the criteria, including those inside association blocks, and names each association from the root
 * of the query.
 *
 * <p>Two passes read the criteria. The first only learns which path each alias names, so that the second can tell
 * an association criterion that carries an alias, which {@code createAlias} adds, from a block the user wrote.</p>
 *
 * @since 8.0.1
 */
final class JoinPlanner {

    private final DetachedCriteria<?> criteria;
    private final HibernateQuery hibernateQuery;
    private final Map<String, String> aliasPaths = new HashMap<>();
    private final Map<String, String> pathOwners = new HashMap<>();
    private final Map<String, JoinType> lastAliasTypes = new HashMap<>();
    private final Set<String> replacedByFetchMode = new HashSet<>();
    private final Set<String> createdAliases = new HashSet<>();
    private JoinPlan target;

    private JoinPlanner(DetachedCriteria<?> criteria, HibernateQuery hibernateQuery) {
        this.criteria = criteria;
        this.hibernateQuery = hibernateQuery;
    }

    /**
     * @param criteria the criteria of the query or subquery
     * @param hibernateQuery the query that holds aliases created through {@code createAlias}, or {@code null}
     * @return the join type of every association path of the query
     */
    static JoinPlan plan(DetachedCriteria<?> criteria, HibernateQuery hibernateQuery) {
        return new JoinPlanner(criteria, hibernateQuery).plan();
    }

    private JoinPlan plan() {
        JoinPlan plan = new JoinPlan();
        configure(plan, "", criteria);
        for (JoinPlan pass : new JoinPlan[] {new JoinPlan(), plan}) {
            target = pass;
            if (hibernateQuery != null) {
                hibernateQuery.getAliases().forEach(alias -> declareAlias(alias, ""));
            }
            scan(criteria.getCriteria(), "", requestedJoinTypes(criteria));
        }
        // createAlias configures the join type of its path as well, so a join type that is the type of the last
        // alias of the path is that alias again, and any other one was configured after the aliases
        plan.configuredTypes().forEach((path, joinType) -> {
            if (replacedByFetchMode.contains(path) && !plan.names(path)) {
                // a join type that a fetch mode replaced is kept for the join that criteria or a sort make of the
                // association itself: without criteria on it, it decides nothing for the paths above it
                plan.overrideOnly(path, joinType);
                return;
            }
            if (lastAliasTypes.get(path) != joinType) {
                plan.override(path, joinType);
            }
        });
        return plan;
    }

    /**
     * The join types that criteria request for their associations. A fetch mode that was requested for an
     * association after a join type replaces the join type for what the query fetches, but the join that criteria
     * on the association make keeps it.
     */
    private static Map<String, JoinType> requestedJoinTypes(DetachedCriteria<?> owner) {
        Map<String, JoinType> superseded = owner.getSupersededJoinTypes();
        if (superseded.isEmpty()) {
            return owner.getJoinTypes();
        }
        Map<String, JoinType> joinTypes = new HashMap<>(superseded);
        joinTypes.putAll(owner.getJoinTypes());
        return joinTypes;
    }

    private void configure(JoinPlan plan, String scope, DetachedCriteria<?> owner) {
        requestedJoinTypes(owner).forEach((path, joinType) -> {
            if (!path.contains(HibernateCriteriaBuilder.ALIAS_SEPARATOR) && (!scope.isEmpty() || decidesJoins(path, joinType))) {
                plan.configure(join(scope, path), scope.isEmpty() && joinsLeftBeforeDot(path) ? JoinType.LEFT : joinType);
                if (!owner.getJoinTypes().containsKey(path)) {
                    replacedByFetchMode.add(join(scope, path));
                }
            }
        });
    }

    /**
     * Whether a join type requested for a path of the queried class decides the joins of the query. A path whose
     * names are not all associations, as {@code author.name}, has nothing to join, so its join type decides nothing
     * and the join that a sort makes through the association, as {@code sort('author.name')}, is the join without
     * it, as with Hibernate 5, whose where queries and detached criteria only count a left join requested for an
     * association below the association that a sort joins. A criteria query of Hibernate 5 counts a left join
     * requested for any path below it, so a left join that a criteria query requests still decides that join.
     */
    private boolean decidesJoins(String path, JoinType joinType) {
        if (joinType == JoinType.LEFT && hibernateQuery != null && hibernateQuery.isRowForEachElement()) {
            return true;
        }
        PersistentEntity current = criteria.getPersistentEntity();
        for (String name : path.split("\\.")) {
            if (!((current != null ? current.getPropertyByName(name) : null) instanceof Association<?> association)) {
                return false;
            }
            current = association.getAssociatedEntity();
        }
        return true;
    }

    /**
     * Whether a join type requested for a path of the queried class that ends with a dot, as {@code author.}, is a
     * left join of the association before the dot, whatever the join type. A where query, a detached criteria and a
     * dynamic finder of Hibernate 5 join that association for such a path and look its join type up under the name of
     * the association, which has none, so they join it with a left join, and a sort through it, as
     * {@code sort('author.name')}, keeps the instances without one. A criteria query, a static {@code list},
     * {@code findWhere} and {@code findAllWhere} of Hibernate 5 join it with the join type.
     */
    private boolean joinsLeftBeforeDot(String path) {
        return path.endsWith(".") && hibernateQuery != null && !hibernateQuery.isRowForEachElement() &&
                !hibernateQuery.isJoinTypeAppliedBeforeDot();
    }

    private void scan(List<Query.Criterion> criteria, String scope, Map<String, JoinType> ownerJoinTypes) {
        CriteriaVisitor.walk(criteria, new CriteriaVisitor() {
            @Override
            public void alias(HibernateAlias alias) {
                if (alias.explicit()) {
                    declareAlias(alias, scope);
                }
            }

            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                scanBlock(block, scope, ownerJoinTypes);
            }

            @Override
            public void associationQuery(HibernateAssociationQuery query) {
                String path = join(scope, query.associationPath);
                target.declare(path, joinType(path, query.associationPath, ownerJoinTypes));
                scan(query.getAssociationCriteria(), path, Map.of());
            }

            @Override
            public void property(String property) {
                mention(property, scope);
            }
        });
    }

    private void declareAlias(HibernateAlias alias, String scope) {
        String path = absolutePath(alias.path(), scope);
        if (pathOwners.computeIfAbsent(path, key -> alias.alias()).equals(alias.alias())) {
            target.declare(path, alias.joinType());
        }
        lastAliasTypes.put(path, alias.joinType());
        createdAliases.add(alias.alias());
        aliasPaths.put(alias.alias(), path);
    }

    private void scanBlock(DetachedAssociationCriteria<?> block, String scope, Map<String, JoinType> ownerJoinTypes) {
        if (block.getAssociation() instanceof Embedded) {
            return;
        }
        String path = join(scope, block.getAssociationPath());
        configure(target, path, block);
        boolean declaredByCreateAlias = block.getAlias() != null && createdAliases.contains(block.getAlias()) &&
                path.equals(aliasPaths.get(block.getAlias()));
        if (!declaredByCreateAlias) {
            target.declare(path, joinType(path, block.getAssociationPath(), ownerJoinTypes));
        }
        if (block.getAlias() != null) {
            aliasPaths.put(block.getAlias(), path);
        }
        scan(block.getCriteria(), path, requestedJoinTypes(block));
    }

    /**
     * The join type a block asks for: the one configured for its path, then the one its container configured for
     * it, and otherwise an inner join.
     */
    private JoinType joinType(String path, String associationPath, Map<String, JoinType> ownerJoinTypes) {
        JoinType configured = target.configured(path);
        if (configured == null) {
            configured = ownerJoinTypes.get(associationPath);
        }
        return configured != null ? configured : JoinType.INNER;
    }

    private void mention(String property, String scope) {
        int dot = property.lastIndexOf('.');
        if (dot < 0) {
            return;
        }
        String holder = property.substring(0, dot);
        if (!aliasPaths.containsKey(holder)) {
            target.mention(absolutePath(holder, scope));
        }
    }

    /**
     * The path from the root of the query of a path that is relative to a scope, or that starts at an alias.
     */
    private String absolutePath(String path, String scope) {
        int separator = path.indexOf(HibernateCriteriaBuilder.ALIAS_SEPARATOR);
        if (separator >= 0) {
            String base = aliasPaths.get(path.substring(0, separator));
            return base != null ?
                    join(base, path.substring(separator + HibernateCriteriaBuilder.ALIAS_SEPARATOR.length())) :
                    join(scope, path);
        }
        int dot = path.indexOf('.');
        String base = aliasPaths.get(dot < 0 ? path : path.substring(0, dot));
        if (base != null) {
            return dot < 0 ? base : join(base, path.substring(dot + 1));
        }
        return join(scope, path);
    }

    private static String join(String scope, String path) {
        return scope.isEmpty() ? path : scope + "." + path;
    }
}
