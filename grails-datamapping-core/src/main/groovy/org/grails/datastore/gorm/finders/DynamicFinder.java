/* Copyright (C) 2010-2025 the original author or authors.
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
package org.grails.datastore.gorm.finders;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import groovy.lang.Closure;
import groovy.lang.MissingMethodException;
import org.codehaus.groovy.runtime.DefaultGroovyMethods;

import jakarta.persistence.FetchType;
import jakarta.persistence.criteria.JoinType;

import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.ConversionService;
import org.springframework.util.StringUtils;

import grails.gorm.CriteriaBuilder;
import org.grails.datastore.gorm.finders.MethodExpression.Between;
import org.grails.datastore.gorm.finders.MethodExpression.Equal;
import org.grails.datastore.gorm.finders.MethodExpression.GreaterThan;
import org.grails.datastore.gorm.finders.MethodExpression.GreaterThanEquals;
import org.grails.datastore.gorm.finders.MethodExpression.Ilike;
import org.grails.datastore.gorm.finders.MethodExpression.InList;
import org.grails.datastore.gorm.finders.MethodExpression.InRange;
import org.grails.datastore.gorm.finders.MethodExpression.IsEmpty;
import org.grails.datastore.gorm.finders.MethodExpression.IsNotEmpty;
import org.grails.datastore.gorm.finders.MethodExpression.IsNotNull;
import org.grails.datastore.gorm.finders.MethodExpression.IsNull;
import org.grails.datastore.gorm.finders.MethodExpression.LessThan;
import org.grails.datastore.gorm.finders.MethodExpression.LessThanEquals;
import org.grails.datastore.gorm.finders.MethodExpression.Like;
import org.grails.datastore.gorm.finders.MethodExpression.NotEqual;
import org.grails.datastore.gorm.finders.MethodExpression.NotInList;
import org.grails.datastore.gorm.finders.MethodExpression.Rlike;
import org.grails.datastore.gorm.query.criteria.AbstractCriteriaBuilder;
import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria;
import org.grails.datastore.mapping.core.Session;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.query.api.BuildableCriteria;
import org.grails.datastore.mapping.query.api.QueryArgumentsAware;
import org.grails.datastore.mapping.reflect.ClassUtils;
import org.grails.datastore.mapping.reflect.NameUtils;

/**
 * Parses a dynamic finder method name into a {@link DynamicFinderInvocation}, builds the AND/OR
 * junction of criteria for it, and exposes the shared argument-map/fetch/sort/detached-criteria
 * handling used by every finder implementation. Composed (not extended) by the concrete finder
 * classes in this package and in {@code grails-datamapping-rx} - see {@link FinderGrammar}.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@SuppressWarnings({"rawtypes", "unchecked", "ResultOfMethodCallIgnored"})
public class DynamicFinder implements FinderGrammar {

    public static final String ARGUMENT_FETCH_SIZE = "fetchSize";
    public static final String ARGUMENT_TIMEOUT = "timeout";
    public static final String ARGUMENT_READ_ONLY = "readOnly";
    public static final String ARGUMENT_FLUSH_MODE = "flushMode";
    public static final String ARGUMENT_MAX = "max";
    public static final String ARGUMENT_OFFSET = "offset";
    public static final String ARGUMENT_ORDER = "order";
    public static final String ARGUMENT_SORT = "sort";
    public static final String ORDER_DESC = "desc";
    public static final String ORDER_ASC = "asc";
    public static final String ARGUMENT_FETCH = "fetch";
    public static final String ARGUMENT_IGNORE_CASE = "ignoreCase";
    public static final String ARGUMENT_CACHE = "cache";
    public static final String ARGUMENT_LOCK = "lock";
    protected Pattern pattern;

    private static final String OPERATOR_OR = "Or";
    private static final String OPERATOR_AND = "And";
    private static final String[] DEFAULT_OPERATORS = {OPERATOR_AND, OPERATOR_OR};
    private final Pattern[] operatorPatterns;
    private final String[] operators;

    private static Pattern methodExpressinPattern;

    private static final Pattern[] defaultOperationPatterns;
    private static final Object[] EMPTY_OBJECT_ARRAY = {};

    private static final String NOT = "Not";
    private static final String INVALID_SORT_PROPERTY = "Invalid sort property";
    private static final String INVALID_SORT_DIRECTION = "Invalid sort direction";
    private static final Map<String, Constructor> methodExpressions = new LinkedHashMap<>();
    protected final MappingContext mappingContext;
    private final boolean firstExpressionIsRequiredBoolean;

    static {
        defaultOperationPatterns = new Pattern[2];
        for (int i = 0; i < DEFAULT_OPERATORS.length; i++) {
            String defaultOperator = DEFAULT_OPERATORS[i];
            defaultOperationPatterns[i] = Pattern.compile("(\\w+)(" + defaultOperator + ")(\\p{Upper})(\\w+)");
        }

        // populate the default method expressions
        try {
            Class[] classes = {
                Equal.class, NotEqual.class, NotInList.class, InList.class, InRange.class, Between.class, Like.class, Ilike.class, Rlike.class,
                GreaterThanEquals.class, LessThanEquals.class, GreaterThan.class,
                LessThan.class, IsNull.class, IsNotNull.class, IsEmpty.class,
                IsEmpty.class, IsNotEmpty.class };
            Class[] constructorParamTypes = { Class.class, String.class };
            for (Class c : classes) {
                methodExpressions.put(c.getSimpleName(), c.getConstructor(constructorParamTypes));
            }
        } catch (SecurityException | NoSuchMethodException e) {
            // ignore
        }

        resetMethodExpressionPattern();
    }

    /**
     * @param pattern The method-name pattern this grammar matches
     * @param operators The junction operators this grammar splits on (e.g. {@code {"And", "Or"}})
     * @param mappingContext The mapping context used to resolve persistent entities/properties
     * @param firstExpressionIsRequiredBoolean Whether the first parsed expression is a required
     * boolean clause (the "find&lt;booleanProperty&gt;By*"/"findAll&lt;booleanProperty&gt;By*" forms)
     */
    public DynamicFinder(final Pattern pattern, final String[] operators, final MappingContext mappingContext,
            final boolean firstExpressionIsRequiredBoolean) {
        this.mappingContext = mappingContext;
        this.pattern = pattern;
        this.operators = operators;
        this.operatorPatterns = new Pattern[operators.length];
        this.firstExpressionIsRequiredBoolean = firstExpressionIsRequiredBoolean;
        populateOperators(operators);
    }

    /**
     * Registers a new method expression. The Class must extends from the class {@link MethodExpression} and provide
     * a constructor that accepts a Class parameter and a String parameter.
     *
     * @param methodExpression A class that extends from {@link MethodExpression}
     */
    public static void registerNewMethodExpression(Class methodExpression) {
        try {
            methodExpressions.put(methodExpression.getSimpleName(), methodExpression.getConstructor(
                    Class.class, String.class));
            resetMethodExpressionPattern();
        } catch (SecurityException | NoSuchMethodException e) {
            throw new IllegalArgumentException("Class [" + methodExpression +
                    "] does not provide a constructor that takes parameters of type Class and String: " +
                    e.getMessage(), e);
        }
    }

    /**
     * Builds a match specification that can be used to establish information about a dynamic finder compilation for the purposes of compilation etc.
     *
     * @param prefix The dynamic finder prefix. For example 'findBy'
     * @param methodName The full method name
     * @param parameterCount The number of parameters
     * @return The match specification
     */
    public static MatchSpec buildMatchSpec(String prefix, String methodName, int parameterCount) {
        String methodPattern = "(" + prefix + ")([A-Z]\\w*)";
        Matcher matcher = Pattern.compile(methodPattern).matcher(methodName);
        if (matcher.find() && matcher.groupCount() == 2) {
            int totalRequiredArguments = 0;
            List<MethodExpression> expressions = new ArrayList<>();
            String querySequence = matcher.group(2);
            String operatorInUse;
            boolean containsOperator = false;
            String[] queryParameters;
            for (int i = 0; i < DEFAULT_OPERATORS.length; i++) {
                Matcher currentMatcher = defaultOperationPatterns[i].matcher(querySequence);
                if (currentMatcher.find()) {
                    containsOperator = true;
                    operatorInUse = DEFAULT_OPERATORS[i];

                    if (querySequence.endsWith(operatorInUse)) {
                        // nothing follows the last operator, as at run time where the finder is refused
                        return null;
                    }
                    queryParameters = querySequence.split(operatorInUse);
                    // loop through query parameters and create expressions
                    // calculating the number of arguments required for the expression
                    for (String queryParameter : queryParameters) {
                        MethodExpression currentExpression = findMethodExpression(queryParameter);
                        // add to list of expressions
                        totalRequiredArguments += currentExpression.getArgumentsRequired();
                        expressions.add(currentExpression);
                    }
                    break;
                }
            }

            // otherwise there is only one expression
            if (!containsOperator) {
                MethodExpression solo = findMethodExpression(querySequence);

                final int requiredArguments = solo.getArgumentsRequired();
                if (requiredArguments > parameterCount) {
                    return null;
                }

                totalRequiredArguments += requiredArguments;
                expressions.add(solo);
            }

            // if the total of all the arguments necessary does not equal the number of arguments
            // return null
            if (totalRequiredArguments > parameterCount) {
                return null;
            }
            else {
                return new MatchSpec(methodName, prefix, querySequence, totalRequiredArguments, expressions);
            }
        }
        return null;
    }

    /**
     * Sets the pattern to use for this finder
     *
     * @param pattern A regular expression
     */
    public void setPattern(String pattern) {
        this.pattern = Pattern.compile(pattern);
    }

    /**
     * Checks whether the given method is a match
     * @param methodName The method name
     * @return True if it is
     */
    @Override
    public boolean isMethodMatch(String methodName) {
        return pattern.matcher(methodName.subSequence(0, methodName.length())).find();
    }

    @Override
    public DynamicFinderInvocation createFinderInvocation(Class clazz, String methodName,
            Closure additionalCriteria, Object[] arguments) {

        List expressions = new ArrayList();
        if (arguments == null) arguments = EMPTY_OBJECT_ARRAY;
        else {
            Object[] tmp = new Object[arguments.length];
            System.arraycopy(arguments, 0, tmp, 0, arguments.length);
            arguments = tmp;
        }
        Matcher match = pattern.matcher(methodName);
        // find match
        match.find();

        String[] queryParameters;
        int totalRequiredArguments = 0;
        // get the sequence clauses
        final String querySequence;
        int groupCount = match.groupCount();
        if (groupCount == 6) {
            String booleanProperty = match.group(3);
            if (booleanProperty == null) {
                booleanProperty = match.group(6);
                querySequence = null;
            }
            else {
                querySequence = match.group(5);
            }
            Boolean arg = Boolean.TRUE;
            if (booleanProperty.matches("Not[A-Z].*")) {
                booleanProperty = booleanProperty.substring(3);
                arg = Boolean.FALSE;
            }
            MethodExpression booleanExpression = findMethodExpression(clazz, booleanProperty);
            booleanExpression.setArguments(new Object[]{arg});
            expressions.add(booleanExpression);
        }
        else {
            querySequence = match.group(2);
        }
        // if it contains operator and split
        boolean containsOperator = false;
        String operatorInUse = null;
        if (querySequence != null) {
            for (int i = 0; i < operators.length; i++) {
                Matcher currentMatcher = operatorPatterns[i].matcher(querySequence);
                if (currentMatcher.find()) {
                    containsOperator = true;
                    operatorInUse = operators[i];

                    queryParameters = querySequence.split(operatorInUse);
                    rejectTrailingOperator(querySequence, operatorInUse, methodName);

                    // loop through query parameters and create expressions
                    // calculating the number of arguments required for the expression
                    int argumentCursor = 0;
                    for (String queryParameter : queryParameters) {
                        MethodExpression currentExpression = findMethodExpression(clazz, queryParameter);
                        rejectMixedOperators(clazz, currentExpression, operatorInUse, methodName);
                        final int requiredArgs = currentExpression.getArgumentsRequired();
                        // populate the arguments into the GrailsExpression from the argument list
                        Object[] currentArguments = new Object[requiredArgs];
                        if ((argumentCursor + requiredArgs) > arguments.length) {
                            throw new MissingMethodException(methodName, clazz, arguments);
                        }

                        for (int k = 0; k < requiredArgs; k++, argumentCursor++) {
                            currentArguments[k] = arguments[argumentCursor];
                        }
                        getInitializedExpression(currentExpression, currentArguments);
                        PersistentEntity persistentEntity = mappingContext.getPersistentEntity(clazz.getName());

                        try {
                            currentExpression.convertArguments(persistentEntity);
                        } catch (ConversionException e) {
                            throw new MissingMethodException(methodName, clazz, arguments);
                        }

                        // add to list of expressions
                        totalRequiredArguments += requiredArgs;
                        expressions.add(currentExpression);
                    }
                    break;
                }
            }
        }
        // otherwise there is only one expression
        if (!containsOperator && querySequence != null) {
            MethodExpression solo = findMethodExpression(clazz, querySequence);

            final int requiredArguments = solo.getArgumentsRequired();
            if (requiredArguments > arguments.length) {
                throw new MissingMethodException(methodName, clazz, arguments);
            }

            totalRequiredArguments += requiredArguments;
            getInitializedExpression(solo, arguments);
            PersistentEntity persistentEntity = mappingContext.getPersistentEntity(clazz.getName());
            try {
                solo.convertArguments(persistentEntity);
            } catch (ConversionException e) {
                if (!(persistentEntity.getPropertyByName(solo.propertyName) instanceof Basic)) {
                    throw new MissingMethodException(methodName, clazz, arguments);
                }
            }
            expressions.add(solo);
        }

        // if the total of all the arguments necessary does not equal the number of arguments
        // throw exception
        if (totalRequiredArguments > arguments.length) {
            throw new MissingMethodException(methodName, clazz, arguments);
        }

        // calculate the remaining arguments
        Object[] remainingArguments = new Object[arguments.length - totalRequiredArguments];
        if (remainingArguments.length > 0) {
            for (int i = 0, j = totalRequiredArguments; i < remainingArguments.length; i++, j++) {
                remainingArguments[i] = arguments[j];
            }
        }

        return new DynamicFinderInvocation(clazz, methodName, remainingArguments,
                expressions, additionalCriteria, operatorInUse);
    }

    /**
     * Populates arguments for the given query form the given map
     * @param query The query
     * @param argMap The query arguments
     */
    public static void populateArgumentsForCriteria(BuildableCriteria query, Map argMap) {
        if (argMap == null) {
            return;
        }
        String orderParam = (String) argMap.get(ARGUMENT_ORDER);

        applyFetchAndCacheArguments(argMap,
                (associationName, fetchType) -> handleFetchType(query, associationName, fetchType),
                query::join,
                query::cache);

        Object sortObject = argMap.get(ARGUMENT_SORT);
        PersistentEntity entity = resolvePersistentEntity(query);
        if (sortObject == null && orderParam != null && entity != null) {
            PersistentProperty identity = entity.getIdentity();
            if (identity != null) {
                sortObject = identity.getName();
            } else {
                PersistentProperty[] composite = entity.getCompositeIdentity();
                if (composite != null && composite.length > 0) {
                    Map<String, String> sortMap = new LinkedHashMap<>();
                    for (PersistentProperty p : composite) {
                        sortMap.put(p.getName(), orderParam);
                    }
                    sortObject = sortMap;
                }
            }
        }
        boolean ignoreCase = !argMap.containsKey(ARGUMENT_IGNORE_CASE) || ClassUtils.getBooleanFromMap(ARGUMENT_IGNORE_CASE, argMap);

        if (sortObject instanceof CharSequence) {
            final String sort = sortObject.toString();
            validateSortProperty(entity, sort);
            query.order(buildOrder(sort, orderParam, ignoreCase));
        }
        else if (sortObject instanceof Map sortMap) {
            // each entry carries its own direction, as in applySortForMap for the Query overload
            for (Object key : sortMap.keySet()) {
                Object value = sortMap.get(key);
                String sort = key.toString();
                String direction = value != null ? value.toString() : ORDER_ASC;
                validateSortProperty(entity, sort);
                query.order(buildOrder(sort, direction, ignoreCase));
            }
        }

        if (query instanceof QueryArgumentsAware) {
            ((QueryArgumentsAware) query).setArguments(argMap);
        }
    }

    /**
     * Populates arguments for the given query form the given map
     * @param targetClass Unused - kept for call-site/API compatibility with existing callers in
     * grails-data-hibernate5/7 and grails-data-mongodb
     * @param query The query
     * @param argMap The query arguments
     */
    public static void populateArgumentsForCriteria(@SuppressWarnings("unused") Class<?> targetClass, Query query, Map argMap) {
        populateArgumentsForCriteria(targetClass, query, argMap, null);
    }

    /**
     * Populates arguments for the given query from the given map, as
     * {@link #populateArgumentsForCriteria(Class, Query, Map)} does, for a query whose queried class has the
     * given alias. The {@code sort} argument and the keys of a sort map are validated as
     * {@link #validateSortProperty(PersistentEntity, String)} validates them, except that a key that starts
     * with an alias that is also the name of a property of the queried class, and that is not a path from
     * the queried class, is validated through the alias.
     *
     * @param targetClass Unused - kept for call-site/API compatibility with the other overload
     * @param query The query
     * @param argMap The query arguments
     * @param rootAlias The alias of the queried class in the query, or {@code null} when it has none
     */
    public static void populateArgumentsForCriteria(@SuppressWarnings("unused") Class<?> targetClass, Query query, Map argMap, String rootAlias) {
        if (argMap == null) {
            return;
        }

        Integer maxParam = null;
        Integer offsetParam = null;
        final ConversionService conversionService = query.getEntity().getMappingContext().getConversionService();
        if (argMap.containsKey(ARGUMENT_MAX)) {
            maxParam = conversionService.convert(argMap.get(ARGUMENT_MAX), Integer.class);
        }
        if (argMap.containsKey(ARGUMENT_OFFSET)) {
            offsetParam = conversionService.convert(argMap.get(ARGUMENT_OFFSET), Integer.class);
        }
        String orderParam = (String) argMap.get(ARGUMENT_ORDER);

        applyFetchAndCacheArguments(argMap,
                (associationName, fetchType) -> handleFetchType(query, associationName, fetchType),
                query::join,
                query::cache);
        if (argMap.containsKey(ARGUMENT_LOCK)) {
            query.lock(ClassUtils.getBooleanFromMap(ARGUMENT_LOCK, argMap));
        }

        final int max = maxParam == null ? -1 : maxParam;
        final int offset = offsetParam == null ? -1 : offsetParam;
        if (max > -1) {
            query.max(max);
        }
        if (offset > -1) {
            query.offset(offset);
        }
        Object sortObject = argMap.get(ARGUMENT_SORT);
        if (sortObject == null && orderParam != null) {
            PersistentEntity entity = query.getEntity();
            if (entity != null) {
                PersistentProperty identity = entity.getIdentity();
                if (identity != null) {
                    sortObject = identity.getName();
                } else {
                    PersistentProperty[] composite = entity.getCompositeIdentity();
                    if (composite != null && composite.length > 0) {
                        Map<String, String> sortMap = new LinkedHashMap<>();
                        for (PersistentProperty p : composite) {
                            sortMap.put(p.getName(), orderParam);
                        }
                        sortObject = sortMap;
                    }
                }
            }
        }
        boolean ignoreCase = !argMap.containsKey(ARGUMENT_IGNORE_CASE) || ClassUtils.getBooleanFromMap(ARGUMENT_IGNORE_CASE, argMap);

        if (sortObject instanceof CharSequence) {
            final String sort = sortObject.toString();
            addSimpleSort(query, sort, orderParam, ignoreCase, rootAlias);
        }
        else if (sortObject instanceof Map sortMap) {
            applySortForMap(query, sortMap, ignoreCase, rootAlias);
        }

        if (query instanceof QueryArgumentsAware) {
            ((QueryArgumentsAware) query).setArguments(argMap);
        }
    }

    /**
     * Shared by both {@code populateArgumentsForCriteria} overloads: applies the {@code fetch}/
     * {@code cache} argument-map entries via the caller-supplied handlers, since {@link Query} and
     * {@link BuildableCriteria} don't share a common supertype exposing {@code join}/{@code select}/
     * {@code cache}.
     *
     * @param argMap The query arguments
     * @param fetchHandler Applies a resolved {@link FetchType} to an association
     * @param joinHandler Applies an explicit {@link JoinType} to an association
     * @param cacheSetter Applies the {@code cache} argument, when present
     */
    private static void applyFetchAndCacheArguments(Map argMap, BiConsumer<String, FetchType> fetchHandler,
            BiConsumer<String, JoinType> joinHandler, Consumer<Boolean> cacheSetter) {
        Object fetchObj = argMap.get(ARGUMENT_FETCH);
        if (fetchObj instanceof Map fetch) {
            for (Object o : fetch.keySet()) {
                String associationName = (String) o;
                Object fetchValue = fetch.get(associationName);
                if (fetchValue instanceof FetchType fetchType) {
                    fetchHandler.accept(associationName, fetchType);
                }
                else if (fetchValue instanceof JoinType joinType) {
                    joinHandler.accept(associationName, joinType);
                }
                else {
                    fetchHandler.accept(associationName, getFetchMode(fetchValue));
                }
            }
        }

        if (argMap.containsKey(ARGUMENT_CACHE)) {
            cacheSetter.accept(ClassUtils.getBooleanFromMap(ARGUMENT_CACHE, argMap));
        }
    }

    /**
     * Applies sorting logic to the given query from the given map
     * @param query The query
     * @param sortMap The sort map
     * @param ignoreCase Whether toi ignore case
     */
    public static void applySortForMap(Query query, Map sortMap, boolean ignoreCase) {
        applySortForMap(query, sortMap, ignoreCase, null);
    }

    private static void applySortForMap(Query query, Map sortMap, boolean ignoreCase, String rootAlias) {
        for (Object key : sortMap.keySet()) {
            Object value = sortMap.get(key);
            String sort = key.toString();
            String order = value != null ? value.toString() : ORDER_ASC;

            addSimpleSort(query, sort, order, ignoreCase, rootAlias);
        }
    }

    /**
     * Retrieves the fetch mode for the specified instance; otherwise returns the default FetchMode.
     *
     * @param object The object, converted to a string
     * @return The FetchMode
     */
    public static FetchType getFetchMode(Object object) {
        String name = object != null ? object.toString() : "default";
        if (name.equalsIgnoreCase(FetchType.EAGER.toString()) || name.equalsIgnoreCase("join")) {
            return FetchType.EAGER;
        }
        return FetchType.LAZY;
    }

    /**
     * Applies the given detached criteria to the given query
     *
     * @param query The query
     * @param detachedCriteria The detached criteria
     */
    public static void applyDetachedCriteria(Query query, AbstractDetachedCriteria detachedCriteria) {
        if (detachedCriteria != null) {
            Map<String, FetchType> fetchStrategies = detachedCriteria.getFetchStrategies();
            for (Map.Entry<String, FetchType> entry : fetchStrategies.entrySet()) {
                String property = entry.getKey();
                JoinType supersededJoinType = (JoinType) detachedCriteria.getSupersededJoinTypes().get(property);
                if (supersededJoinType != null) {
                    // requested before the fetch mode below, which replaces it
                    query.join(property, supersededJoinType);
                }
                switch (entry.getValue()) {
                    case EAGER:
                        JoinType joinType = (JoinType) detachedCriteria.getJoinTypes().get(property);
                        if (joinType != null) {
                            query.join(property, joinType);
                        }
                        else {
                            query.join(property);
                        }
                        break;
                    case LAZY:
                        query.select(property);
                }
            }
            List<Query.Criterion> criteria = detachedCriteria.getCriteria();
            for (Query.Criterion criterion : criteria) {
                query.add(criterion);
            }
            List<Query.Projection> projections = detachedCriteria.getProjections();
            for (Query.Projection projection : projections) {
                query.projections().add(projection);
            }
            List<Query.Order> orders = detachedCriteria.getOrders();
            for (Query.Order order : orders) {
                query.order(order);
            }
        }
    }

    /**
     * Applies the given additional-criteria closure to the given query by building it through a
     * {@link CriteriaBuilder} for the query's entity/session.
     *
     * @param query The query
     * @param additionalCriteria The additional criteria closure, or null for a no-op
     */
    public static void applyAdditionalCriteria(Query query, Closure additionalCriteria) {
        if (additionalCriteria == null) {
            return;
        }

        CriteriaBuilder builder = new CriteriaBuilder(query.getEntity().getJavaClass(), query.getSession(), query);
        builder.build(additionalCriteria);
    }

    private static void handleFetchType(Query q, String associationName, FetchType fetchType) {
        switch (fetchType) {
            case LAZY:
                q.select(associationName);
                break;
            case EAGER:
                q.join(associationName);
        }
    }

    protected MethodExpression findMethodExpression(Class clazz, String expression) {
        return findMethodExpressionInternal(clazz, expression);
    }

    protected static MethodExpression findMethodExpression(String expression) {
        return findMethodExpressionInternal(null, expression);
    }

    private static MethodExpression findMethodExpressionInternal(final Class clazz, String expression) {
        MethodExpression me = null;
        final Matcher matcher = methodExpressinPattern.matcher(expression);
        Class methodExpressionClass = Equal.class;
        Constructor methodExpressionConstructor = null;
        String clause = methodExpressionClass.getSimpleName();
        if (matcher.find()) {
            clause = matcher.group(1);
            methodExpressionConstructor = methodExpressions.get(clause);
            if (methodExpressionConstructor != null) {
                methodExpressionClass = methodExpressionConstructor.getDeclaringClass();
            }
        }

        rejectTextAfterOperator(expression, methodExpressionClass.getSimpleName());
        String propertyName = calcPropertyName(expression, methodExpressionClass.getSimpleName());
        boolean negation = false;
        if (propertyName.endsWith(NOT)) {
            int i = propertyName.lastIndexOf(NOT);
            propertyName = propertyName.substring(0, i);
            negation = true;
        }

        if (!StringUtils.hasLength(propertyName)) {
            throw new IllegalArgumentException("No property name specified in clause: " + clause);
        }

        propertyName = NameUtils.decapitalizeFirstChar(propertyName);
        if (methodExpressionConstructor != null) {
            try {
                me = (MethodExpression) methodExpressionConstructor.newInstance(clazz, propertyName);
            } catch (Exception e) {
                // ignore
            }
        }
        if (me == null) {
            me = new Equal(clazz, propertyName);
        }
        if (negation) {
            final MethodExpression finalMe = me;
            return new MethodExpression(clazz, propertyName) {
                @Override
                public Query.Criterion createCriterion() {
                    return new Query.Negation().add(finalMe.createCriterion());
                }

                @Override
                public void setArguments(Object[] arguments) {
                    finalMe.setArguments(arguments);
                }

                @Override
                public void convertArguments(PersistentEntity persistentEntity) {
                    finalMe.convertArguments(persistentEntity);
                    propertyName = finalMe.getPropertyName();
                }

                @Override
                public int getArgumentsRequired() {
                    return finalMe.getArgumentsRequired();
                }

                @Override
                public Class<? extends MethodExpression> getExpressionType() {
                    return finalMe.getExpressionType();
                }

                @Override
                public Object[] getArguments() {
                    return finalMe.getArguments();
                }
            };
        }
        return me;
    }

    private static void handleFetchType(BuildableCriteria q, String associationName, FetchType fetchType) {
        switch (fetchType) {
            case LAZY:
                q.select(associationName);
                break;
            case EAGER:
                q.join(associationName);
        }
    }

    private static void resetMethodExpressionPattern() {
        String expressionPattern = DefaultGroovyMethods.join(methodExpressions.keySet(), "|");
        methodExpressinPattern = Pattern.compile("\\p{Upper}[\\p{Lower}\\d]+(" + expressionPattern + ")");
    }

    private static PersistentEntity resolvePersistentEntity(BuildableCriteria query) {
        if (query instanceof AbstractCriteriaBuilder) {
            return ((AbstractCriteriaBuilder) query).getPersistentEntity();
        }
        if (query instanceof AbstractDetachedCriteria) {
            return ((AbstractDetachedCriteria) query).getPersistentEntity();
        }
        return null;
    }

    /**
     * Rejects a sort key that is not shaped like a property path. When the entity is known and the
     * first segment names one of its persistent properties, every further segment must also resolve
     * through the mapping: associations and embedded components are traversed, and identity
     * properties, including the members of a composite identity, are recognised. A dotted key
     * whose first segment is not a persistent property is accepted on the shape check alone,
     * because criteria and where-query aliases such as {@code c1.name} are not persistent
     * properties; the underlying query implementation resolves them, or reports an unknown name,
     * itself. A bare name that is not a persistent property is rejected, since nothing else can be
     * sorted on by a single name.
     * <p>
     * This is the single check behind every entry point that accepts a caller-supplied
     * {@code sort} argument: {@code list()}, dynamic finders, where queries and criteria queries.
     * Query implementations that handle the argument themselves call it so that the same value
     * fails the same way everywhere.
     * <p>
     * The exception message deliberately omits the caller-supplied value: sort keys are commonly
     * taken straight from request parameters.
     *
     * @param entity the entity being queried, or {@code null} when it cannot be resolved
     * @param sort the requested sort property
     * @throws IllegalArgumentException if the sort key is malformed or does not resolve
     */
    public static void validateSortProperty(PersistentEntity entity, String sort) {
        if (!NameUtils.isValidPropertyPath(sort)) {
            throw new IllegalArgumentException(INVALID_SORT_PROPERTY);
        }
        if (entity == null) {
            return;
        }
        String[] segments = sort.split("\\.");
        PersistentProperty property = resolveProperty(entity, segments[0]);
        if (property == null) {
            if (segments.length == 1) {
                throw new IllegalArgumentException(INVALID_SORT_PROPERTY);
            }
            return;
        }
        for (int i = 1; i < segments.length; i++) {
            PersistentEntity associated = property instanceof Association ? ((Association) property).getAssociatedEntity() : null;
            if (associated == null) {
                throw new IllegalArgumentException(INVALID_SORT_PROPERTY);
            }
            property = resolveProperty(associated, segments[i]);
            if (property == null) {
                throw new IllegalArgumentException(INVALID_SORT_PROPERTY);
            }
        }
    }

    /**
     * Validates a caller-supplied sort key of a query that gives the queried class an alias, as
     * {@link #validateSortProperty(PersistentEntity, String)} does for a query without one.
     * <p>
     * The alias only matters when it is also the name of a property of the queried class, since that
     * check leaves a dotted key whose first segment is not a property to the query. A key that starts
     * with such an alias is read as a path from the queried class first, so the property keeps its
     * meaning, and only when it does not resolve as one is the alias stripped, once, and the rest of the
     * key validated as a path from the queried class. With the alias {@code author} for a book,
     * {@code author.name} is the name of the book's author either way, and {@code author.author.name} is
     * accepted as the same path through the alias. Every other key, including one that starts with an
     * alias that is not the name of a property, is validated as it is for a query without an alias.
     *
     * @param entity the entity being queried, or {@code null} when it cannot be resolved
     * @param sort the requested sort property
     * @param rootAlias the alias of the queried class in the query, or {@code null} when it has none
     * @throws IllegalArgumentException if the sort key is malformed or does not resolve
     */
    private static void validateSortProperty(PersistentEntity entity, String sort, String rootAlias) {
        if (!NameUtils.isValidPropertyPath(sort)) {
            throw new IllegalArgumentException(INVALID_SORT_PROPERTY);
        }
        if (entity != null && rootAlias != null && !rootAlias.isEmpty() && sort.startsWith(rootAlias + '.') &&
                resolveProperty(entity, rootAlias) != null && !isPropertyPath(entity, sort.split("\\."))) {
            validateSortProperty(entity, sort.substring(rootAlias.length() + 1));
            return;
        }
        validateSortProperty(entity, sort);
    }

    /**
     * Whether every segment of a path resolves, the first one against the entity and each later one
     * against the entity of the association before it, as {@link #validateSortProperty(PersistentEntity, String)}
     * requires of a path whose first segment is a property.
     */
    private static boolean isPropertyPath(PersistentEntity entity, String[] segments) {
        PersistentProperty property = resolveProperty(entity, segments[0]);
        for (int i = 1; property != null && i < segments.length; i++) {
            PersistentEntity associated = property instanceof Association ? ((Association) property).getAssociatedEntity() : null;
            property = associated != null ? resolveProperty(associated, segments[i]) : null;
        }
        return property != null;
    }

    /**
     * Resolves one path segment against an entity, including its identity property and the members
     * of a composite identity, which are not guaranteed to be reachable through
     * {@link PersistentEntity#getPropertyByName(String)}.
     */
    private static PersistentProperty resolveProperty(PersistentEntity entity, String name) {
        PersistentProperty property = entity.getPropertyByName(name);
        if (property != null) {
            return property;
        }
        PersistentProperty identity = entity.getIdentity();
        if (identity != null && name.equals(identity.getName())) {
            return identity;
        }
        PersistentProperty[] compositeIdentity = entity.getCompositeIdentity();
        if (compositeIdentity != null) {
            for (PersistentProperty candidate : compositeIdentity) {
                if (candidate != null && name.equals(candidate.getName())) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * Trims and accepts only {@code asc} or {@code desc}, case-insensitively. Blank and
     * {@code null} default to {@code asc}. The exception message omits the caller-supplied
     * value, which usually originates from request parameters.
     * <p>
     * Like {@link #validateSortProperty(PersistentEntity, String)}, this is shared by every entry
     * point that accepts an {@code order} argument, including {@code listOrderBy*} and criteria
     * queries, so a direction is never silently coerced on one path and rejected on another.
     *
     * @param direction the caller-supplied order argument
     * @return {@link #ORDER_ASC} or {@link #ORDER_DESC}
     * @throws IllegalArgumentException if the value is neither asc nor desc
     */
    public static String normalizeDirection(String direction) {
        String normalized = direction == null ? "" : direction.trim();
        if (normalized.isEmpty() || ORDER_ASC.equalsIgnoreCase(normalized)) {
            return ORDER_ASC;
        }
        if (ORDER_DESC.equalsIgnoreCase(normalized)) {
            return ORDER_DESC;
        }
        throw new IllegalArgumentException(INVALID_SORT_DIRECTION);
    }

    private static Query.Order buildOrder(String sort, String direction, boolean ignoreCase) {
        Query.Order order = ORDER_DESC.equals(normalizeDirection(direction)) ? Query.Order.desc(sort) : Query.Order.asc(sort);
        return ignoreCase ? order.ignoreCase() : order;
    }

    private static void addSimpleSort(Query q, String sort, String order, boolean ignoreCase, String rootAlias) {
        validateSortProperty(q.getEntity(), sort, rootAlias);
        q.order(buildOrder(sort, order, ignoreCase));
    }

    private void populateOperators(String[] operators) {
        for (int i = 0; i < operators.length; i++) {
            operatorPatterns[i] = Pattern.compile("(\\w+)(" + operators[i] + ")(\\p{Upper})(\\w+)");
        }
    }

    public static void configureQueryWithArguments(Class clazz, Query query, Object[] arguments) {
        if (arguments.length > 0 && arguments[0] instanceof Map<?, ?> argMap) {
            populateArgumentsForCriteria(clazz, query, argMap);
            return;
        }

        populateArgumentsForCriteria(clazz, query, Collections.emptyMap());
    }

    /**
     * The name of a property is followed by at most one operator, and nothing may follow the operator: text after it, for
     * example an {@code OrderBy} suffix, would otherwise be dropped and the finder would silently run without it.
     */
    private static void rejectTextAfterOperator(String expression, String clause) {
        if (clause == null || clause.equals(Equal.class.getSimpleName())) {
            return;
        }
        final int start = expression.indexOf(clause);
        if (start < 0) {
            return;
        }
        final String tail = expression.substring(start + clause.length());
        if (!tail.isEmpty()) {
            throw new IllegalArgumentException("Unexpected text [" + tail + "] after the [" + clause + "] operator in the dynamic finder expression [" +
                    expression + "]. A dynamic finder cannot sort by name: pass the sort and order arguments, for example [sort: 'name', order: 'desc'], or use listOrderBy*.");
        }
    }

    /**
     * An operator that joins two expressions needs one after it: {@code split} drops the empty text that follows a last
     * {@code And} or {@code Or}, so the finder would run as if the operator were not there; and an expression that ends with
     * the other operator would name a property that is not there.
     */
    private static void rejectTrailingOperator(String querySequence, String operator, String methodName) {
        if (querySequence.endsWith(operator)) {
            throw new IllegalArgumentException("The dynamic finder [" + methodName + "] ends with the [" + operator +
                    "] operator, and no expression follows it. Remove the operator or name the property after it.");
        }
    }

    /**
     * A finder joins its expressions with one operator: the other operator inside an expression, as in
     * {@code findByNameAndAgeOrTitle}, would name a property that is not there ({@code ageOrTitle}) and search it.
     * An entity that has a property of that name keeps the finder.
     */
    private void rejectMixedOperators(Class clazz, MethodExpression expression, String operatorInUse, String methodName) {
        for (int i = 0; i < DEFAULT_OPERATORS.length; i++) {
            if (DEFAULT_OPERATORS[i].equals(operatorInUse) ||
                    !(defaultOperationPatterns[i].matcher(expression.propertyName).find() || expression.propertyName.endsWith(DEFAULT_OPERATORS[i]))) {
                continue;
            }
            PersistentEntity entity = mappingContext.getPersistentEntity(clazz.getName());
            if (entity == null || entity.getPropertyByName(expression.propertyName) == null) {
                throw new IllegalArgumentException("The dynamic finder [" + methodName + "] joins its expressions with [" + operatorInUse +
                        "] and also has [" + DEFAULT_OPERATORS[i] + "] in the expression [" + expression.propertyName +
                        "], which is not a property. A finder takes one operator: use only And or only Or, or a where query.");
            }
        }
    }

    private static String calcPropertyName(String queryParameter, String clause) {
        String propName;
        if (clause != null && !clause.equals(Equal.class.getSimpleName())) {
            int i = queryParameter.indexOf(clause);
            propName = queryParameter.substring(0, i);
        }
        else {
            propName = queryParameter;
        }

        return propName;
    }

    /**
     * Initializes the arguments of the specified expression with the specified arguments.
     *
     * @param expression expression to initialize
     * @param arguments arguments to the expression
     */
    private void getInitializedExpression(MethodExpression expression, Object[] arguments) {
        // if (expression instanceof Equal && arguments.length == 1 && arguments[0] == null) { // logic moved directly to Equal.createCriterion
        //     expression = new IsNull(expression.propertyName);
        // } else {
        expression.setArguments(arguments);
        // }
    }

    @Override
    public boolean firstExpressionIsRequiredBoolean() {
        return firstExpressionIsRequiredBoolean;
    }

    @Override
    public Query.Junction getJunction(DynamicFinderInvocation invocation) {
        var criteria = invocation.getExpressions().stream().map(MethodExpression::createCriterion).collect(Collectors.toList());
        Query.Junction junction;
        if (OPERATOR_OR.equals(invocation.getOperator())) {
            if (firstExpressionIsRequiredBoolean()) {
                junction = new Query.Conjunction();
                junction.add(criteria.removeFirst());
                var disjunction = new Query.Disjunction();
                criteria.forEach(disjunction::add);
                junction.add(disjunction);
            }
            else {
                junction = new Query.Disjunction();
                criteria.forEach(junction::add);
            }
        }
        else {
            junction = new Query.Conjunction();
            criteria.forEach(junction::add);
        }
        return junction;
    }

    /**
     * Builds a query for the given invocation using this grammar's {@link #getJunction} and the
     * shared additional-criteria/detached-criteria/argument-map handling. This is the default,
     * {@code Session}-based query builder used by the synchronous single-result and list finders;
     * {@link CountFinder} builds its own query independently of this method.
     *
     * @param invocation The invocation
     * @param session The session
     * @return The built query
     */
    public Query buildQuery(DynamicFinderInvocation invocation, Session session) {
        final Class<?> clazz = invocation.getJavaClass();
        var query = session.createQuery(clazz);
        applyAdditionalCriteria(query, invocation.getCriteria());
        applyDetachedCriteria(query, invocation.getDetachedCriteria());
        configureQueryWithArguments(clazz, query, invocation.getArguments());
        query.add(getJunction(invocation));
        return query;
    }
}
