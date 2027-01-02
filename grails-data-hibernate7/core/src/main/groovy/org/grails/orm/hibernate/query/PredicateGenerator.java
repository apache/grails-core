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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;

import org.hibernate.query.criteria.HibernateCriteriaBuilder;

import org.springframework.core.convert.ConversionService;

import org.grails.datastore.gorm.query.criteria.DetachedAssociationCriteria;
import org.grails.datastore.mapping.core.exceptions.ConfigurationException;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.query.Query;
import org.grails.orm.hibernate.cfg.domainbinding.hibernate.GrailsHibernatePersistentEntity;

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

    private static final Map<Class<?>, InternalCriterionHandler<?>> BUILTIN_HANDLERS = new HashMap<>();

    static {
        register(SqlRestriction.class, new SqlRestrictionCriterionHandler());
        register(Query.Junction.class, new JunctionCriterionHandler());
        register(Query.DistinctProjection.class, (context, projection) -> context.getCriteriaBuilder().conjunction());
        register(DetachedAssociationCriteria.class, AssociationCriterionHandlers::handleAssociationCriteria);
        register(HibernateAssociationQuery.class, AssociationCriterionHandlers::handleHibernateAssociationQuery);
        register(Query.SubqueryCriterion.class, requiringAssociations(new SubqueryCriterionHandler()));
        register(Query.IdEquals.class, (context, idEquals) -> {
            String propertyName = context.getEntity().getIdentity().getName();
            Expression<?> propertyPath = context.getQueryContext().getFullyQualifiedExpression(propertyName);
            return context.getCriteriaBuilder().equal(propertyPath, context.convertValue(propertyName, idEquals.getValue(), propertyPath));
        });
        register(Query.PropertyCriterion.class, requiringAssociations(new PropertyCriterionHandler()));
        register(ElementsInAll.class, new ElementsInAllCriterionHandler());
        register(Query.PropertyComparisonCriterion.class, requiringAssociations(new PropertyComparisonCriterionHandler()));
        register(Query.PropertyNameCriterion.class, requiringAssociations(new PropertyNameCriterionHandler()));
        register(Query.Exists.class, new ExistsCriterionHandler());
        register(Query.NotExists.class, (context, notExists) -> context.getCriteriaBuilder().not(
                new ExistsCriterionHandler().handle(context, new Query.Exists(notExists.getSubquery()))));
        // Metadata only, handled by JpaQueryContext
        register(HibernateAlias.class, (context, alias) -> null);
    }

    private static <T extends Query.QueryElement> void register(Class<T> type, InternalCriterionHandler<? super T> handler) {
        BUILTIN_HANDLERS.put(type, handler);
    }

    /**
     * Adds to the predicate of a criterion on a property the requirement of the associations that its dotted name goes
     * through, when they are left-joined for an {@code or}.
     */
    private static <T extends Query.PropertyNameCriterion> InternalCriterionHandler<T> requiringAssociations(
            InternalCriterionHandler<T> handler) {
        return (context, criterion) -> context.getOrBranchRequirements()
                .requireFor(context.getQueryContext(), context.getEntity(), criterion, handler.handle(context, criterion));
    }

    /**
     * Returns the handler of the class of a criterion, or else of its nearest superclass that has one.
     */
    @SuppressWarnings("unchecked")
    private static InternalCriterionHandler<Query.QueryElement> findHandler(Class<?> criterionClass) {
        for (Class<?> type = criterionClass; type != null; type = type.getSuperclass()) {
            InternalCriterionHandler<?> handler = BUILTIN_HANDLERS.get(type);
            if (handler != null) {
                return (InternalCriterionHandler<Query.QueryElement>) handler;
            }
        }
        return null;
    }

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
    private final OrBranchRequirements orBranchRequirements;

    public PredicateGenerator(HibernateCriteriaBuilder criteriaBuilder, ConversionService conversionService) {
        this.criteriaBuilder = criteriaBuilder;
        this.conversionService = conversionService;
        this.orBranchRequirements = new OrBranchRequirements(criteriaBuilder);
    }

    OrBranchRequirements getOrBranchRequirements() {
        return orBranchRequirements;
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

        InternalCriterionHandler<Query.QueryElement> handler = findHandler(criterion.getClass());
        if (handler != null) {
            CriterionContext context = new CriterionContext(criteriaQuery, root, fromsByProvider, entity, this,
                    criteriaBuilder, conversionService, comparedAsStatement);
            return handler.handle(context, criterion);
        }
        throw new IllegalArgumentException("Unsupported criterion: " + criterion);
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

    static PersistentProperty<?> firstIdentifierProperty(PersistentEntity entity) {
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

    public Predicate generate(
        AbstractQuery<?> cq, From<?, ?> root, List<Query.Criterion> criteriaList, JpaQueryContext tablesByName, GrailsHibernatePersistentEntity entity) {
        Predicate[] predicates = getPredicates(cq, root, criteriaList, tablesByName, entity);
        return criteriaBuilder.and(predicates);
    }
}
