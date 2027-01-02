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

import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.Attribute.PersistentAttributeType;
import jakarta.persistence.metamodel.Bindable;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;

import org.hibernate.query.sqm.tree.from.SqmAttributeJoin;
import org.hibernate.query.sqm.tree.from.SqmFrom;
import org.hibernate.query.sqm.tree.from.SqmJoin;

import grails.orm.HibernateCriteriaBuilder;

/**
 * Resolves string paths and aliases into JPA Expressions and Paths.
 *
 * @since 8.0
 */
public class ExpressionResolver {
    private final AliasRegistry aliasRegistry;
    private final JoinTracker joinTracker;
    // whether an association that only a sort uses is joined with a left join: the leftJoinAssociationSort setting
    private boolean leftJoinSort;

    // the joins that a count made for collections that only a sort uses, which the list reads through their path
    private final Set<From<?, ?>> sortCollectionJoins = Collections.newSetFromMap(new IdentityHashMap<>());

    public ExpressionResolver(AliasRegistry aliasRegistry, JoinTracker joinTracker) {
        this.aliasRegistry = aliasRegistry;
        this.joinTracker = joinTracker;
    }

    /**
     * @param leftJoinSort whether an association that is joined only for a sort is joined with a left join, which
     *     keeps the rows where the association is {@code null}, and not with an inner join
     */
    void setLeftJoinSort(boolean leftJoinSort) {
        this.leftJoinSort = leftJoinSort;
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
     * The property path of the entity of this scope that an alias or join of an enclosing query would hide, or
     * {@code null} when no enclosing query has an alias or join of the first name of the path, or the entity has no
     * such path.
     */
    private Path<?> ownPropertyHidden(String path) {
        int dot = path.indexOf('.');
        String name = dot < 0 ? path : path.substring(0, dot);
        if (aliasRegistry.isOwnDefined(name) || aliasRegistry.isOwnRealized(name) || joinTracker.getOwnJoin(name) != null) {
            return null;
        }
        // a name with a dot gives way only to the alias of an enclosing query itself: an alias or join that the
        // query declares for an association is known to its association blocks
        boolean inherited = dot < 0 ?
                aliasRegistry.isDefined(name) || aliasRegistry.hasRealized(name) || joinTracker.getJoin(name) != null :
                aliasRegistry.hasRealized(name) && aliasRegistry.getRealized(name) instanceof Root<?>;
        return inherited ? getPath(joinTracker.getRoot(), path) : null;
    }

    /**
     * Resolves the property that an order sorts by. A path that crosses associations is not resolved as a plain
     * path, because Hibernate joins such a path with an implicit inner join, which leaves out the rows where an
     * association is {@code null}. Each association on the path is joined explicitly instead: a join that the
     * query already has for the association is reused, and any other is joined for the sort, unless a join type
     * was requested for the association: with a left join when the {@code grails.gorm.leftJoinAssociationSort}
     * setting is enabled, and with an inner join otherwise.
     * <p>
     * A path that ends with a foreign key, the identifier of an association whose key is a column of the table
     * before it, needs no join for that association: Hibernate reads the column, which keeps the rows where the
     * association is {@code null} as it is. The JPA metamodel does not tell which side of an association has the
     * key, so the caller says whether the path ends with one.
     * <p>
     * A collection that only the sort uses is read through its path, as with Hibernate 5, also with the setting:
     * Hibernate joins the path with an inner join and returns a row for each element, and it joins the rest of the
     * path, read through the elements, with inner joins as well. A count selects no instance and orders nothing, so
     * the path would not join the collection at all; it asks for the join, to count those rows, and joins the
     * associations after the collection with an inner join, as the path does. A path through an embedded component
     * is read as it is.
     *
     * @param path the property path of the order
     * @param endsWithForeignKey whether the last two attributes of the path are an association and its
     *     identifier, with the foreign key on the side of the path
     * @param joinCollections whether a collection that only the sort uses is joined, with an inner join
     * @return the expression to sort by, or {@code null} if the path cannot be resolved
     */
    Expression<?> resolveSort(String path, boolean endsWithForeignKey, boolean joinCollections) {
        String cleanPath = path != null && path.startsWith("root.") ? path.substring(5) : path;
        if (cleanPath == null || cleanPath.indexOf('.') < 0 || cleanPath.startsWith("{alias}") ||
                cleanPath.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR) ||
                aliasRegistry.isDefined(cleanPath)) {
            return resolve(path);
        }

        String[] tokens = cleanPath.split("\\.");
        From<?, ?> from = joinTracker.getRoot();
        // the path of the association from the root, by which a join type is requested for it
        String associationPath = "";
        int first = 0;
        HibernateAlias definition = aliasRegistry.getDefinition(tokens[0]);
        // a path of the queried class stays that path when its first name is also the alias of the root, as in resolve
        if (!isRootAliasAndPath(cleanPath) && ownPropertyHidden(cleanPath) == null &&
                (definition != null && definition.explicit() || definition == null && aliasRegistry.hasRealized(tokens[0]))) {
            if (!(resolveFromAlias(tokens[0], null) instanceof From<?, ?> aliased)) {
                return resolve(path);
            }
            from = aliased;
            // only the alias that shares the join of its path takes the join types requested for that path
            associationPath = aliasPath(tokens[0]);
            first = 1;
        }

        // whether the count has joined a collection that the list reads through its path, after which it joins
        // with inner joins, as Hibernate joins the rest of that path
        boolean afterCollection = false;
        for (int i = first; i < tokens.length - 1; i++) {
            if (associationPath != null) {
                associationPath = associationPath.isEmpty() ? tokens[i] : associationPath + '.' + tokens[i];
            }
            Path<?> attribute = getPath(from, tokens[i]);
            if (attribute == null || !(attribute.getModel() instanceof Attribute<?, ?> model) || !model.isAssociation()) {
                // the rest of the path is a component path or a property, which resolves as it is
                return getPath(from, String.join(".", Arrays.copyOfRange(tokens, i, tokens.length)));
            }
            // the joins after such a collection are made by the sort, as the path of the list reads them, and an
            // earlier order of the count that made one already is reused
            From<?, ?> join = afterCollection ? existingJoin(from, tokens[i]) : queryJoin(from, tokens[i], associationPath);
            // an earlier order of the count joined the collection as the list reads it, so the rest of the path
            // is joined as after that collection too
            afterCollection |= join != null && sortCollectionJoins.contains(join);
            if (join == null) {
                if (i == tokens.length - 2 && endsWithForeignKey ||
                        model.isCollection() && !joinCollections) {
                    // a foreign key, or the elements of a collection, read through the path
                    return getPath(from, String.join(".", Arrays.copyOfRange(tokens, i, tokens.length)));
                }
                if (model.isCollection()) {
                    // a sort by a collection leaves out the instances whose collection is empty, as with Hibernate 5
                    join = from.join(tokens[i], JoinType.INNER);
                    sortCollectionJoins.add(join);
                    afterCollection = true;
                } else {
                    // with the setting, a left join keeps the instances whose association is null
                    join = from.join(tokens[i], leftJoinSort && !afterCollection ? JoinType.LEFT : JoinType.INNER);
                }
            }
            from = join;
        }
        return getPath(from, tokens[tokens.length - 1]);
    }

    /**
     * Returns the join that the query has or requests for an association that an order sorts through, or
     * {@code null} if it has none: a join that the query already has for the association, or a join of the type
     * that the query requests for its path.
     */
    private From<?, ?> queryJoin(From<?, ?> from, String attributeName, String associationPath) {
        Join<?, ?> existing = existingJoin(from, attributeName);
        if (existing != null) {
            return existing;
        }
        // The tracker qualifies a block-relative path against the plan of the whole query. A request for
        // team.club belongs to club inside the team block, not to an inherited alias merely named club.
        JoinType planned = associationPath != null ? joinTracker.plannedType(associationPath) : null;
        if (planned != null) {
            return from.join(attributeName, planned);
        }
        HibernateAlias requested = associationPath != null && aliasRegistry.isOwnDefined(associationPath) ?
                aliasRegistry.getDefinition(associationPath) : null;
        if (requested != null && !requested.explicit()) {
            return from.join(attributeName, requested.joinType());
        }
        return null;
    }

    /**
     * Returns the join that a source already has for an attribute, or {@code null} if it has none. Hibernate keeps
     * the joins of a source in the order in which they were made, while {@link From#getJoins()} returns them as a
     * set, which has no order, so the first join of the attribute is read from the SQM joins.
     * <p>
     * A fetch of the association is a join as well. It is only used when the query has no other join of the
     * association, since the criteria of the query apply to the other join.
     */
    private static Join<?, ?> existingJoin(From<?, ?> from, String attributeName) {
        Join<?, ?> fetch = null;
        for (SqmJoin<?, ?> join : ((SqmFrom<?, ?>) from).getSqmJoins()) {
            if (join instanceof SqmAttributeJoin<?, ?> attributeJoin &&
                    attributeName.equals(attributeJoin.getAttribute().getName())) {
                if (!attributeJoin.isFetched()) {
                    return attributeJoin;
                }
                if (fetch == null) {
                    fetch = attributeJoin;
                }
            }
        }
        return fetch;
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
