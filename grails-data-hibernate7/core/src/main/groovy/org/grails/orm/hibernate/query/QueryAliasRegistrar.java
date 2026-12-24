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

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;

import grails.gorm.DetachedCriteria;
import grails.orm.HibernateCriteriaBuilder;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.query.Query;

/**
 * Works out which aliases a criteria query declares and registers them in the {@link JpaQueryContext} the query
 * is built against. The join type of each association path is decided separately, for the whole query, by
 * {@link JoinPlanner}.
 *
 * <p>An alias comes from three places: one created explicitly with {@code createAlias}, an association
 * criterion that names an alias, and a dotted property name whose first segment is an implicit alias. A join
 * type configured on the {@link DetachedCriteria} is applied to the alias of the same path. An association
 * block without an alias is registered as an implicit alias of its path, so that its join keeps its join type
 * when an alias on a nested path goes through the same association.</p>
 *
 * @since 8.0.1
 */
final class QueryAliasRegistrar {

    private final DetachedCriteria<?> detachedCriteria;
    private final HibernateQuery hibernateQuery;
    private final PersistentEntity persistentEntity;

    /**
     * @param detachedCriteria the criteria whose aliases and join types are registered
     * @param hibernateQuery the query that holds aliases created through {@code createAlias}, or {@code null}
     */
    QueryAliasRegistrar(DetachedCriteria<?> detachedCriteria, HibernateQuery hibernateQuery) {
        this.detachedCriteria = detachedCriteria;
        this.hibernateQuery = hibernateQuery;
        this.persistentEntity = detachedCriteria instanceof DetachedAssociationCriteria<?> associationCriteria ?
                associationCriteria.getAssociation().getAssociatedEntity() :
                detachedCriteria.getPersistentEntity();
    }

    /**
     * Creates the context a query or subquery is built against, registers every alias the criteria declare,
     * and materializes explicitly requested entity association joins even when no expression references their aliases.
     *
     * @param parent the context of the enclosing query, or {@code null} for a top level query
     * @param root the root of the query
     * @return the context, with its aliases registered and explicit entity association joins materialized
     */
    JpaQueryContext createContext(JpaQueryContext parent, From<?, ?> root) {
        return createContext(parent, root, null);
    }

    /**
     * Creates the context of an association block, which knows its path in the enclosing query before its aliases
     * are materialized, so that an alias of the block for an association the enclosing query already joins uses
     * that join.
     *
     * @param parent the context of the enclosing query
     * @param root the join of the block's association
     * @param blockPath the association path of the block, relative to the enclosing context, or {@code null}
     * @return the context, with its aliases registered and explicit entity association joins materialized
     */
    JpaQueryContext createContext(JpaQueryContext parent, From<?, ?> root, String blockPath) {
        List<HibernateAlias> aliases = explicitAliases();
        JpaQueryContext context = blockPath != null ? JpaQueryContext.forBlock(parent, aliases, root, blockPath) :
                JpaQueryContext.forSubquery(parent, aliases, root);
        if (blockPath == null) {
            context.setJoinPlan(JoinPlanner.plan(detachedCriteria, hibernateQuery));
        }
        registerDetachedJoins(context);
        discover(detachedCriteria.getCriteria(), context);
        for (HibernateAlias alias : aliases) {
            if (!(persistentEntity.getPropertyByName(alias.path()) instanceof Basic)) {
                context.getFullyQualifiedExpression(alias.alias());
            }
        }
        return context;
    }

    /**
     * @return the aliases created explicitly: those held by the query, then those among the criteria
     */
    List<HibernateAlias> explicitAliases() {
        List<HibernateAlias> aliases = new ArrayList<>();
        if (hibernateQuery != null) {
            aliases.addAll(hibernateQuery.getAliases());
        }
        for (Query.Criterion criterion : detachedCriteria.getCriteria()) {
            if (criterion instanceof HibernateAlias alias) {
                aliases.add(alias);
            }
        }
        return aliases;
    }

    /**
     * Registers an alias for each path that has a join type configured on the criteria, keeping that join type.
     *
     * @param context the context to register the aliases in
     */
    void registerDetachedJoins(JpaQueryContext context) {
        detachedCriteria.getJoinTypes().forEach((path, joinType) -> {
            // a join type requested for a property that is not an association has nothing to join
            if (isAssociationPath(path)) {
                registerImplicit(context, path, joinType);
            }
        });
    }

    /**
     * Registers the aliases declared by the given criteria, descending into junctions but leaving
     * association-local aliases for the association's own context.
     * Local aliases are left alone. An inherited implicit path is declared against this query's root,
     * while an explicitly named outer alias remains available for correlation.
     *
     * @param criteria the criteria to inspect, may be {@code null}
     * @param context the context to register the aliases in
     */
    void discover(List<Query.Criterion> criteria, JpaQueryContext context) {
        CriteriaVisitor.walk(criteria, new CriteriaVisitor() {
            @Override
            public void alias(HibernateAlias alias) {
                if (!context.hasAlias(alias.alias())) {
                    context.registerAlias(alias.alias(), alias);
                }
            }

            @Override
            public void block(DetachedAssociationCriteria<?> block) {
                String associationPath = block.getAssociationPath();
                if (block.getAlias() != null) {
                    if (context.getAliasRegistry().isOwnDefined(block.getAlias())) {
                        // An alias the query already declares keeps its own join type: a path has one join type
                        // in the criteria, so a second alias of the same path would otherwise take the last one.
                        return;
                    }
                    JoinType joinType = detachedCriteria.getJoinTypes().getOrDefault(associationPath, JoinType.INNER);
                    // a path that starts with a later alias of an association continues from that alias, which is the
                    // join it started from; the criteria builder writes such a path as alias:rest
                    String fromAlias = block.getPathFromAlias();
                    String aliasPath = fromAlias == null ? associationPath :
                            fromAlias.replaceFirst("\\.", HibernateCriteriaBuilder.ALIAS_SEPARATOR);
                    context.registerAlias(block.getAlias(), new HibernateAlias(aliasPath, block.getAlias(), joinType));
                }
                else if (!(block.getAssociation() instanceof Embedded)) {
                    // The block joins its association with an inner join, whichever part of the query
                    // joins the association first. A configured join type is already registered.
                    registerImplicit(context, associationPath, JoinType.INNER);
                }
            }

            @Override
            public void property(String property) {
                discoverProperty(property, context);
            }
        });
    }

    /**
     * Whether a path that a join type is requested for names associations, and not a property or a path through an
     * embedded component, which have nothing to join.
     */
    private boolean isAssociationPath(String path) {
        if (path.contains(HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
            return true;
        }
        // the block of an embedded component has the entity of the component, while its criteria have none
        PersistentEntity current = detachedCriteria instanceof DetachedAssociationCriteria<?> block ?
                block.getAssociation().getAssociatedEntity() : detachedCriteria.getPersistentEntity();
        for (String token : path.split("\\.")) {
            if (current == null) {
                // the rest of the path cannot be checked against the model, so it is left to the query
                return true;
            }
            // a join type requested through an embedded component is left alone, as with Hibernate 5
            if (!(current.getPropertyByName(token) instanceof Association<?> association) || association instanceof Embedded) {
                return false;
            }
            current = association.getAssociatedEntity();
        }
        return true;
    }

    /**
     * Registers an implicit alias, named after the path it joins, unless this query declares an alias of that name
     * or an enclosing query has an explicit one: an implicit alias never hides an explicit alias that is visible
     * from the scope it is registered in, so a reference to the name still reaches the alias the user declared.
     *
     * @param context the context to register the alias in
     * @param path the association path the alias joins, which is also its name
     * @param joinType the join type of the alias
     */
    private void registerImplicit(JpaQueryContext context, String path, JoinType joinType) {
        AliasRegistry registry = context.getAliasRegistry();
        HibernateAlias visible = registry.getDefinition(path);
        if (registry.isOwnDefined(path) || visible != null && visible.explicit()) {
            return;
        }
        context.registerAlias(path, new HibernateAlias(path, path, joinType, false));
    }

    private void discoverProperty(String propertyName, JpaQueryContext context) {
        if (propertyName.contains(".")) {
            String alias = propertyName.substring(0, propertyName.indexOf('.'));
            AliasRegistry registry = context.getAliasRegistry();
            HibernateAlias inherited = registry.getDefinition(alias);
            boolean inheritedPath = !registry.isOwnDefined(alias) && inherited != null && !inherited.explicit();
            if ((!context.hasAlias(alias) || inheritedPath) &&
                    (persistentEntity.getPropertyByName(alias) instanceof Association ||
                            context.getFrom(alias) != null)) {
                context.registerAlias(alias, new HibernateAlias(alias, alias, JoinType.INNER, false));
            }
        }
    }
}
