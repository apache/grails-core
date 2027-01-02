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
import org.grails.orm.hibernate.cfg.HibernateMappingContext;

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
    private int disjunctions;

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
                plan.configure(join(scope, path), joinType);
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
                declareBlock(path, query.associationPath, ownerJoinTypes, null, !query.getAssociationCriteria().isEmpty(),
                        false);
                scan(query.getAssociationCriteria(), path, Map.of());
            }

            @Override
            public void enter(Query.Junction junction) {
                if (alternatives(junction)) {
                    disjunctions++;
                }
            }

            @Override
            public void leave(Query.Junction junction) {
                if (alternatives(junction)) {
                    disjunctions--;
                }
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
            declareBlock(path, block.getAssociationPath(), ownerJoinTypes, block.getRequestedJoinType(),
                    !block.getCriteria().isEmpty(), block.getAlias() != null);
        }
        if (block.getAlias() != null) {
            aliasPaths.put(block.getAlias(), path);
        }
        scan(block.getCriteria(), path, requestedJoinTypes(block));
    }

    /**
     * Declares the join a block asks for: the join type configured for its path, then the one its container
     * configured for it, and otherwise an inner join. With {@code grails.gorm.leftJoinAssociationInOr}, a block that
     * is a branch of a disjunction and names no join type is a left join when it has criteria: the instances without
     * the association are then still found by the other branches. A block without criteria asks only for the join, so
     * it keeps the inner join. So does a block that names an alias, as in {@code club('c') { }}: a criterion anywhere
     * in the query can use the alias, and expects the association. A block that names a join type is not covered by the
     * setting: the join type it names is the one its query gives it, as it is without the setting.
     */
    private void declareBlock(String path, String associationPath, Map<String, JoinType> ownerJoinTypes,
                              JoinType requested, boolean restricts, boolean aliased) {
        JoinType configured = target.configured(path);
        if (configured == null) {
            configured = ownerJoinTypes.get(associationPath);
        }
        if (configured != null) {
            target.declare(path, configured);
        } else if (disjunctions == 0 || aliased || requested != null || !keepsAlternatives()) {
            target.declare(path, JoinType.INNER);
        } else if (restricts) {
            target.alternative(path);
            target.declareLeftInOr(path);
        } else {
            target.declare(path, JoinType.INNER);
        }
    }

    private boolean keepsAlternatives() {
        PersistentEntity entity = criteria.getPersistentEntity();
        return entity != null && entity.getMappingContext() instanceof HibernateMappingContext context &&
                context.isLeftJoinAssociationInOr();
    }

    /**
     * Whether the junction is an {@code or} with more than one branch. A disjunction of one branch is that branch.
     */
    private static boolean alternatives(Query.Junction junction) {
        return junction instanceof Query.Disjunction && junction.getCriteria().size() > 1;
    }

    private void mention(String property, String scope) {
        // root.name is the property name, which the plan has to see once it decides joins by the association
        String name = property.startsWith("root.") && keepsAlternatives() ? property.substring("root.".length()) : property;
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return;
        }
        String holder = name.substring(0, dot);
        if (!aliasPaths.containsKey(holder)) {
            String path = absolutePath(holder, scope);
            if (disjunctions > 0 && keepsAlternatives() && !startsAtAlias(holder)) {
                declareInOr(path, scope);
            } else if (name.length() < property.length()) {
                // a root. property outside an or is joined as it is without the setting, which leaves a test of the
                // identifier on the foreign key; it only requires the association that a block in an or left-joins
                require(path, scope);
            } else {
                target.mention(path);
                require(path, scope);
            }
        }
    }

    /**
     * Declares the joins of a dotted property of a criterion in an {@code or} as the joins of a block in it: left joins,
     * so that the other branches find the instances without them, while the criterion itself requires them. A path the
     * caller configured keeps its join type, and an embedded value is not joined.
     */
    private void declareInOr(String path, String scope) {
        String declared = path;
        while (declared.length() > scope.length()) {
            if (target.configured(declared) == null && isAssociation(declared)) {
                target.alternative(declared);
                target.declareLeftInOr(declared);
            } else {
                target.mention(declared);
            }
            int dot = declared.lastIndexOf('.');
            if (dot < 0) {
                return;
            }
            declared = declared.substring(0, dot);
        }
    }

    /**
     * Whether every part of a path from the root of the query is an association to an entity that is not embedded.
     */
    private boolean isAssociation(String path) {
        PersistentEntity owner = criteria.getPersistentEntity();
        for (String name : path.split("\\.")) {
            if (!(owner.getPropertyByName(name) instanceof Association<?> association) ||
                    association instanceof Embedded || association.getAssociatedEntity() == null) {
                return false;
            }
            owner = association.getAssociatedEntity();
        }
        return true;
    }

    private boolean startsAtAlias(String path) {
        int dot = path.indexOf('.');
        return path.contains(HibernateCriteriaBuilder.ALIAS_SEPARATOR) ||
                aliasPaths.containsKey(dot < 0 ? path : path.substring(0, dot));
    }

    /**
     * Records that a criterion in the scope requires the association of the path and of each path that leads to it
     * from the scope. The scope's own path is not one of them: a criterion inside a block does not require the block.
     */
    private void require(String path, String scope) {
        String required = path;
        while (required.length() > scope.length()) {
            target.require(required);
            int dot = required.lastIndexOf('.');
            if (dot < 0) {
                return;
            }
            required = required.substring(0, dot);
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
