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

package org.grails.datastore.bson.query;

import java.net.URI;
import java.net.URL;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Currency;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.codehaus.groovy.runtime.NullObject;

import org.bson.BsonReader;
import org.bson.BsonType;
import org.bson.Document;
import org.bson.codecs.EncoderContext;
import org.bson.codecs.configuration.CodecRegistry;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.dao.InvalidDataAccessResourceUsageException;

import grails.gorm.DetachedCriteria;
import org.grails.datastore.bson.codecs.CodecCustomTypeMarshaller;
import org.grails.datastore.mapping.config.Property;
import org.grails.datastore.mapping.core.Session;
import org.grails.datastore.mapping.engine.internal.MappingUtils;
import org.grails.datastore.mapping.engine.types.CustomTypeMarshaller;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentEntity;
import org.grails.datastore.mapping.model.PersistentProperty;
import org.grails.datastore.mapping.model.types.Association;
import org.grails.datastore.mapping.model.types.Basic;
import org.grails.datastore.mapping.model.types.Custom;
import org.grails.datastore.mapping.model.types.Embedded;
import org.grails.datastore.mapping.model.types.EmbeddedCollection;
import org.grails.datastore.mapping.model.types.ManyToMany;
import org.grails.datastore.mapping.model.types.ToMany;
import org.grails.datastore.mapping.model.types.ToOne;
import org.grails.datastore.mapping.proxy.ProxyHandler;
import org.grails.datastore.mapping.query.Query;
import org.grails.datastore.mapping.reflect.EntityReflector;

/**
 * A base class for Query implementations that create BSON queries based on MongoDB query format. See https://docs.mongodb.com/manual/tutorial/query-documents/
 *
 * @author Graeme Rocher
 * @since 6.0
 */
public abstract class BsonQuery extends Query {
    public static final String PROJECT_OPERATOR = "$project";
    public static final String SORT_OPERATOR = "$sort";
    public static final String IN_OPERATOR = "$in";
    public static final String OR_OPERATOR = "$or";
    public static final String AND_OPERATOR = "$and";
    public static final String GTE_OPERATOR = "$gte";
    public static final String LTE_OPERATOR = "$lte";
    public static final String GT_OPERATOR = "$gt";
    public static final String LT_OPERATOR = "$lt";
    public static final String NE_OPERATOR = "$ne";
    public static final String EQ_OPERATOR = "$eq";
    public static final String NIN_OPERATOR = "$nin";
    public static final String REGEX_OPERATOR = "$regex";
    public static final String MATCH_OPERATOR = "$match";
    public static final String AVERAGE_OPERATOR = "$avg";
    public static final String GROUP_OPERATOR = "$group";
    public static final String SUM_OPERATOR = "$sum";
    public static final String MIN_OPERATOR = "$min";
    public static final String MAX_OPERATOR = "$max";
    public static final String SIZE_OPERATOR = "$size";
    public static final String NOT_OPERATOR = "$not";
    public static final String NOR_OPERATOR = "$nor";
    public static final String EXISTS_OPERATOR = "$exists";
    public static final String WHERE_OPERATOR = "$where";
    public static final EncoderContext ENCODER_CONTEXT = EncoderContext.builder().build();
    public static final String ID_REFERENCE_SUFFIX = ".$id";

    private static final String THIS_PREFIX = "this.";
    /** Matches MongoDB's own document nesting limit, so no value the server would accept is refused. */
    private static final int MAX_CRITERION_VALUE_DEPTH = 100;
    private static final Logger LOG = LoggerFactory.getLogger(BsonQuery.class);
    // what has been logged, which the properties of a mapping bound, and which goes when the mapping does
    private static final Map<MappingContext, Set<String>> WARNED = Collections.synchronizedMap(new WeakHashMap<>());
    protected static Map<Class, QueryHandler> queryHandlers = new HashMap<>();
    protected static Map<String, OperatorHandler> operatorHandlers = new HashMap<>();
    protected static Map<Class, ProjectionHandler> groupByProjectionHandlers = new HashMap<>();

    protected static Map<Class, ProjectionHandler> projectProjectionHandlers = new HashMap<>();

    /**
     * Criterion types whose values are shapes or nested queries by design and are therefore not
     * subject to {@link #validateCriterionValues(Criterion, PersistentEntity)}. Subclasses register
     * their own exemptions here, the same way they register query handlers.
     */
    protected static final Set<Class<? extends Criterion>> VALUE_VALIDATION_EXEMPT_CRITERIA = new HashSet<>();

    static {
        VALUE_VALIDATION_EXEMPT_CRITERIA.add(SubqueryCriterion.class);

        queryHandlers.put(IdEquals.class, new QueryHandler<IdEquals>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, IdEquals criterion, Document query, PersistentEntity entity) {
                MappingContext mappingContext = entity.getMappingContext();
                PersistentProperty identity = entity.getIdentity();
                Object value = criterion.getValue();
                Object converted = mappingContext.getConversionService().convert(value, identity.getType());
                Property mappedForm = identity.getMapping().getMappedForm();
                String targetProperty = mappedForm.getTargetName();
                if (targetProperty == null) {
                    targetProperty = identity.getName();
                }
                query.put(targetProperty, converted);
            }
        });

        queryHandlers.put(Equals.class, new QueryHandler<Equals>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, Equals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                PersistentProperty persistentProperty = entity.getPropertyByName(criterion.getProperty());
                Object value;
                if ((persistentProperty instanceof Embedded) && criterion.getValue() != null) {
                    value = queryEncoder.encode((Embedded) persistentProperty, criterion.getValue());
                } else {
                    value = criterion.getValue();
                }
                if (value instanceof Pattern) {
                    Pattern pattern = (Pattern) value;
                    query.put(propertyName, new Document(REGEX_OPERATOR, pattern.toString()));
                } else {
                    query.put(propertyName, value);
                }
            }
        });

        queryHandlers.put(IsNull.class, new QueryHandler<IsNull>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, IsNull criterion, Document query, PersistentEntity entity) {
                queryHandlers.get(Equals.class).handle(queryEncoder, new Equals(criterion.getProperty(), null), query, entity);
            }
        });
        queryHandlers.put(IsNotNull.class, new QueryHandler<IsNotNull>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, IsNotNull criterion, Document query, PersistentEntity entity) {
                queryHandlers.get(NotEquals.class).handle(queryEncoder, new NotEquals(criterion.getProperty(), null), query, entity);
            }
        });
        queryHandlers.put(EqualsProperty.class, new QueryHandler<EqualsProperty>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, EqualsProperty criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                String otherPropertyName = getPropertyName(entity, criterion.getOtherProperty());
                addWherePropertyComparison(query, propertyName, otherPropertyName, "==");
            }
        });
        queryHandlers.put(NotEqualsProperty.class, new QueryHandler<NotEqualsProperty>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, NotEqualsProperty criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                String otherPropertyName = getPropertyName(entity, criterion.getOtherProperty());
                addWherePropertyComparison(query, propertyName, otherPropertyName, "!=");
            }
        });
        queryHandlers.put(GreaterThanProperty.class, new QueryHandler<GreaterThanProperty>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, GreaterThanProperty criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                String otherPropertyName = getPropertyName(entity, criterion.getOtherProperty());
                addWherePropertyComparison(query, propertyName, otherPropertyName, ">");
            }
        });
        queryHandlers.put(LessThanProperty.class, new QueryHandler<LessThanProperty>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, LessThanProperty criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                String otherPropertyName = getPropertyName(entity, criterion.getOtherProperty());
                addWherePropertyComparison(query, propertyName, otherPropertyName, "<");
            }
        });
        queryHandlers.put(GreaterThanEqualsProperty.class, new QueryHandler<GreaterThanEqualsProperty>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, GreaterThanEqualsProperty criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                String otherPropertyName = getPropertyName(entity, criterion.getOtherProperty());
                addWherePropertyComparison(query, propertyName, otherPropertyName, ">=");
            }
        });
        queryHandlers.put(LessThanEqualsProperty.class, new QueryHandler<LessThanEqualsProperty>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, LessThanEqualsProperty criterion, Document query, PersistentEntity entity) {

                String propertyName = getPropertyName(entity, criterion);
                String otherPropertyName = getPropertyName(entity, criterion.getOtherProperty());
                addWherePropertyComparison(query, propertyName, otherPropertyName, "<=");
            }
        });

        queryHandlers.put(NotEquals.class, new QueryHandler<NotEquals>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, NotEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document notEqualQuery = getOrCreatePropertyQuery(query, propertyName);
                notEqualQuery.put(NE_OPERATOR, criterion.getValue());

                query.put(propertyName, notEqualQuery);
            }
        });

        queryHandlers.put(Like.class, new QueryHandler<Like>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, Like like, Document query, PersistentEntity entity) {
                handleLike(entity, like, query, true);
            }
        });

        queryHandlers.put(ILike.class, new QueryHandler<ILike>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, ILike like, Document query, PersistentEntity entity) {
                handleLike(entity, like, query, false);
            }
        });

        queryHandlers.put(RLike.class, new QueryHandler<RLike>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, RLike like, Document query, PersistentEntity entity) {
                Object value = like.getValue();
                if (value == null) value = "null";
                final String expr = value.toString();
                Pattern regex = Pattern.compile(expr);
                String propertyName = getPropertyName(entity, like);
                query.put(propertyName, regex);
            }
        });

        queryHandlers.put(In.class, new QueryHandler<In>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, In in, Document query, PersistentEntity entity) {
                Document inQuery = new Document();
                List values = getInListQueryValues(entity, in);
                inQuery.put(IN_OPERATOR, values);
                String propertyName = getPropertyName(entity, in);
                query.put(propertyName, inQuery);
            }
        });

        queryHandlers.put(Between.class, new QueryHandler<Between>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, Between between, Document query, PersistentEntity entity) {
                Document betweenQuery = new Document();
                betweenQuery.put(GTE_OPERATOR, between.getFrom());
                betweenQuery.put(LTE_OPERATOR, between.getTo());
                String propertyName = getPropertyName(entity, between);
                query.put(propertyName, betweenQuery);
            }
        });

        queryHandlers.put(GreaterThan.class, new QueryHandler<GreaterThan>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, GreaterThan criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document greaterThanQuery = getOrCreatePropertyQuery(query, propertyName);
                greaterThanQuery.put(GT_OPERATOR, criterion.getValue());

                query.put(propertyName, greaterThanQuery);
            }
        });

        queryHandlers.put(GreaterThanEquals.class, new QueryHandler<GreaterThanEquals>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, GreaterThanEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document greaterThanQuery = getOrCreatePropertyQuery(query, propertyName);
                greaterThanQuery.put(GTE_OPERATOR, criterion.getValue());

                query.put(propertyName, greaterThanQuery);
            }
        });

        queryHandlers.put(LessThan.class, new QueryHandler<LessThan>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, LessThan criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document lessThanQuery = getOrCreatePropertyQuery(query, propertyName);
                lessThanQuery.put(LT_OPERATOR, criterion.getValue());

                query.put(propertyName, lessThanQuery);
            }
        });

        queryHandlers.put(LessThanEquals.class, new QueryHandler<LessThanEquals>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, LessThanEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document lessThanQuery = getOrCreatePropertyQuery(query, propertyName);
                lessThanQuery.put(LTE_OPERATOR, criterion.getValue());

                query.put(propertyName, lessThanQuery);
            }
        });

        queryHandlers.put(Conjunction.class, new QueryHandler<Conjunction>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, Conjunction criterion, Document query, PersistentEntity entity) {
                populateBsonQuery(queryEncoder, query, criterion, entity);
            }
        });

        queryHandlers.put(Negation.class, new QueryHandler<Negation>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, Negation criteria, Document query, PersistentEntity entity) {
                List nor = new ArrayList();
                query.put(NOR_OPERATOR, nor);
                for (Criterion criterion : criteria.getCriteria()) {
                    Document negatedQuery = new Document();
                    nor.add(negatedQuery);
                    if (criterion instanceof PropertyCriterion) {
                        PropertyCriterion pc = (PropertyCriterion) criterion;
                        PersistentProperty property = entity.getPropertyByName(pc.getProperty());
                        if (property instanceof Custom) {
                            CustomTypeMarshaller customTypeMarshaller = ((Custom) property).getCustomTypeMarshaller();
                            customTypeMarshaller.query(property, pc, query);
                            continue;
                        }
                    }

                    final QueryHandler queryHandler = queryHandlers.get(criterion.getClass());
                    if (queryHandler != null) {
                        queryHandler.handle(queryEncoder, criterion, negatedQuery, entity);
                    } else {
                        throw new UnsupportedOperationException("Query of type " + criterion.getClass().getSimpleName() + " cannot be negated");
                    }
                }
            }
        });

        queryHandlers.put(Disjunction.class, new QueryHandler<Disjunction>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, Disjunction criterion, Document query, PersistentEntity entity) {
                populateBsonQuery(queryEncoder, query, criterion, entity);
            }
        });

        queryHandlers.put(SizeEquals.class, new QueryHandler<SizeEquals>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, SizeEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document sizeEqualsQuery = getOrCreatePropertyQuery(query, propertyName);
                sizeEqualsQuery.put(SIZE_OPERATOR, getNumber(criterion));

                query.put(propertyName, sizeEqualsQuery);
            }
        });

        queryHandlers.put(SizeNotEquals.class, new QueryHandler<SizeNotEquals>() {
            public void handle(EmbeddedQueryEncoder queryEncoder, SizeNotEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Document sizeNotEqualsQuery = getOrCreatePropertyQuery(query, propertyName);
                sizeNotEqualsQuery.put(NOT_OPERATOR, new Document(SIZE_OPERATOR, getNumber(criterion)));

                query.put(propertyName, sizeNotEqualsQuery);
            }
        });

        queryHandlers.put(SizeGreaterThan.class, new QueryHandler<SizeGreaterThan>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, SizeGreaterThan criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Integer greaterThanValue = getNumber(criterion);

                query.put(propertyName + '.' + greaterThanValue, new Document(EXISTS_OPERATOR, true));
            }
        });

        queryHandlers.put(SizeLessThan.class, new QueryHandler<SizeLessThan>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, SizeLessThan criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Integer lessThanValue = getNumber(criterion);

                query.put(propertyName + '.' + (lessThanValue - 1), new Document(EXISTS_OPERATOR, 0));
            }
        });

        queryHandlers.put(SizeLessThanEquals.class, new QueryHandler<SizeLessThanEquals>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, SizeLessThanEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Integer lessThanValue = getNumber(criterion);

                query.put(propertyName + '.' + lessThanValue, new Document(EXISTS_OPERATOR, 0));
            }
        });

        queryHandlers.put(SizeGreaterThanEquals.class, new QueryHandler<SizeGreaterThanEquals>() {
            @SuppressWarnings("unchecked")
            public void handle(EmbeddedQueryEncoder queryEncoder, SizeGreaterThanEquals criterion, Document query, PersistentEntity entity) {
                String propertyName = getPropertyName(entity, criterion);
                Integer greaterThanValue = getNumber(criterion);

                query.put(propertyName + '.' + (greaterThanValue - 1), new Document(EXISTS_OPERATOR, true));
            }
        });

        operatorHandlers.put(GT_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null && !(value instanceof NullObject)) {
                    criteria.add(new Query.GreaterThan(attributeName, value));
                }
            }
        });

        operatorHandlers.put(GTE_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null && !(value instanceof NullObject)) {
                    criteria.add(new Query.GreaterThanEquals(attributeName, value));
                }
            }
        });

        operatorHandlers.put(LT_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null && !(value instanceof NullObject)) {
                    criteria.add(new Query.LessThan(attributeName, value));
                }
            }
        });
        operatorHandlers.put(LTE_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null && !(value instanceof NullObject)) {
                    criteria.add(new Query.LessThanEquals(attributeName, value));
                }
            }
        });
        operatorHandlers.put(NE_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null && !(value instanceof NullObject)) {
                    criteria.add(new Query.NotEquals(attributeName, value));
                }
            }
        });
        operatorHandlers.put(EQ_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null) {
                    criteria.add(new Query.Equals(attributeName, value));
                }
            }
        });

        operatorHandlers.put(REGEX_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value != null && !(value instanceof NullObject)) {
                    criteria.add(new Query.RLike(attributeName, value.toString()));
                }
            }
        });

        operatorHandlers.put(OR_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Disjunction disjunction = new Disjunction();
                criteria.add(disjunction);

                queryReader.readStartArray();
                BsonType bsonType = queryReader.readBsonType();
                parseJunctionDocuments(disjunction, attributeName, queryReader, bsonType);
                queryReader.readEndArray();
            }
        });

        operatorHandlers.put(IN_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                List values = readArrayOfValues(queryReader);
                criteria.add(new Query.In(attributeName, values));
            }
        });

        operatorHandlers.put(NIN_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Negation negation = new Negation();
                List values = readArrayOfValues(queryReader);
                negation.add(new Query.In(attributeName, values));
                criteria.add(negation);
            }
        });

        operatorHandlers.put(NOT_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Negation negation = new Negation();
                criteria.add(negation);

                queryReader.readStartArray();
                BsonType bsonType = queryReader.readBsonType();
                parseJunctionDocuments(negation, attributeName, queryReader, bsonType);
                queryReader.readEndArray();
            }
        });

        operatorHandlers.put(AND_OPERATOR, new OperatorHandler() {
            @Override
            public void handle(Junction criteria, String attributeName, BsonReader queryReader) {
                Conjunction conj = new Conjunction();
                criteria.add(conj);

                queryReader.readStartArray();
                BsonType bsonType = queryReader.readBsonType();
                parseJunctionDocuments(conj, attributeName, queryReader, bsonType);
                queryReader.readEndArray();
            }
        });
    }

    private static List readArrayOfValues(BsonReader queryReader) {
        List values = new ArrayList();
        BsonType bsonType = queryReader.getCurrentBsonType();
        if (bsonType == BsonType.ARRAY) {
            queryReader.readStartArray();
            bsonType = queryReader.readBsonType();
            while (bsonType != BsonType.END_OF_DOCUMENT) {
                Object value = readBsonValue(queryReader, queryReader.getCurrentBsonType());
                if (value instanceof NullObject) {
                    value = null;
                }
                values.add(value);
                bsonType = queryReader.readBsonType();
            }

            queryReader.readEndArray();
        }
        return values;
    }

    private static void parseJunctionDocuments(Junction junction, String attributeName, BsonReader queryReader, BsonType bsonType) {
        while (bsonType != BsonType.END_OF_DOCUMENT) {
            if (bsonType == BsonType.DOCUMENT) {
                parseQueryAttributeValue(queryReader, bsonType, attributeName, junction);
            }
            else {
                queryReader.skipValue();
            }
            bsonType = queryReader.readBsonType();
        }
    }

    protected BsonQuery(Session session, PersistentEntity entity) {
        super(session, entity);
    }

    protected BsonQuery(PersistentEntity entity) {
        super(null, entity);
    }

    /**
     * Creates a new query for the given registry, entity and criteria
     *
     * @param registry The registry
     * @param entity   The entity
     * @param criteria The criteria
     * @return The query
     */
    public static Document createBsonQuery(CodecRegistry registry, PersistentEntity entity, List<Criterion> criteria) {
        Conjunction junction = new Conjunction(criteria);
        return createBsonQuery(registry, entity, junction);
    }

    /**
     * Creates a new query for the given registry, entity and criteria
     *
     * @param registry The registry
     * @param entity   The entity
     * @param junction The junction
     * @return The query
     */
    public static Document createBsonQuery(CodecRegistry registry, PersistentEntity entity, Junction junction) {
        EmbeddedQueryEncoder embeddedQueryEncoder = new CodecRegistryEmbeddedQueryEncoder(registry);
        Document query = new Document();
        if (junction instanceof Conjunction) {
            populateBsonQuery(embeddedQueryEncoder, query, junction.getCriteria(), entity);
        }
        else {
            populateBsonQuery(embeddedQueryEncoder, query, junction, entity);
        }
        return query;
    }

    /**
     * Parse a query from a BsonReader into a DetachedCriteria
     *
     * @param type        The entity type
     * @param queryReader The query reader
     * @param <T>         The entity concrete type
     * @return A {@link DetachedCriteria}
     */
    public static <T> DetachedCriteria<T> parse(Class<T> type, BsonReader queryReader) {
        queryReader.readStartDocument();
        BsonType bsonType = queryReader.getCurrentBsonType();
        DetachedCriteria<T> criteria = new DetachedCriteria<>(type);
        Query.Junction junction = new Query.Conjunction();

        if (bsonType != BsonType.END_OF_DOCUMENT) {
            String attributeName = queryReader.readName();
            boolean isJunction = false;
            switch (attributeName) {
                case OR_OPERATOR:
                    junction = new Disjunction();
                    isJunction = true;
                    break;
                case NOT_OPERATOR:
                    junction = new Negation();
                    isJunction = true;
                    break;
                case AND_OPERATOR:
                    junction = new Conjunction();
                    isJunction = true;
                    break;
                default:
                    parseQueryAttributeValue(queryReader, queryReader.getCurrentBsonType(), attributeName, junction);
                    bsonType = queryReader.readBsonType();
                    break;
            }

            criteria.add(junction);

            if (isJunction) {
                queryReader.readStartArray();
                bsonType = queryReader.readBsonType();
                while (bsonType != BsonType.END_OF_DOCUMENT) {
                    if (bsonType == BsonType.DOCUMENT) {
                        parseQueryAttributeValue(queryReader, queryReader.getCurrentBsonType(), attributeName, junction);
                    }
                    else {
                        queryReader.skipValue();
                    }
                    bsonType = queryReader.readBsonType();
                }
                queryReader.readEndArray();
            }
            else {
                while (bsonType != BsonType.END_OF_DOCUMENT) {
                    attributeName = queryReader.readName();
                    bsonType = queryReader.getCurrentBsonType();
                    parseQueryAttributeValue(queryReader, bsonType, attributeName, junction);
                    bsonType = queryReader.readBsonType();
                }
            }

        }

        return criteria;
    }

    private static BsonType parseQueryAttributeValue(BsonReader queryReader, BsonType bsonType, String attributeName, Junction junction) {
        if (bsonType == BsonType.DOCUMENT) {
            queryReader.readStartDocument();
            bsonType = queryReader.getCurrentBsonType();
            while (bsonType != BsonType.END_OF_DOCUMENT) {
                String operator = queryReader.readName();
                OperatorHandler operatorHandler = operatorHandlers.get(operator);
                if (operatorHandler != null) {
                    operatorHandler.handle(junction, attributeName, queryReader);
                }
                else {
                    parseQueryAttributeValue(queryReader, queryReader.getCurrentBsonType(), operator, junction);
                }
                bsonType = queryReader.readBsonType();
            }
            queryReader.readEndDocument();
        } else {
            Object value = readBsonValue(queryReader, bsonType);
            if (value != null) {
                if (value instanceof NullObject) {
                    junction.add(new IsNull(attributeName));
                }
                else {
                    junction.add(new Equals(attributeName, value));
                }
            }
        }
        return bsonType;
    }

    protected static Object readBsonValue(BsonReader queryReader, BsonType bsonType) {
        Object value = null;
        switch (bsonType) {
            case STRING:
                value = queryReader.readString();
                break;
            case INT32:
                value = queryReader.readInt32();
                break;
            case INT64:
                value = queryReader.readInt64();
                break;
            case BOOLEAN:
                value = queryReader.readBoolean();
                break;
            case DOUBLE:
                value = queryReader.readDouble();
                break;
            case BINARY:
                value = queryReader.readBinaryData().getData();
                break;
            case REGULAR_EXPRESSION:
                value = queryReader.readRegularExpression().getPattern();
                break;
            case DATE_TIME:
                value = new Date(queryReader.readDateTime());
                break;
            case OBJECT_ID:
                value = queryReader.readObjectId();
                break;
            case NULL:
                value = NullObject.getNullObject();
                break;
            default:
                queryReader.skipValue();

        }
        return value;
    }

    protected static String getPropertyName(PersistentEntity entity, PropertyNameCriterion criterion) {
        String propertyName = criterion.getProperty();
        return getPropertyName(entity, propertyName);
    }

    /**
     * A name such as {@code team.name} is a property of the associated entity, which is a join. MongoDB does not join, so
     * the name is read as a field of this document. When no document stores such a field the query matches nothing, or
     * everything, which is logged once for each association and property. A name whose next segment is not a property or
     * the identity of the associated entity, or that goes through a map or a collection of basic values, is not checked,
     * and neither is one that reaches a field the document can store, as {@link #storesFieldAt} tells. The check only
     * logs, so a failure of it does not fail the query.
     */
    private static void warnPropertyOfAssociation(PersistentEntity entity, String propertyName) {
        int dot = propertyName == null ? -1 : propertyName.indexOf('.');
        if (dot > 0 && LOG.isWarnEnabled()) {
            try {
                warnUnstoredProperty(entity, propertyName.substring(0, dot), propertyName.substring(dot + 1));
            }
            catch (RuntimeException e) {
                LOG.debug("A dotted name in a query of [{}] could not be checked", entity.getName(), e);
            }
        }
    }

    private static void warnUnstoredProperty(PersistentEntity entity, String firstSegment, String rest) {
        PersistentProperty first = entity.getPropertyByName(firstSegment);
        if (!isEntityAssociation(first)) {
            return;
        }
        Association association = (Association) first;
        PersistentEntity associated = association.getAssociatedEntity();
        if (associated == null) {
            return;
        }
        int next = rest.indexOf('.');
        String segment = next > 0 ? rest.substring(0, next) : rest;
        boolean ofAssociated = associated.getPropertyByName(segment) != null ||
                associated.getIdentity() != null && associated.isIdentityName(segment);
        // only the two names that the mapping declares are logged, never the rest of what the caller passed
        String name = firstSegment + "." + segment;
        if (ofAssociated && !isStoredField(entity, firstSegment, segment) &&
                WARNED.computeIfAbsent(entity.getMappingContext(), key -> ConcurrentHashMap.newKeySet())
                        .add(entity.getName() + ' ' + name)) {
            LOG.warn("Query of [{}] on [{}], a property of the association [{}]: MongoDB does not join, so the name is read " +
                    "as a field of this document. If no document stores it, eq matches nothing, ne and isNull match every " +
                    "document (deleteAll and updateAll then change them all) and a sort has no effect; with a null value eq " +
                    "matches every document and ne none. {} This is logged once.",
                    entity.getName(), name, firstSegment, adviceFor(association));
        }
    }

    private static String adviceFor(Association association) {
        if (association instanceof ToOne ? ((ToOne) association).isForeignKeyInChild() : !isStoredInThisDocument(association)) {
            return "The association is stored on the associated entity, not on this one: query that entity and find this one from it.";
        }
        String name = association.getName();
        String field = MappingUtils.getTargetKey(association);
        boolean renamedCollection = association instanceof ToMany && !name.equals(field);
        if (association instanceof ToMany && isStoredAsReference(association)) {
            String advice = "To restrict by the associated instance, use its identifier, as in eq('" +
                    (renamedCollection ? field : name) + ".$id', id)";
            return renamedCollection ? advice + ", or eq('" + name + ".$id', id) with the 'mapping' engine." : advice + ".";
        }
        String advice = "To restrict by the associated instance, query the association itself, as in eq('" + name + "', value).";
        return renamedCollection ? advice + " The 'mapping' engine stores this collection as '" + name + "' and reads it as '" +
                field + "', so there only a position can be queried, as in eq('" + name + ".0', id), which matches the first element only." : advice;
    }

    /**
     * A subclass can declare the property that stores the field, and a query of this entity reads the documents of its
     * subclasses too.
     */
    private static boolean isStoredField(PersistentEntity entity, String field, String segment) {
        if (storesFieldAt(entity, field, segment)) {
            return true;
        }
        for (PersistentEntity child : entity.getMappingContext().getChildEntities(entity)) {
            if (storesFieldAt(child, field, segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether what this document stores under {@code field} can have a field {@code segment}. An association stored in this
     * document has an element, such as {@code teams.0}, when it is a collection, the parts {@code $id}, {@code $ref} and
     * {@code $db} when it is a reference, and otherwise the fields of its identifier when that is a document. Another
     * property can also be stored under the name of the queried association, such as an embedded value.
     */
    private static boolean storesFieldAt(PersistentEntity entity, String field, String segment) {
        boolean index = isIndex(segment);
        for (PersistentProperty property : entity.getPersistentProperties()) {
            boolean storedAsField = field.equals(MappingUtils.getTargetKey(property));
            if (isEntityAssociation(property)) {
                // the legacy engine stores a collection under the name of the property, whatever field the mapping gives it
                if ((storedAsField || property instanceof ToMany && field.equals(property.getName())) &&
                        isStoredInThisDocument(property)) {
                    if (index && property instanceof ToMany) {
                        return true;
                    }
                    if (isStoredAsReference(property) ? isReferencePart(segment) : identifierCanHaveFields((Association) property)) {
                        return true;
                    }
                }
            }
            else if (storedAsField && canHoldField(property, segment)) {
                return true;
            }
        }
        return false;
    }

    private static boolean identifierCanHaveFields(Association association) {
        PersistentProperty identity = association.getAssociatedEntity().getIdentity();
        return identity != null && canBeDocument(identity.getType());
    }

    private static boolean isEntityAssociation(PersistentProperty property) {
        return property instanceof Association && !(property instanceof Embedded) && !(property instanceof EmbeddedCollection) &&
                !(property instanceof Basic);
    }

    private static boolean isStoredInThisDocument(PersistentProperty property) {
        if (property instanceof ToOne) {
            return !((ToOne) property).isForeignKeyInChild();
        }
        return property instanceof ManyToMany || !((Association) property).isBidirectional();
    }

    private static boolean isReferencePart(String segment) {
        return "$id".equals(segment) || "$ref".equals(segment) || "$db".equals(segment);
    }

    private static boolean isStoredAsReference(PersistentProperty property) {
        Property mapped = property.getMapping().getMappedForm();
        return mapped != null && mapped.isReference();
    }

    private static boolean canHoldField(PersistentProperty property, String segment) {
        if (property instanceof Embedded) {
            return declaresField(((Embedded) property).getAssociatedEntity(), segment);
        }
        if (property instanceof EmbeddedCollection) {
            return isIndex(segment) || Map.class.isAssignableFrom(property.getType()) ||
                    declaresField(((EmbeddedCollection) property).getAssociatedEntity(), segment);
        }
        if (property instanceof Basic) {
            Basic<?> basic = (Basic<?>) property;
            return isIndex(segment) || Map.class.isAssignableFrom(property.getType()) ||
                    basic.getCustomTypeMarshaller() != null || canBeDocument(basic.getComponentType());
        }
        if (property instanceof Association) {
            return false;
        }
        if (property instanceof Custom) {
            CustomTypeMarshaller marshaller = ((Custom) property).getCustomTypeMarshaller();
            // a codec writes what its type holds, the marshaller of every enum writes one value, and any other decides itself
            if (!(marshaller instanceof CodecCustomTypeMarshaller)) {
                return marshaller.getTargetType() != Enum.class;
            }
        }
        return canBeDocument(property.getType());
    }

    private static boolean declaresField(PersistentEntity embedded, String segment) {
        if (embedded == null) {
            return true;
        }
        for (PersistentProperty property : embedded.getPersistentProperties()) {
            if (segment.equals(MappingUtils.getTargetKey(property))) {
                return true;
            }
        }
        for (PersistentEntity child : embedded.getMappingContext().getChildEntities(embedded)) {
            if (declaresField(child, segment)) {
                return true;
            }
        }
        return false;
    }

    private static boolean canBeDocument(Class<?> type) {
        return !(type.isPrimitive() || type.isEnum() || type == byte[].class || type == Boolean.class ||
                type == Character.class || type == ObjectId.class || type == Binary.class || type == UUID.class ||
                type == Locale.class || type == Currency.class || type == URL.class || type == URI.class ||
                Number.class.isAssignableFrom(type) || CharSequence.class.isAssignableFrom(type) ||
                Date.class.isAssignableFrom(type) || Temporal.class.isAssignableFrom(type) ||
                Calendar.class.isAssignableFrom(type) || TimeZone.class.isAssignableFrom(type));
    }

    private static boolean isIndex(String segment) {
        return !segment.isEmpty() && segment.chars().allMatch(Character::isDigit);
    }

    protected static String getPropertyName(PersistentEntity entity, String propertyName) {
        if (entity.isIdentityName(propertyName)) {
            String targetIdentityName = entity.getIdentity().getMapping().getMappedForm().getTargetName();
            if (targetIdentityName != null) {
                propertyName = targetIdentityName;
            }
        } else {
            PersistentProperty property = entity.getPropertyByName(propertyName);
            if (property != null) {
                propertyName = MappingUtils.getTargetKey(property);
                if (property instanceof ToOne && !(property instanceof Embedded)) {
                    ToOne association = (ToOne) property;
                    Property attr = association.getMapping().getMappedForm();
                    boolean isReference = attr == null || attr.isReference();
                    if (isReference) {
                        propertyName = propertyName + ID_REFERENCE_SUFFIX;
                    }
                }
            } else {
                warnPropertyOfAssociation(entity, propertyName);
            }
        }

        return propertyName;
    }

    private static void addWherePropertyComparison(Document query, String propertyName, String otherPropertyName, String operator) {
        query.put(WHERE_OPERATOR, new StringBuilder(THIS_PREFIX).append(propertyName).append(operator).append(THIS_PREFIX).append(otherPropertyName).toString());
    }

    private static void handleLike(PersistentEntity entity, Like like, Document query, boolean caseSensitive) {
        Object value = like.getValue();
        String expr = patternToRegex(value);

        Pattern regex = caseSensitive ? Pattern.compile(expr) : Pattern.compile(expr, Pattern.CASE_INSENSITIVE);
        String propertyName = getPropertyName(entity, like);
        query.put(propertyName, regex);
    }

    /**
     * Get the list of native values to use in the query. This converts entities to ids and other types to
     * their persisted types.
     *
     * @param entity The entity
     * @param in     The criterion
     * @return The list of native values suitable for passing to Mongo.
     */
    protected static List<Object> getInListQueryValues(PersistentEntity entity, In in) {
        List<Object> values = new ArrayList<>(in.getValues().size());
        final MappingContext mappingContext = entity.getMappingContext();
        for (Object value : in.getValues()) {
            if (mappingContext.isPersistentEntity(value)) {
                PersistentEntity pe = mappingContext.getPersistentEntity(
                        value.getClass().getName());
                ProxyHandler proxyHandler = mappingContext.getProxyHandler();
                if (proxyHandler.isProxy(value)) {
                    values.add(proxyHandler.getIdentifier(value));
                }
                else {
                    EntityReflector reflector = mappingContext.getEntityReflector(pe);
                    values.add(reflector.getIdentifier(value));
                }
            } else {
                values.add(value);
            }
        }
        return values;
    }

    /**
     * Validates every value carried by a criterion before it is dispatched to a query handler or a
     * {@link CustomTypeMarshaller}, recursing through junctions so that negated and nested criteria
     * are covered as well. Running once at this choke point, rather than inside individual handlers,
     * means custom typed properties such as enums, whose criteria never reach a handler, and any
     * handler added later are validated too.
     *
     * @param criterion The criterion about to be dispatched
     * @param entity    The entity being queried
     * @throws InvalidDataAccessResourceUsageException if a value could be evaluated as an operator expression
     */
    protected static void validateCriterionValues(Criterion criterion, PersistentEntity entity) {
        if (criterion instanceof Junction) {
            for (Criterion nested : ((Junction) criterion).getCriteria()) {
                validateCriterionValues(nested, entity);
            }
            return;
        }
        if (!(criterion instanceof PropertyCriterion) || isExemptFromValueValidation(criterion)) {
            return;
        }
        PropertyCriterion propertyCriterion = (PropertyCriterion) criterion;
        String propertyName = propertyCriterion.getProperty();
        if (criterion instanceof Between) {
            Between between = (Between) criterion;
            validateCriterionValue(entity, propertyName, between.getFrom());
            validateCriterionValue(entity, propertyName, between.getTo());
        } else if (criterion instanceof In) {
            Collection values = ((In) criterion).getValues();
            if (values != null) {
                for (Object value : values) {
                    validateCriterionValue(entity, propertyName, value);
                }
            }
        } else {
            validateCriterionValue(entity, propertyName, propertyCriterion.getValue());
        }
    }

    private static boolean isExemptFromValueValidation(Criterion criterion) {
        for (Class<? extends Criterion> exempt : VALUE_VALIDATION_EXEMPT_CRITERIA) {
            if (exempt.isInstance(criterion)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Ensures a criterion value cannot be interpreted by MongoDB as a query operator expression.
     * <p>
     * The MongoDB driver encodes any {@link Map} as a BSON subdocument, and MongoDB evaluates a
     * value document whose keys start with {@code $} as operators. A user supplied map such as the
     * nested request parameter produced by {@code ?token.$ne=x} would therefore turn an equality
     * match into {@code {token: {$ne: "x"}}}. A map without such keys is a literal subdocument
     * comparison on any property, so it is passed through; a map carrying a {@code $}-prefixed key
     * is rejected. MongoDB only evaluates operators in the top level of a value document, so the
     * walk into nested maps, collections and arrays is belt-and-braces rather than a requirement;
     * it is bounded to {@link #MAX_CRITERION_VALUE_DEPTH} levels, the limit MongoDB itself imposes
     * on document nesting, so that a self-referential value is reported as invalid rather than
     * overflowing the stack.
     *
     * @param entity       The entity being queried
     * @param propertyName The name of the property the criterion applies to
     * @param value        The criterion value
     * @return The value, unchanged, when it is safe to place in the query document
     * @throws InvalidDataAccessResourceUsageException if the value is a map that could be evaluated as an operator expression
     */
    protected static Object validateCriterionValue(PersistentEntity entity, String propertyName, Object value) {
        if (value instanceof Map) {
            rejectOperatorKeys(entity, propertyName, (Map<?, ?>) value, 0);
        }
        return value;
    }

    private static void rejectOperatorKeys(PersistentEntity entity, String propertyName, Map<?, ?> map, int depth) {
        rejectExcessiveDepth(entity, propertyName, depth);
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (String.valueOf(entry.getKey()).startsWith("$")) {
                throw new InvalidDataAccessResourceUsageException("Invalid query value for property [" + propertyName +
                        "] of entity [" + entity.getName() + "]: Map keys starting with '$' are not permitted in a query value");
            }
            rejectNestedOperatorKeys(entity, propertyName, entry.getValue(), depth + 1);
        }
    }

    private static void rejectNestedOperatorKeys(PersistentEntity entity, String propertyName, Object nested, int depth) {
        if (nested instanceof Map) {
            rejectOperatorKeys(entity, propertyName, (Map<?, ?>) nested, depth);
        } else if (nested instanceof Iterable) {
            rejectExcessiveDepth(entity, propertyName, depth);
            for (Object element : (Iterable<?>) nested) {
                rejectNestedOperatorKeys(entity, propertyName, element, depth + 1);
            }
        } else if (nested instanceof Object[]) {
            rejectExcessiveDepth(entity, propertyName, depth);
            for (Object element : (Object[]) nested) {
                rejectNestedOperatorKeys(entity, propertyName, element, depth + 1);
            }
        }
    }

    private static void rejectExcessiveDepth(PersistentEntity entity, String propertyName, int depth) {
        if (depth > MAX_CRITERION_VALUE_DEPTH) {
            throw new InvalidDataAccessResourceUsageException("Invalid query value for property [" + propertyName +
                    "] of entity [" + entity.getName() + "]: value is nested deeper than " + MAX_CRITERION_VALUE_DEPTH + " levels");
        }
    }

    protected static Document getOrCreatePropertyQuery(Document query, String propertyName) {
        Object existing = query.get(propertyName);
        Document queryObject = existing instanceof Document ? (Document) existing : null;
        if (queryObject == null) {
            queryObject = new Document();
        }
        return queryObject;
    }

    private static Integer getNumber(PropertyCriterion criterion) {
        Object value = criterion.getValue();
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        throw new IllegalArgumentException("Argument to size constraint must be a number");
    }

    /**
     * Handles an individual criterion
     *
     * @param <T>
     */
    protected interface QueryHandler<T> {
        void handle(EmbeddedQueryEncoder queryEncoder, T criterion, Document query, PersistentEntity entity);
    }

    /**
     * Handles query operators when reading BSON
     */
    protected interface OperatorHandler {
        void handle(Junction criteria, String attributeName, BsonReader queryReader);
    }

    /**
     *
     * Handles a projection
     *
     * @param <T>
     */
    protected interface ProjectionHandler<T extends Projection> {
        /**
         * Handles a projection modifying the aggregation pipeline appropriately
         *
         * @param entity        The entity
         * @param groupByObject The group by object
         * @param projection    The projection
         * @return The key to be used to obtain the projected value from the pipeline results
         */
        String handle(PersistentEntity entity, Document projectObject, Document groupByObject, T projection);
    }

    protected static void populateBsonQuery(final EmbeddedQueryEncoder queryEncoder, Document query, List<Criterion> criteria, final PersistentEntity entity) {
        // if a query combines more than 1 item, wrap the items in individual $and or $or arguments
        // so that property names can't clash (e.g. for an $and containing two $ors)
        for (Criterion criterion : criteria) {
            validateCriterionValues(criterion, entity);
            final QueryHandler queryHandler = queryHandlers.get(criterion.getClass());
            if (queryHandler != null) {
                Document dbo = query;
                if (criterion instanceof PropertyCriterion) {
                    PropertyCriterion pc = (PropertyCriterion) criterion;
                    PersistentProperty property = entity.getPropertyByName(pc.getProperty());
                    if (property instanceof Custom) {
                        CustomTypeMarshaller customTypeMarshaller = ((Custom) property).getCustomTypeMarshaller();
                        if (!(customTypeMarshaller instanceof CodecCustomTypeMarshaller)) {
                            customTypeMarshaller.query(property, pc, query);
                            continue;
                        }
                    }
                }
                queryHandler.handle(queryEncoder, criterion, dbo, entity);
            } else {
                throw new InvalidDataAccessResourceUsageException("Queries of type " + criterion.getClass().getSimpleName() + " are not supported by this implementation");
            }
        }
    }

    protected static void populateBsonQuery(final EmbeddedQueryEncoder queryEncoder, Document query, Junction criteria, final PersistentEntity entity) {
        List subList = null;
        if (criteria instanceof Disjunction) {
            subList = new ArrayList();
            query.put(OR_OPERATOR, subList);
        } else if (criteria instanceof Conjunction) {
            subList = new ArrayList();
            query.put(AND_OPERATOR, subList);
        } else if (criteria instanceof Negation) {
            subList = new ArrayList();
            query.put(NOT_OPERATOR, new Document(OR_OPERATOR, subList));
        }

        for (Criterion criterion : criteria.getCriteria()) {
            validateCriterionValues(criterion, entity);
            final QueryHandler queryHandler = queryHandlers.get(criterion.getClass());
            if (queryHandler != null) {
                Document dbo = query;
                if (subList != null) {
                    dbo = new Document();
                    subList.add(dbo);
                }

                if (criterion instanceof PropertyCriterion) {
                    PropertyCriterion pc = (PropertyCriterion) criterion;
                    PersistentProperty property = entity.getPropertyByName(pc.getProperty());
                    if (property instanceof Custom) {
                        CustomTypeMarshaller customTypeMarshaller = ((Custom) property).getCustomTypeMarshaller();
                        customTypeMarshaller.query(property, pc, query);
                        continue;
                    }
                }
                queryHandler.handle(queryEncoder, criterion, dbo, entity);
            } else {
                throw new InvalidDataAccessResourceUsageException("Queries of type " + criterion.getClass().getSimpleName() + " are not supported by this implementation");
            }
        }
    }
}
