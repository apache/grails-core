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

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.metamodel.Attribute.PersistentAttributeType;
import jakarta.persistence.metamodel.Bindable;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;

import grails.orm.HibernateCriteriaBuilder;

/**
 * Resolves string paths and aliases into JPA Expressions and Paths.
 *
 * @since 8.0
 */
public class ExpressionResolver {
    private final AliasRegistry aliasRegistry;
    private final JoinTracker joinTracker;

    public ExpressionResolver(AliasRegistry aliasRegistry, JoinTracker joinTracker) {
        this.aliasRegistry = aliasRegistry;
        this.joinTracker = joinTracker;
    }

    public Expression<?> resolve(String path) {
        if (path == null) return null;

        if (path.equals("{alias}") || path.equals("root")) {
            return joinTracker.getRoot();
        }
        if (path.startsWith("{alias}.")) {
            return getPath(joinTracker.getRoot(), path.substring(8));
        }
        
        String cleanPath = path;
        if (cleanPath.startsWith("root.")) {
            cleanPath = cleanPath.substring(5);
        }

        // A property path of this query's entity stays that path when its first name is also the alias of the root
        if (isRootAliasAndPath(cleanPath)) {
            return sharedPath("", joinTracker.getRoot(), cleanPath);
        }

        // 0. A name without a dot that the entity of this scope has as a property is that property, whatever an
        // enclosing query calls its own alias or joins by that name: the alias is reached by qualifying it, as in
        // alias.property
        Path<?> inheritedName = ownPropertyHidden(cleanPath);
        if (inheritedName != null) {
            return inheritedName;
        }

        // 1. Check for materialized aliases (Materialized Selects/Joins)
        if (aliasRegistry.hasRealized(cleanPath)) {
            return aliasRegistry.getRealized(cleanPath);
        }

        // 2. Handle defined but unrealized aliases
        if (aliasRegistry.isDefined(cleanPath)) {
            return resolveFromAlias(cleanPath, null);
        }

        // 3. Handle alias:property
        if (cleanPath.contains(HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
            String[] parts = cleanPath.split(HibernateCriteriaBuilder.ALIAS_SEPARATOR);
            Expression<?> resolved = resolveFromAlias(parts[0], parts[1]);
            if (resolved == null) {
                resolved = getPath(joinTracker.getRoot(), parts[1]);
                if (resolved != null) {
                    resolved.alias(parts[0]);
                    aliasRegistry.realize(parts[0], resolved);
                }
            }
            return resolved;
        }

        // 4. Handle alias.property
        if (cleanPath.contains(".")) {
            int dotIdx = cleanPath.indexOf(".");
            String aliasCandidate = cleanPath.substring(0, dotIdx);
            if (aliasRegistry.isDefined(aliasCandidate)) {
                return resolveFromAlias(aliasCandidate, cleanPath.substring(dotIdx + 1));
            }
        }

        // 5. Check Join Tracker (Already joined paths)
        From<?, ?> joined = joinTracker.getJoin(cleanPath);
        if (joined != null) {
            return joined;
        }

        // 6. Fallback to Root path resolution
        return sharedPath("", joinTracker.getRoot(), cleanPath);
    }

    /**
     * Whether the name is the alias this query declares for its root.
     */
    private boolean isRootAlias(String name) {
        return aliasRegistry.isOwnRealized(name) && aliasRegistry.getRealized(name) == joinTracker.getRoot();
    }

    /**
     * Whether the path starts with the alias of the root and is also a property path of the root, as
     * {@code author.name} is in a query of books whose alias is {@code author}.
     */
    private boolean isRootAliasAndPath(String path) {
        int dot = path.indexOf('.');
        return isRootAlias(dot < 0 ? path : path.substring(0, dot)) && getPath(joinTracker.getRoot(), path) != null;
    }

    /**
     * The property of the entity of this scope that an alias or join of an enclosing query would hide, or
     * {@code null} when no enclosing query has an alias or join of the name, or the entity has no such property.
     */
    private Path<?> ownPropertyHidden(String name) {
        if (name.contains(".") || aliasRegistry.isOwnDefined(name) || aliasRegistry.isOwnRealized(name) ||
                joinTracker.getOwnJoin(name) != null) {
            return null;
        }
        boolean inherited = aliasRegistry.isDefined(name) || aliasRegistry.hasRealized(name) || joinTracker.getJoin(name) != null;
        return inherited ? getPath(joinTracker.getRoot(), name) : null;
    }

    private Expression<?> resolveFromAlias(String alias, String subPath) {
        // 1. Check if already realized in THIS or PARENT registry
        Expression<?> aliased = aliasRegistry.getRealized(alias);
        if (aliased != null) {
            if (subPath == null) {
                return aliased;
            }
            if (aliased instanceof From<?, ?> from) {
                return sharedPath(aliasPath(alias), from, subPath);
            }
            // A path selected under an alias, such as groupProperty('favorite', 'favorite'), continues from that
            // path. A basic value has no properties, so a path below it names nothing, and neither does a
            // selection that is not a path.
            return aliased instanceof Path<?> path ? getPath(path, subPath) : null;
        }

        HibernateAlias def = aliasRegistry.getDefinition(alias);
        if (def == null || def.path() == null) {
            return null;
        }
        if (!def.explicit()) {
            // A path absent from this root can refer to an enclosing query's association join.
            From<?, ?> enclosing = getPath(joinTracker.getRoot(), def.path()) == null ?
                    joinTracker.getJoin(def.path()) : null;
            aliased = enclosing != null ? enclosing : resolveAssociation(def.path(), planned(def.path(), def.joinType()));
        } else {
            Path<?> path = getPath(joinTracker.getRoot(), def.path());
            boolean elementCollection = path != null && path.getModel() instanceof PluralAttribute<?, ?, ?> attribute &&
                    attribute.getPersistentAttributeType() == PersistentAttributeType.ELEMENT_COLLECTION;
            boolean sharesPath = !elementCollection && def.equals(aliasRegistry.getAssociationAlias(def.path()));
            From<?, ?> join = sharesPath ? joinTracker.getOwnJoin(def.path()) : null;
            if (join == null) {
                join = joinPath(def.path(), sharesPath ? planned(def.path(), def.joinType()) : def.joinType());
            }
            if (sharesPath) {
                joinTracker.addJoin(def.path(), join);
            }
            aliased = join;
        }
        aliasRegistry.realize(alias, aliased);
        return subPath != null ? sharedPath(aliasPath(alias), (From<?, ?>) aliased, subPath) : aliased;
    }

    /**
     * Joins the last association of a path with the given join type. A nested path such as
     * {@code owner.address} is joined one association at a time, as a JPA join takes a single attribute. The
     * associations before the last one are relative to this query's root and share the joins this query has
     * for them. A path that names an alias before {@link HibernateCriteriaBuilder#ALIAS_SEPARATOR}, such as
     * {@code o:address}, starts at the join of that alias instead of the root.
     */
    private From<?, ?> joinPath(String path, JoinType joinType) {
        int lastDot = path.lastIndexOf('.');
        if (lastDot >= 0) {
            return resolvePrefix(path.substring(0, lastDot), joinType).join(path.substring(lastDot + 1), joinType);
        }
        int separator = path.indexOf(HibernateCriteriaBuilder.ALIAS_SEPARATOR);
        if (separator >= 0) {
            From<?, ?> aliased = (From<?, ?>) resolveFromAlias(path.substring(0, separator), null);
            return aliased.join(path.substring(separator + HibernateCriteriaBuilder.ALIAS_SEPARATOR.length()), joinType);
        }
        return joinTracker.getRoot().join(path, joinType);
    }

    /**
     * Resolves the associations a nested path goes through before its last one. They keep the join type this
     * query configured for them, and otherwise take the join type of the path that goes through them.
     */
    private From<?, ?> resolvePrefix(String prefix, JoinType joinType) {
        return resolveAssociation(prefix, planned(prefix, joinType));
    }

    private JoinType planned(String path, JoinType fallback) {
        JoinType planned = joinTracker.plannedType(path);
        return planned != null ? planned : fallback;
    }

    /**
     * Resolves an association path independently of named aliases, even when an alias has the same name.
     * The join of a path is shared by everything in this query that goes through it.
     */
    From<?, ?> resolveAssociation(String path, JoinType joinType) {
        From<?, ?> join = joinTracker.getOwnJoin(path);
        if (join == null) {
            HibernateAlias associationAlias = aliasRegistry.getAssociationAlias(path);
            if (associationAlias != null) {
                join = (From<?, ?>) resolveFromAlias(associationAlias.alias(), null);
            } else {
                join = joinPath(path, joinType);
            }
            joinTracker.addJoin(path, join);
        }
        return join;
    }

    /**
     * The association path whose join an alias shares, or {@code null} when the alias has a join of its own. Only the
     * first alias of a path shares the join of the path: a later alias of the same path has an independent join, so a
     * dotted property below it continues from that join and is not routed through the join the path belongs to.
     */
    private String aliasPath(String alias) {
        if (isRootAlias(alias)) {
            return "";
        }
        HibernateAlias def = aliasRegistry.getDefinition(alias);
        if (def == null || def.path() == null || def.path().contains(HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
            return null;
        }
        return def.explicit() && !def.equals(aliasRegistry.getAssociationAlias(def.path())) ? null : def.path();
    }

    /**
     * Resolves a dotted property that starts at a join. Each association the property goes through that the
     * criteria of the query name is the join this query has for its path, shared with every alias, block and
     * property that goes through the same path, and not a join that navigating the path would create. A path no
     * criterion names, as one that only a projection or an order uses, and a path that cannot be named from the
     * root, as one that starts at a join with an alias of its own, is navigated.
     *
     * @param base the path of the join from the root of this query, empty for the root, or {@code null}
     * @param from the join the property starts at
     * @param path the dotted property relative to the join
     */
    private Path<?> sharedPath(String base, From<?, ?> from, String path) {
        if (base == null || !path.contains(".")) {
            return getPath(from, path);
        }
        try {
            String[] parts = path.split("\\.");
            Path<?> current = from;
            String currentPath = base;
            for (int i = 0; i < parts.length - 1; i++) {
                Path<?> next = current.get(parts[i]);
                currentPath = currentPath.isEmpty() ? parts[i] : currentPath + "." + parts[i];
                current = isAssociation(next) && joinTracker.plannedType(currentPath) != null ?
                        resolveAssociation(currentPath, joinTracker.plannedType(currentPath)) : next;
            }
            return current.get(parts[parts.length - 1]);
        } catch (Exception e) {
            return getPath(from, path);
        }
    }

    private static boolean isAssociation(Path<?> path) {
        Bindable<?> model = path.getModel();
        if (model instanceof PluralAttribute<?, ?, ?> plural) {
            return plural.getPersistentAttributeType() != PersistentAttributeType.ELEMENT_COLLECTION;
        }
        return model instanceof SingularAttribute<?, ?> singular &&
                (singular.getPersistentAttributeType() == PersistentAttributeType.MANY_TO_ONE ||
                        singular.getPersistentAttributeType() == PersistentAttributeType.ONE_TO_ONE);
    }

    private Path<?> getPath(Path<?> from, String path) {
        if (from == null || path == null) return null;
        try {
            if (path.contains(".")) {
                String[] parts = path.split("\\.");
                Path<?> p = from;
                for (String part : parts) {
                    p = p.get(part);
                }
                return p;
            }
            return from.get(path);
        } catch (Exception e) {
            return null;
        }
    }
}
