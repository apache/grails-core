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
package org.grails.orm.hibernate.query

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import jakarta.persistence.criteria.Expression
import jakarta.persistence.criteria.From
import jakarta.persistence.criteria.Join
import jakarta.persistence.criteria.JoinType
import jakarta.persistence.criteria.ParameterExpression
import jakarta.persistence.criteria.Path
import jakarta.persistence.metamodel.Attribute

/**
 * Orchestrator for JPA query translation state (Aliases, Joins, Expressions).
 *
 * {@link ExpressionResolver} receives the shared {@link AliasRegistry} and {@link JoinTracker}
 * so aliases and joins remain scoped to the current root or subquery context.
 *
 * @since 8.0
 */
@CompileStatic
class JpaQueryContext implements Cloneable, QueryPathContext {

    private final AliasRegistry aliasRegistry
    private final JoinTracker joinTracker
    private final ExpressionResolver resolver
    private final Map<ParameterExpression<?>, Object> parameterValues = new LinkedHashMap<>()
    private final Map<String, Expression<?>> selectionAliases = new HashMap<>()
    private JpaQueryContext parent

    JpaQueryContext() {
        this((JpaQueryContext) null, (List<HibernateAlias>) null, (From<?, ?>) null)
    }

    JpaQueryContext(From<?, ?> root) {
        this((JpaQueryContext) null, (List<HibernateAlias>) null, root)
    }

    JpaQueryContext(List<HibernateAlias> aliases, From<?, ?> root) {
        this((JpaQueryContext) null, aliases, root)
    }

    JpaQueryContext(JpaQueryContext parent, From<?, ?> root) {
        this(parent, (List<HibernateAlias>) null, root)
    }

    static JpaQueryContext forRoot(From<?, ?> root) {
        return new JpaQueryContext((JpaQueryContext) null, (List<HibernateAlias>) null, root)
    }

    static JpaQueryContext forRoot(List<HibernateAlias> aliases, From<?, ?> root) {
        return new JpaQueryContext((JpaQueryContext) null, aliases, root)
    }

    static JpaQueryContext forSubquery(JpaQueryContext parent, From<?, ?> root) {
        return new JpaQueryContext(parent, (List<HibernateAlias>) null, root)
    }

    static JpaQueryContext forSubquery(JpaQueryContext parent, List<HibernateAlias> aliases, From<?, ?> root) {
        return new JpaQueryContext(parent, aliases, root)
    }

    /**
     * Creates the context of an association block, which shares the joins of the context that contains it.
     *
     * @param parent the context of the query or block that contains the block
     * @param aliases the aliases the block declares, or {@code null}
     * @param root the join of the block's association
     * @param blockPath the association path of the block, relative to the container
     */
    static JpaQueryContext forBlock(JpaQueryContext parent, List<HibernateAlias> aliases, From<?, ?> root,
                                    String blockPath) {
        return new JpaQueryContext(parent, aliases, root, blockPath)
    }

    /**
     * Internal constructor for subqueries and base initialization.
     */
    JpaQueryContext(JpaQueryContext parent, List<HibernateAlias> aliases, From<?, ?> root) {
        this(parent, aliases, root, (String) null)
    }

    private JpaQueryContext(JpaQueryContext parent, List<HibernateAlias> aliases, From<?, ?> root, String blockPath) {
        this.parent = parent
        this.joinTracker = blockPath != null ? JoinTracker.forBlock(parent.joinTracker, root, blockPath) :
                new JoinTracker(parent != null ? parent.joinTracker : null, root)
        this.aliasRegistry = new AliasRegistry(parent != null ? parent.aliasRegistry : null)
        this.resolver = new ExpressionResolver(aliasRegistry, joinTracker)
        if (aliases != null) {
            for (HibernateAlias alias : aliases) {
                aliasRegistry.define(alias.alias(), alias)
            }
        }
        if (root != null) {
            this.joinTracker.addJoin('root', root)
        }
    }

    protected JoinTracker getJoinTracker() {
        return joinTracker
    }

    protected AliasRegistry getAliasRegistry() {
        return aliasRegistry
    }

    @PackageScope
    void setJoinPlan(JoinPlan joinPlan) {
        joinTracker.setPlan(joinPlan)
    }

    /**
     * The join of an association path relative to this scope. It is the join every alias, block and property
     * that goes through the path of the query shares, with the join type the criteria decided for the path.
     */
    @PackageScope
    From<?, ?> resolveAssociation(String path) {
        HibernateAlias definition = aliasRegistry.getDefinition(path)
        JoinType planned = joinTracker.plannedType(path)
        JoinType joinType = planned != null ? planned :
                definition != null && !definition.explicit() ? definition.joinType() : JoinType.INNER
        return resolver.resolveAssociation(path, joinType)
    }

    void setRoot(From<?, ?> root) {
        this.joinTracker.setRoot(root)
        this.joinTracker.addJoin('root', root)
    }

    void setParent(JpaQueryContext parent) {
        this.parent = parent
    }

    @Override
    From<?, ?> getRoot() {
        return joinTracker.root
    }

    void addFrom(String path, From<?, ?> from) {
        joinTracker.addJoin(path, from)
    }

    From<?, ?> getFrom(String path) {
        return joinTracker.getJoin(path)
    }

    void registerAlias(String alias, Expression<?> expression) {
        aliasRegistry.realize(alias, expression)
    }

    void registerAlias(String alias, HibernateAlias definition) {
        aliasRegistry.define(alias, definition)
    }

    /**
     * Records a selection of the query under its alias, by which an order of the query refers to it. Unlike
     * {@link #registerAlias(String, Expression)}, the alias does not resolve a property path, in this context or a
     * nested one, so a restriction on a property with the same name still restricts the property.
     *
     * @param alias the alias of the selection
     * @param selection the selection
     */
    void registerSelectionAlias(String alias, Expression<?> selection) {
        selectionAliases.put(alias, selection)
    }

    /**
     * Returns the selection recorded under an alias by {@link #registerSelectionAlias(String, Expression)}. Unlike
     * {@link #getFullyQualifiedExpression(String)}, which resolves a property first, this asks for the alias alone.
     *
     * @param alias the alias of the selection
     * @return the selection, or {@code null} if no selection of this query has the alias
     */
    @Override
    Expression<?> getSelectionAlias(String alias) {
        return selectionAliases.get(alias)
    }

    void registerAliasFromPath(String path) {
        if (path != null && path.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
            String alias = path.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[0]
            if (!aliasRegistry.isDefined(alias) && !aliasRegistry.hasRealized(alias)) {
                aliasRegistry.define(alias, null) // Mark as known
            }
        }
    }

    boolean hasAlias(String alias) {
        return aliasRegistry.isDefined(alias) || aliasRegistry.hasRealized(alias) || (parent != null && parent.hasAlias(alias))
    }

    Expression<?> getAliasedExpression(String alias) {
        Expression<?> expr = aliasRegistry.getRealized(alias)
        if (expr == null && parent != null) {
            return parent.getAliasedExpression(alias)
        }
        return expr
    }

    @Override
    Expression<?> getFullyQualifiedExpression(String path) {
        if (parent != null) {
            if ('{alias}' == path) {
                return parent.root
            }
            if (path != null && path.startsWith('{alias}.')) {
                return parent.getFullyQualifiedExpression("root.${path.substring(8)}".toString())
            }
        }
        return resolver.resolve(path)
    }

    /**
     * Returns the expression that an order of this query sorts by. Unlike
     * {@link #getFullyQualifiedExpression(String)}, each association on the path is joined explicitly: see
     * {@link ExpressionResolver}.
     *
     * @param path the property path of the order
     * @param endsWithForeignKey whether the last two attributes of the path are an association and its
     *     identifier, with the foreign key on the side of the path, which is read without a join
     * @param joinCollections whether a collection that only the sort uses is joined, as a count needs it
     * @return the expression to sort by
     */
    @PackageScope
    Expression<?> getSortExpression(String path, boolean endsWithForeignKey, boolean joinCollections) {
        if (parent != null && path != null && path.startsWith('{alias}')) {
            return getFullyQualifiedExpression(path)
        }
        return resolver.resolveSort(path, endsWithForeignKey, joinCollections)
    }

    /**
     * Whether an expression is read from the table of the root of this query: a property of the root, of one of
     * its embedded components, or one of its foreign keys. Anything that is read through a join is not.
     *
     * @param expression the expression
     * @return whether the expression is a column of the root
     */
    @PackageScope
    boolean isColumnOfRoot(Expression<?> expression) {
        if (!(expression instanceof Path)) {
            return false
        }
        Path<?> parentPath = ((Path<?>) expression).getParentPath()
        while (parentPath != null && !parentPath.is(getRoot())) {
            // the path of a collection is joined when it is read, although it is no join of the query
            Object model = parentPath.getModel()
            if (parentPath instanceof Join || model instanceof Attribute && ((Attribute<?, ?>) model).isCollection()) {
                return false
            }
            parentPath = parentPath.getParentPath()
        }
        return parentPath != null
    }

    @Override
    Path<?> getFullyQualifiedPath(String path) {
        if (parent != null) {
            if ('{alias}' == path) {
                return parent.root
            }
            if (path != null && path.startsWith('{alias}.')) {
                return parent.getFullyQualifiedPath("root.${path.substring(8)}".toString())
            }
        }
        Expression<?> resolved = resolver.resolve(path)
        return (resolved instanceof Path) ? (Path) resolved : null
    }

    /**
     * Records the value of a criteria parameter, to be bound once the query is created. A subquery context
     * records it in the context of the query that contains the subquery.
     *
     * @param parameter the parameter used in the criteria query
     * @param value the value to bind to the parameter
     */
    void bindParameter(ParameterExpression<?> parameter, Object value) {
        if (parent != null) {
            parent.bindParameter(parameter, value)
        } else {
            parameterValues.put(parameter, value)
        }
    }

    /**
     * Returns the values of the criteria parameters recorded for the query, in the order they were recorded.
     *
     * @return the value of each parameter
     */
    Map<ParameterExpression<?>, Object> getParameterValues() {
        return parent != null ? parent.getParameterValues() : Collections.unmodifiableMap(parameterValues)
    }

    @Override
    JpaQueryContext clone() {
        try {
            return (JpaQueryContext) super.clone()
        } catch (CloneNotSupportedException e) {
            throw new AssertionError()
        }
    }

}
