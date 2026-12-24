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
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaSubQuery;

import org.springframework.core.convert.ConversionService;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.query.Projections;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.QueryableCriteria;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernatePersistentProperty;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.HibernateToManyProperty;

/**
 * A class that generates predicates for a given list of criteria.
 *
 * @since 8.0
 */
public class PredicateGenerator {

    /**
     * Extension point for user-defined criterion handlers. Register a handler for a custom
     * {@link Query.Criterion} subclass to have it converted to a JPA {@link Predicate} during
     * query execution. Registered handlers are checked first, before any built-in criterion
     * handling, so a handler can also override built-in behavior.
     *
     * <p>Example registration (e.g., in {@code BootStrap.groovy}):
     * <pre>
     *     PredicateGenerator.registerCriterionHandler(MyCustomCriterion) { query, root, cb, criterion -&gt;
     *         def c = criterion as MyCustomCriterion
     *         cb.like(cb.cast(root.get(c.property), String), c.value)
     *     }
     * </pre>
     *
     * @param <C> the specific criterion type
     */
    @FunctionalInterface
    public interface CriterionHandler {

        Predicate handle(
            AbstractQuery<?> criteriaQuery,
            From<?, ?> root,
            HibernateCriteriaBuilder criteriaBuilder,
            Query.Criterion criterion
        );
    }

    /**
     * SPI for contributing a {@link CriterionHandler} via {@link ServiceLoader}.
     *
     * <p>Create an implementation and register it in
     * {@code META-INF/services/org.grails.orm.hibernate.query.PredicateGenerator$CriterionHandlerProvider}
     * so that it is discovered automatically on first query execution — no BootStrap registration needed.
     *
     * <pre>
     *     // Example implementation (Groovy)
     *     class MyHandlerProvider implements PredicateGenerator.CriterionHandlerProvider {
     *         Class&lt;? extends Query.Criterion&gt; criterionType() { MyCriterion }
     *         PredicateGenerator.CriterionHandler criterionHandler() {
     *             { query, root, cb, criterion -&gt; ... } as PredicateGenerator.CriterionHandler
     *         }
     *     }
     * </pre>
     */
    public interface CriterionHandlerProvider {

        Class<? extends Query.Criterion> criterionType();

        CriterionHandler criterionHandler();
    }

    public static final Map<Class<? extends Query.Criterion>, CriterionHandler> CUSTOM_HANDLERS =
        new ConcurrentHashMap<>();

    private static final AtomicBoolean SERVICE_LOADERS_INITIALIZED = new AtomicBoolean(false);

    private static void loadServiceProviders() {
        if (SERVICE_LOADERS_INITIALIZED.compareAndSet(false, true)) {
            ServiceLoader.load(CriterionHandlerProvider.class,
                    Thread.currentThread().getContextClassLoader())
                .forEach(p -> CUSTOM_HANDLERS.putIfAbsent(p.criterionType(), p.criterionHandler()));
        }
    }

    /**
     * Registers a {@link CriterionHandler} for the given criterion type. The handler is called
     * before any built-in criterion logic when a criterion of exactly that type is encountered.
     * Programmatic registration takes precedence over {@link ServiceLoader}-discovered handlers.
     *
     * @param type    the exact criterion class to handle
     * @param handler the handler that converts the criterion to a JPA {@link Predicate}
     */
    public static void registerCriterionHandler(Class<? extends Query.Criterion> type, CriterionHandler handler) {
        CUSTOM_HANDLERS.put(type, handler);
    }

    /**
     * Removes all registered custom criterion handlers and resets the ServiceLoader flag.
     * Useful for test cleanup.
     */
    public static void clearCustomCriterionHandlers() {
        CUSTOM_HANDLERS.clear();
        SERVICE_LOADERS_INITIALIZED.set(false);
    }

    private final HibernateCriteriaBuilder criteriaBuilder;
    private final ConversionService conversionService;
    /** How many {@code or} junctions with more than one branch the criteria being generated are in. */
    private int alternativesDepth;
    /**
     * What the {@code not} being generated requires outside itself, or {@code null} when there is none inside the
     * nearest {@code or}.
     */
    private List<Predicate> negationRequirements;

    public PredicateGenerator(HibernateCriteriaBuilder criteriaBuilder, ConversionService conversionService) {
        this.criteriaBuilder = criteriaBuilder;
        this.conversionService = conversionService;
    }

    private boolean comparedAsStatement;

    /**
     * Sets whether the criteria compare as the statement of an update or a delete does, also in their subqueries: a
     * property that is not equal to a value does not match a null, a comparison with {@code null}, such as a property
     * that is equal, not equal, greater or less than {@code null}, and a {@code null} in a list of values match
     * nothing, also where the criteria negate them, and a subquery without a projection selects its instances. In
     * a query that lists instances, a property that is not equal to a value also matches when it is null, a property
     * that is equal, greater or less than {@code null} is rejected, and a subquery without a projection selects the
     * property that it is compared with.
     */
    void setComparedAsStatement(boolean comparedAsStatement) {
        this.comparedAsStatement = comparedAsStatement;
    }

    /**
     * Creates the query of a subquery, which compares as the query that it belongs to does.
     */
    private JpaCriteriaQueryCreator<?> subqueryCreator(Query.ProjectionList projections, QueryableCriteria<?> subquery) {
        var creator = new JpaCriteriaQueryCreator<>(projections, criteriaBuilder,
                (GrailsHibernatePersistentEntity) subquery.getPersistentEntity(), (DetachedCriteria<?>) subquery, conversionService);
        creator.setComparedAsStatement(comparedAsStatement);
        return creator;
    }

    /**
     * Selects the instances of a subquery that has no projection, as the statement of an update or a delete does.
     */
    @SuppressWarnings("unchecked")
    private static void selectInstances(Subquery<?> subquery) {
        Root<?> root = subquery.getRoots().iterator().next();
        ((Subquery<Object>) subquery).select((Expression<Object>) (Expression<?>) root);
    }

    public Predicate[] getPredicates(
        AbstractQuery<?> criteriaQuery,
        From<?, ?> root,
        List<? extends Query.QueryElement> criteria,
        JpaQueryContext fromsByProvider,
        GrailsHibernatePersistentEntity entity) {
        return criteria.stream()
            .map(c -> handleCriterion(criteriaQuery, root, fromsByProvider, entity, c))
            .filter(Objects::nonNull)
            .toList()
            .toArray(new Predicate[0]);
    }

    private boolean isCollectionPath(Expression<?> expression) {
        if (expression instanceof jakarta.persistence.criteria.Path<?> path) {
            return Collection.class.isAssignableFrom(path.getJavaType());
        }
        return false;
    }

    public Predicate handleCriterion(
        AbstractQuery<?> criteriaQuery,
        From<?, ?> root,
        JpaQueryContext fromsByProvider,
        GrailsHibernatePersistentEntity entity,
        Query.QueryElement criterion) {

        loadServiceProviders();

        if (criterion instanceof Query.Criterion c) {
            CriterionHandler customHandler = CUSTOM_HANDLERS.get(c.getClass());
            if (customHandler != null) {
                return customHandler.handle(criteriaQuery, root, criteriaBuilder, c);
            }
        }

        if (criterion instanceof SqlRestriction sqlRestriction) {
            return handleSqlRestriction(root, fromsByProvider, entity, sqlRestriction);
        } else if (criterion instanceof Query.Junction junction) {
            return handleJunction(criteriaQuery, root, fromsByProvider, entity, junction);
        } else if (criterion instanceof Query.DistinctProjection) {
            return criteriaBuilder.conjunction();
        } else if (criterion instanceof DetachedAssociationCriteria<?> c) {
            return handleAssociationCriteria(criteriaQuery, fromsByProvider, c);
        } else if (criterion instanceof HibernateAssociationQuery haq) {
            return handleHibernateAssociationQuery(criteriaQuery, fromsByProvider, haq);
        } else if (criterion instanceof Query.IdEquals idEquals) {
            String propertyName = entity.getIdentity().getName();
            Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(propertyName);
            return criteriaBuilder.equal(propertyPath, convertValue(entity, propertyName, idEquals.getValue(), propertyPath));
        } else if (criterion instanceof Query.PropertyNameCriterion named) {
            Predicate predicate = handlePropertyNameQueryCriterion(criteriaQuery, root, fromsByProvider, entity, named);
            if (alternativesDepth > 0) {
                predicate = requireAssociationsOf(fromsByProvider, entity, named.getProperty(), predicate);
                if (named instanceof Query.PropertyComparisonCriterion comparison) {
                    predicate = requireAssociationsOf(fromsByProvider, entity, comparison.getOtherProperty(), predicate);
                }
            }
            return predicate;
        } else if (criterion instanceof Query.Exists c) {
            return handleExists(
                criteriaQuery, fromsByProvider, c);
        } else if (criterion instanceof Query.NotExists c) {
            return criteriaBuilder.not(handleExists(
                criteriaQuery, fromsByProvider, new Query.Exists(c.getSubquery())));
        } else if (criterion instanceof HibernateAlias) {
            return null; // Metadata only, handled by JpaQueryContext
        }
        throw new IllegalArgumentException("Unsupported criterion: " + criterion);
    }

    private Predicate handlePropertyNameQueryCriterion(AbstractQuery<?> criteriaQuery, From<?, ?> root, JpaQueryContext fromsByProvider, GrailsHibernatePersistentEntity entity, Query.PropertyNameCriterion criterion) {
        if (criterion instanceof Query.SubqueryCriterion c) {
            return handleSubqueryCriterion(criteriaQuery, root, fromsByProvider, entity, c);
        } else if (criterion instanceof Query.PropertyCriterion c) {
            return handlePropertyCriterion(criteriaQuery, root, fromsByProvider, entity, c);
        } else if (criterion instanceof Query.PropertyComparisonCriterion c) {
            return handlePropertyComparisonCriterion(fromsByProvider, c);
        }
        return handlePropertyNameCriterion(fromsByProvider, criterion);
    }

    @SuppressWarnings("unchecked")
    private Predicate handleSubqueryCriterion(AbstractQuery<?> criteriaQuery, From<?, ?> root, JpaQueryContext fromsByProvider, GrailsHibernatePersistentEntity entity, Query.SubqueryCriterion c) {
        Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(c.getProperty());
        QueryableCriteria<?> qc = c.getValue();

        // If it's a comparison criterion, we expect the subquery to return the same type as the property
        Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();

        // the statement of an update or a delete compares with the instances of a subquery without a projection
        boolean selectsInstances = comparedAsStatement && qc.getProjections().isEmpty();
        // If the subquery has no projections, we default to projecting the SAME property name if available on the subquery entity
        if (qc.getProjections().isEmpty() && !selectsInstances) {
            PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(c.getProperty());
            if (prop != null) {
                ((QueryableCriteria) qc).getProjections().add(Projections.property(c.getProperty()));
            }
        }

        Query.ProjectionList projectionList = new Query.ProjectionList();
        for (Query.Projection p : qc.getProjections()) {
            projectionList.add(p);
        }

        Subquery<?> subquery = criteriaQuery.subquery(expectedType);
        var creator = subqueryCreator(projectionList, qc);
        creator.setParentContext(fromsByProvider);

        creator.populateSubquery((JpaSubQuery) subquery);
        if (selectsInstances) {
            selectInstances(subquery);
        }

        if (c instanceof Query.EqualsAll) {
            return criteriaBuilder.equal(propertyPath, (Expression) criteriaBuilder.all(subquery));
        } else if (c instanceof Query.NotEqualsAll) {
            return criteriaBuilder.notEqual(propertyPath, (Expression) criteriaBuilder.all(subquery));
        } else if (c instanceof Query.GreaterThanAll) {
            return criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.all(subquery));
        } else if (c instanceof Query.GreaterThanSome) {
            return criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.some(subquery));
        } else if (c instanceof Query.GreaterThanEqualsAll) {
            return criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.all(subquery));
        } else if (c instanceof Query.GreaterThanEqualsSome) {
            return criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.some(subquery));
        } else if (c instanceof Query.LessThanAll) {
            return criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.all(subquery));
        } else if (c instanceof Query.LessThanSome) {
            return criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.some(subquery));
        } else if (c instanceof Query.LessThanEqualsAll) {
            return criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.all(subquery));
        } else if (c instanceof Query.LessThanEqualsSome) {
            return criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) criteriaBuilder.some(subquery));
        } else if (c instanceof Query.NotIn) {
            return criteriaBuilder.not(propertyPath.in(subquery));
        }

        throw new UnsupportedOperationException("Unsupported subquery criterion: " + c.getClass().getName());
    }

    private Predicate handleJunction(
        AbstractQuery<?> criteriaQuery,
        From<?, ?> root_,
        JpaQueryContext fromsByProvider,
        GrailsHibernatePersistentEntity entity,
        Query.Junction junction) {
        List<Query.Criterion> criteriaList = junction.getCriteria();
        boolean alternatives = junction instanceof Query.Disjunction && criteriaList.size() > 1;
        // the outermost not below the nearest or: what the criteria inside it require is not negated
        boolean outermostNegation = junction instanceof Query.Negation && alternativesDepth > 0 && negationRequirements == null;
        List<Predicate> enclosingRequirements = negationRequirements;
        List<Predicate> required = new ArrayList<>();
        if (alternatives) {
            alternativesDepth++;
            negationRequirements = null;
        } else if (outermostNegation) {
            negationRequirements = required;
        }
        Predicate[] predicates;
        try {
            predicates = getPredicates(criteriaQuery, root_, criteriaList, fromsByProvider, entity);
        } finally {
            if (alternatives) {
                alternativesDepth--;
            }
            negationRequirements = enclosingRequirements;
        }
        if (junction instanceof Query.Conjunction) {
            return criteriaBuilder.and(predicates);
        } else if (junction instanceof Query.Disjunction) {
            return criteriaBuilder.or(predicates);
        } else if (junction instanceof Query.Negation) {
            Predicate negation = criteriaBuilder.not(criteriaBuilder.or(predicates));
            if (required.isEmpty()) {
                return negation;
            }
            required.add(negation);
            return criteriaBuilder.and(required.toArray(new Predicate[0]));
        }
        throw new IllegalArgumentException("Unsupported junction: " + junction);
    }

    /**
     * The predicate of a block or of a dotted property, with the requirement that the associated entity exists when it is
     * in an {@code or} with more than one branch, whether it is a branch or is nested in one: its association is joined
     * with a left join so that another branch can match an entity without the association, and a missing association is a
     * null that a null test would otherwise match. Below a {@code not} the requirement goes outside the {@code not}, so
     * that the {@code or} returns nothing that none of its branches returns. An entity with a composite id is present when
     * its first id property is.
     */
    private Predicate requireAssociated(JpaQueryContext context, String path, From<?, ?> joined, PersistentEntity associated,
                                       Predicate predicate) {
        if (alternativesDepth > 0 && context.isLeftForAlternatives(path) &&
                joined instanceof Join<?, ?> join && join.getJoinType() == JoinType.LEFT) {
            PersistentProperty<?> identity = firstIdentifierProperty(associated);
            if (identity != null) {
                Predicate exists = criteriaBuilder.isNotNull(joined.get(identity.getName()));
                if (negationRequirements == null) {
                    return criteriaBuilder.and(exists, predicate);
                }
                negationRequirements.add(exists);
            }
        }
        return predicate;
    }

    /**
     * The predicate of a criterion, with the requirement of each association that its dotted property goes through and
     * that is left-joined for an {@code or}.
     */
    private Predicate requireAssociationsOf(JpaQueryContext context, PersistentEntity entity, String property,
                                           Predicate predicate) {
        boolean rootQualified = property.startsWith("root.");
        String[] names = (rootQualified ? property.substring("root.".length()) : property).split("\\.");
        // an explicit alias with the name of an association is not that association
        if (context.isExplicitAlias(names[0])) {
            return predicate;
        }
        PersistentEntity owner = entity;
        String path = null;
        Predicate required = predicate;
        for (int i = 0; i < names.length - 1; i++) {
            if (!(owner.getPropertyByName(names[i]) instanceof Association<?> association) ||
                    association instanceof Embedded || association.getAssociatedEntity() == null) {
                break;
            }
            owner = association.getAssociatedEntity();
            path = path == null ? names[i] : path + "." + names[i];
            // a root. identifier of an association is a test of the foreign key, which holds with no associated row
            boolean foreignKey = rootQualified && i == names.length - 2 && owner.getIdentity() != null &&
                    owner.getIdentity().getName().equals(names[i + 1]);
            if (!foreignKey && context.isLeftForAlternatives(path)) {
                required = requireAssociated(context, path, context.resolveAssociation(path), owner, required);
            }
        }
        return required;
    }

    private Predicate handleAssociationCriteria(
        AbstractQuery<?> criteriaQuery,
        JpaQueryContext fromsByProvider,
        DetachedAssociationCriteria<?> associationCriteria) {
        String associationName = associationCriteria.getAssociationPath();
        From<?, ?> associationRoot = fromsByProvider.resolveAssociation(associationName);

        // Create a nested context for this association
        JpaQueryContext nestedContext = new QueryAliasRegistrar(associationCriteria, null)
                .createContext(fromsByProvider, associationRoot, associationName);

        GrailsHibernatePersistentEntity associatedEntity = (GrailsHibernatePersistentEntity) associationCriteria.getAssociation().getAssociatedEntity();
        List<Query.Criterion> criteriaList = associationCriteria.getCriteria();
        if (criteriaList.isEmpty()) {
            return null;
        }
        Predicate block = criteriaBuilder.and(getPredicates(criteriaQuery, associationRoot, criteriaList, nestedContext, associatedEntity));
        // a block that names a left join is not covered by the setting: it does not require the association, as it does not without the
        // setting, also when a block beside it that names no join type does
        return associationCriteria.getRequestedJoinType() == JoinType.LEFT ? block :
                requireAssociated(fromsByProvider, associationName, associationRoot, associatedEntity, block);
    }

    private Predicate handleHibernateAssociationQuery(
        AbstractQuery<?> criteriaQuery,
        JpaQueryContext fromsByProvider,
        HibernateAssociationQuery associationQuery) {
        String associationName = associationQuery.associationPath;
        From<?, ?> associationRoot = fromsByProvider.resolveAssociation(associationName);

        // Create a nested context for this association
        JpaQueryContext nestedContext = JpaQueryContext.forBlock(fromsByProvider, null, associationRoot, associationName);

        GrailsHibernatePersistentEntity associatedEntity = associationQuery.getEntity();
        List<Query.Criterion> criteriaList = associationQuery.getAssociationCriteria();
        Predicate block = criteriaBuilder.and(getPredicates(criteriaQuery, associationRoot, criteriaList, nestedContext, associatedEntity));
        return criteriaList.isEmpty() ? block : requireAssociated(fromsByProvider, associationName, associationRoot, associatedEntity, block);
    }

    @SuppressWarnings("unchecked")
    private Predicate handlePropertyCriterion(
        AbstractQuery<?> criteriaQuery,
        From<?, ?> root,
        JpaQueryContext fromsByProvider,
        GrailsHibernatePersistentEntity entity,
        Query.PropertyCriterion pc) {
        String propertyName = pc.getProperty();
        Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(propertyName);
        if (propertyPath == null) {
            throw new ConfigurationException("Cannot use comparison criteria on non-existent property [" + propertyName + "] of class [" + entity.getJavaClass().getName() + "]");
        }

        if (pc instanceof EqualsIgnoreCase) {
            return handleEqualsIgnoreCase(criteriaQuery, pc, propertyPath, fromsByProvider, entity);
        } else if (pc instanceof Query.Equals) {
            return handleEquals(criteriaQuery, pc, propertyPath, fromsByProvider, entity);
        } else if (pc instanceof Query.NotEquals) {
            return handleNotEquals(criteriaQuery, pc, propertyPath, fromsByProvider, entity);
        } else if (pc instanceof Query.ILike) {
            return criteriaBuilder.ilike((Expression<String>) propertyPath, (String) convertValue(entity, propertyName, pc.getValue(), propertyPath));
        } else if (pc instanceof Query.RLike rLike) {
            return handleRLike((Expression<String>) propertyPath, rLike);
        } else if (pc instanceof Query.Like) {
            return criteriaBuilder.like((Expression<String>) propertyPath, (String) convertValue(entity, propertyName, pc.getValue(), propertyPath));
        } else if (pc instanceof Query.GreaterThan) {
            Object value = convertComparisonValue(entity, propertyName, pc.getValue(), fromsByProvider, propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression) asExpression(value, propertyPath, fromsByProvider));
        } else if (pc instanceof Query.GreaterThanEquals) {
            Object value = convertComparisonValue(entity, propertyName, pc.getValue(), fromsByProvider, propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) asExpression(value, propertyPath, fromsByProvider));
        } else if (pc instanceof Query.LessThan) {
            Object value = convertComparisonValue(entity, propertyName, pc.getValue(), fromsByProvider, propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression) asExpression(value, propertyPath, fromsByProvider));
        } else if (pc instanceof Query.LessThanEquals) {
            Object value = convertComparisonValue(entity, propertyName, pc.getValue(), fromsByProvider, propertyPath);
            return value instanceof Comparable<?> comparable ?
                criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Comparable) comparable) :
                criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression) asExpression(value, propertyPath, fromsByProvider));
        } else if (pc instanceof Query.In) {
            Object value = pc.getValue();
            if (value instanceof QueryableCriteria qc) {
                Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();

                // the statement of an update or a delete compares with the instances of a subquery without a projection
                boolean selectsInstances = comparedAsStatement && qc.getProjections().isEmpty();
                // If the subquery has no projections, we default to projecting the SAME property name if available on the subquery entity
                if (qc.getProjections().isEmpty() && propertyPath != null && !selectsInstances) {
                    PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(propertyName);
                    if (prop != null) {
                        ((QueryableCriteria) qc).getProjections().add(Projections.property(propertyName));
                    }
                }

                Query.ProjectionList projectionList = new Query.ProjectionList();
                for (Object p : qc.getProjections()) {
                    projectionList.add((Query.Projection) p);
                }

                Subquery<?> subquery = criteriaQuery.subquery(expectedType);
                var creator = subqueryCreator(projectionList, qc);
                creator.setParentContext(fromsByProvider);

                creator.populateSubquery((JpaSubQuery) subquery);
                if (selectsInstances) {
                    selectInstances(subquery);
                }
                return propertyPath.in(subquery);
            }

            Collection<?> collection = value instanceof Collection ? (Collection<?>) value : Collections.singletonList(value);
            boolean comparedWithNull = comparedAsStatement && collection.stream().anyMatch(Objects::isNull);
            if (comparedWithNull) {
                // the statement of an update or a delete binds a null of the list as it is, which a conversion rejects
                collection = collection.stream().filter(Objects::nonNull).toList();
            }
            List<Object> converted = collection.stream()
                .map(v -> convertValue(entity, propertyName, v, propertyPath))
                .collect(Collectors.toCollection(ArrayList::new));
            if (comparedWithNull && !isCollectionPath(propertyPath)) {
                // the comparison with the null is unknown, as in the statement, so that it matches no row, also where
                // the criteria negate the list
                converted.add(null);
            }

            if (isCollectionPath(propertyPath)) {
                // For collection properties, we use "member of" for each value joined with OR
                if (converted.isEmpty()) {
                    return criteriaBuilder.disjunction(); // Always false for empty IN on collection
                }
                Predicate[] memberOfPredicates = converted.stream()
                    .map(v -> criteriaBuilder.isMember((Object) v, (Expression) resolveCollectionPath(propertyPath)))
                    .toArray(Predicate[]::new);
                return criteriaBuilder.or(memberOfPredicates);
            }

            return propertyPath.in(converted);
        } else if (pc instanceof Query.Between between) {
            return criteriaBuilder.between((Expression<? extends Comparable>) propertyPath, (Comparable) convertValue(entity, propertyName, between.getFrom(), propertyPath), (Comparable) convertValue(entity, propertyName, between.getTo(), propertyPath));
        } else if (pc instanceof Query.SizeEquals) {
            return criteriaBuilder.equal(criteriaBuilder.size(resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeNotEquals) {
            return criteriaBuilder.notEqual(criteriaBuilder.size(resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeGreaterThan) {
            return criteriaBuilder.greaterThan(criteriaBuilder.size(resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeGreaterThanEquals) {
            return criteriaBuilder.greaterThanOrEqualTo(criteriaBuilder.size(resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeLessThan) {
            return criteriaBuilder.lessThan(criteriaBuilder.size(resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        } else if (pc instanceof Query.SizeLessThanEquals) {
            return criteriaBuilder.lessThanOrEqualTo(criteriaBuilder.size(resolveCollectionPath(propertyPath)), (Integer) pc.getValue());
        }

        throw new UnsupportedOperationException("Unsupported criterion: " + pc.getClass().getName());
    }

    /**
     * Returns a column of the entity's own table, whose table alias replaces {@code {alias}} in native SQL:
     * its identifier column, or the first one of a composite identifier. An identifier that is an association
     * stands for its foreign key columns, which are resolved the same way from the associated entity.
     */
    private static Expression<?> aliasColumn(From<?, ?> root, GrailsHibernatePersistentEntity entity) {
        Path<?> path = root;
        PersistentEntity current = entity;
        while (true) {
            PersistentProperty<?> identity = firstIdentifierProperty(current);
            if (identity == null) {
                throw new ConfigurationException("Cannot use {alias} in native SQL on class [" + entity.getJavaClass().getName() + "] without an identifier");
            }
            path = path.get(identity.getName());
            if (!(identity instanceof Association<?> association) || association.getAssociatedEntity() == null) {
                return path;
            }
            current = association.getAssociatedEntity();
        }
    }

    private static PersistentProperty<?> firstIdentifierProperty(PersistentEntity entity) {
        if (entity.getIdentity() != null) {
            return entity.getIdentity();
        }
        PersistentProperty<?>[] compositeIdentity = entity.getCompositeIdentity();
        return compositeIdentity == null || compositeIdentity.length == 0 ? null : compositeIdentity[0];
    }

    /**
     * Returns the first arguments of a function that renders native SQL: the SQL as a literal and, if it contains
     * {@code {alias}}, a column of the entity's own table whose table alias replaces it.
     */
    static List<Expression<?>> nativeSqlArguments(
            CriteriaBuilder criteriaBuilder, String sql, From<?, ?> root, GrailsHibernatePersistentEntity entity) {
        List<Expression<?>> arguments = new ArrayList<>();
        arguments.add(criteriaBuilder.literal(sql));
        if (sql.contains(GrailsSqlRestrictionFunction.ALIAS_PLACEHOLDER)) {
            arguments.add(aliasColumn(root, entity));
        }
        return arguments;
    }

    private Predicate handleSqlRestriction(From<?, ?> root, JpaQueryContext context, GrailsHibernatePersistentEntity entity, SqlRestriction restriction) {
        List<Expression<?>> arguments = nativeSqlArguments(criteriaBuilder, restriction.sql(), root, entity);
        for (Object value : restriction.values()) {
            ParameterExpression<?> parameter = criteriaBuilder.parameter(value.getClass());
            context.bindParameter(parameter, value);
            arguments.add(parameter);
        }
        return criteriaBuilder.isTrue(criteriaBuilder.function(
                GrailsSqlRestrictionFunction.NAME, Boolean.class, arguments.toArray(new Expression<?>[0])));
    }

    private Predicate handleRLike(Expression<String> propertyPath, Query.RLike c) {
        String pattern = c.getValue().toString().replaceAll("^/|/$", "");
        return criteriaBuilder.equal(
            criteriaBuilder.function(
                GrailsRLikeFunctionContributor.RLIKE,
                Boolean.class,
                propertyPath,
                criteriaBuilder.literal(pattern)),
            true);
    }

    @SuppressWarnings("unchecked")
    private Predicate handlePropertyComparisonCriterion(JpaQueryContext fromsByProvider, Query.PropertyComparisonCriterion c) {
        Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(c.getProperty());
        Expression<?> otherPropertyPath = fromsByProvider.getFullyQualifiedExpression(c.getOtherProperty());

        if (propertyPath == null || otherPropertyPath == null) {
            return null;
        }

        if (c instanceof Query.EqualsProperty) {
            return criteriaBuilder.equal(propertyPath, otherPropertyPath);
        } else if (c instanceof Query.NotEqualsProperty) {
            return criteriaBuilder.notEqual(propertyPath, otherPropertyPath);
        } else if (c instanceof Query.GreaterThanProperty) {
            return criteriaBuilder.greaterThan((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        } else if (c instanceof Query.GreaterThanEqualsProperty) {
            return criteriaBuilder.greaterThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        } else if (c instanceof Query.LessThanProperty) {
            return criteriaBuilder.lessThan((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        } else if (c instanceof Query.LessThanEqualsProperty) {
            return criteriaBuilder.lessThanOrEqualTo((Expression<? extends Comparable>) propertyPath, (Expression<? extends Comparable>) otherPropertyPath);
        }

        throw new UnsupportedOperationException("Unsupported property comparison criterion: " + c.getClass().getName());
    }

    private Predicate handlePropertyNameCriterion(JpaQueryContext fromsByProvider, Query.PropertyNameCriterion c) {
        Expression<?> propertyPath = fromsByProvider.getFullyQualifiedExpression(c.getProperty());
        if (((Object) c) instanceof Query.IsNull) {
            return criteriaBuilder.isNull(propertyPath);
        } else if (((Object) c) instanceof Query.IsNotNull) {
            return criteriaBuilder.isNotNull(propertyPath);
        } else if (((Object) c) instanceof Query.IsEmpty) {
            return criteriaBuilder.isEmpty(resolveCollectionPath(propertyPath));
        } else if (((Object) c) instanceof Query.IsNotEmpty) {
            return criteriaBuilder.isNotEmpty(resolveCollectionPath(propertyPath));
        }
        throw new UnsupportedOperationException("Unsupported property name criterion: " + c.getClass().getName());
    }

    @SuppressWarnings("unchecked")
    private Expression<Collection<?>> resolveCollectionPath(Expression<?> expression) {
        if (expression instanceof Join<?, ?> join && join.getParent() != null && join.getAttribute() != null) {
            return (Expression<Collection<?>>) (Expression<?>) join.getParent().get(join.getAttribute().getName());
        }
        return (Expression<Collection<?>>) expression;
    }

    @SuppressWarnings("unchecked")
    private Predicate handleEquals(AbstractQuery<?> criteriaQuery, Query.PropertyCriterion pc, Expression<?> propertyPath, JpaQueryContext fromsByProvider, GrailsHibernatePersistentEntity entity) {
        if (pc.getValue() instanceof QueryableCriteria qc) {
            Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();
            Subquery<?> subquery = criteriaQuery.subquery(expectedType);
            var creator = subqueryCreator(new Query.ProjectionList(), qc);
            creator.setParentContext(fromsByProvider);

            if (qc.getProjections().isEmpty() && propertyPath != null) {
                String propertyName = pc.getProperty();
                if (propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
                    propertyName = propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[1];
                }
                PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(propertyName);
                if (prop != null) {
                    qc.getProjections().add(Projections.property(propertyName));
                }
            }

            creator.populateSubquery((JpaSubQuery) subquery);
            return criteriaBuilder.equal(propertyPath, subquery);
        } else {
            return criteriaBuilder.equal(propertyPath, convertComparisonValue(entity, pc.getProperty(), pc.getValue(), fromsByProvider, propertyPath));
        }
    }

    /**
     * Compares a {@link String} property with the value in lower case, as Hibernate 5's
     * {@code Restrictions.eq(...).ignoreCase()} did. Any other property is compared with plain equality.
     */
    @SuppressWarnings("unchecked")
    private Predicate handleEqualsIgnoreCase(AbstractQuery<?> criteriaQuery, Query.PropertyCriterion pc, Expression<?> propertyPath, JpaQueryContext fromsByProvider, GrailsHibernatePersistentEntity entity) {
        Object value = pc.getValue();
        if (!String.class.equals(propertyPath.getJavaType()) || !(value instanceof CharSequence)) {
            return handleEquals(criteriaQuery, pc, propertyPath, fromsByProvider, entity);
        }
        return criteriaBuilder.equal(
                criteriaBuilder.lower((Expression<String>) propertyPath),
                value.toString().toLowerCase(Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    private Predicate handleNotEquals(
        AbstractQuery<?> criteriaQuery,
        Query.PropertyCriterion pc,
        Expression<?> propertyPath,
        JpaQueryContext fromsByProvider,
        GrailsHibernatePersistentEntity entity) {
        Object value = pc.getValue();
        if (value == null) {
            // the statement of an update or a delete binds the null, and the comparison with it is unknown, so that it
            // matches no row, also where the criteria negate it
            return comparedAsStatement ? criteriaBuilder.notEqual(propertyPath, (Object) null) : criteriaBuilder.isNotNull(propertyPath);
        }
        if (value instanceof QueryableCriteria qc) {
            Class<?> expectedType = propertyPath != null ? propertyPath.getJavaType() : qc.getPersistentEntity().getJavaClass();
            Subquery<?> subquery = criteriaQuery.subquery(expectedType);
            var creator = subqueryCreator(new Query.ProjectionList(), qc);
            creator.setParentContext(fromsByProvider);

            if (qc.getProjections().isEmpty() && propertyPath != null) {
                String propertyName = pc.getProperty();
                if (propertyName.contains(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)) {
                    propertyName = propertyName.split(grails.orm.HibernateCriteriaBuilder.ALIAS_SEPARATOR)[1];
                }
                PersistentProperty prop = qc.getPersistentEntity().getPropertyByName(propertyName);
                if (prop != null) {
                    qc.getProjections().add(Projections.property(propertyName));
                }
            }

            creator.populateSubquery((JpaSubQuery) subquery);
            return criteriaBuilder.or(criteriaBuilder.notEqual(propertyPath, subquery), criteriaBuilder.isNull(propertyPath));
        }
        Predicate notEqual = criteriaBuilder.notEqual(propertyPath, convertComparisonValue(entity, pc.getProperty(), value, fromsByProvider, propertyPath));
        return comparedAsStatement ? notEqual : criteriaBuilder.or(notEqual, criteriaBuilder.isNull(propertyPath));
    }

    @SuppressWarnings("unchecked")
    private Predicate handleExists(
        AbstractQuery<?> criteriaQuery,
        JpaQueryContext fromsByProvider,
        Query.Exists exists) {
        QueryableCriteria subqueryCriteria = exists.getSubquery();
        GrailsHibernatePersistentEntity subqueryEntity = (GrailsHibernatePersistentEntity) subqueryCriteria.getPersistentEntity();
        Subquery<?> subquery = criteriaQuery.subquery(subqueryEntity.getJavaClass());
        var creator = subqueryCreator(new Query.ProjectionList(), subqueryCriteria);
        creator.setParentContext(fromsByProvider);
        creator.populateSubquery((JpaSubQuery) subquery);
        return criteriaBuilder.exists(subquery);
    }

    private Object convertValue(GrailsHibernatePersistentEntity entity, String propertyName, Object value, Expression<?> propertyPath) {
        if (value == null) {
            if (comparedAsStatement) {
                // the statement of an update or a delete binds the null, and the comparison with it is unknown, so that
                // it matches no row, also where the criteria negate it
                return null;
            }
            throw new ConfigurationException("Null value for property [" + propertyName + "] is not allowed in comparison criteria.");
        }

        Class<?> targetType = propertyPath != null ? propertyPath.getJavaType() : null;

        if (targetType == null && entity != null) {
            HibernatePersistentProperty prop = (HibernatePersistentProperty) entity.getPropertyByName(propertyName);
            if (prop != null) {
                targetType = prop.getType();
            }
        }

        if (targetType != null && Collection.class.isAssignableFrom(targetType) && entity != null) {
            HibernatePersistentProperty prop = (HibernatePersistentProperty) entity.getPropertyByName(propertyName);
            if (prop instanceof HibernateToManyProperty toMany) {
                targetType = toMany.getComponentType();
            }
        }

        if (targetType != null && conversionService.canConvert(value.getClass(), targetType)) {
            if (!Collection.class.isAssignableFrom(targetType) || Collection.class.isAssignableFrom(value.getClass())) {
                return conversionService.convert(value, targetType);
            }
        }
        return value;
    }

    /**
     * Returns an arithmetic expression for a {@link PropertyArithmetic}, otherwise the converted value itself.
     * A plain value is not wrapped in a literal, so the comparison overload that takes it infers its type from
     * the property path, as HQL does for a parameter. A literal is typed from the value's class instead, which a
     * property mapped with a custom {@code UserType} cannot be compared with when that class is
     * {@link java.io.Serializable}.
     */
    @SuppressWarnings("unchecked")
    private Object convertComparisonValue(GrailsHibernatePersistentEntity entity, String propertyName, Object value, JpaQueryContext context, Expression<?> propertyPath) {
        if (value instanceof PropertyArithmetic pa) {
            Expression<Number> left = (Expression<Number>) context.getFullyQualifiedExpression(pa.propertyName());
            Expression<Number> right = (Expression<Number>) criteriaBuilder.literal(pa.operand());

            return switch (pa.operator()) {
                case MULTIPLY -> criteriaBuilder.prod(left, right);
                case DIVIDE -> criteriaBuilder.quot(left, right);
                case ADD -> criteriaBuilder.sum(left, right);
                case SUBTRACT -> criteriaBuilder.diff(left, right);
            };
        }
        return convertValue(entity, propertyName, value, propertyPath);
    }

    /**
     * Returns the value as an expression for a comparison overload that takes an expression, which the JPA ordering
     * overloads need for a value that is not {@link Comparable}. The value becomes a criteria parameter of the
     * property's Java type, bound once the query is created, so Hibernate types it from the property it is compared
     * with, as it does for an HQL parameter.
     */
    private Expression<?> asExpression(Object value, Expression<?> propertyPath, JpaQueryContext context) {
        if (value instanceof Expression<?> expression) {
            return expression;
        }
        ParameterExpression<?> parameter = criteriaBuilder.parameter(propertyPath.getJavaType());
        context.bindParameter(parameter, value);
        return parameter;
    }

    public Predicate generate(
        AbstractQuery<?> cq, From<?, ?> root, List<Query.Criterion> criteriaList, JpaQueryContext tablesByName, GrailsHibernatePersistentEntity entity) {
        Predicate[] predicates = getPredicates(cq, root, criteriaList, tablesByName, entity);
        return criteriaBuilder.and(predicates);
    }
}
