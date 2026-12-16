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
package org.grails.datastore.mapping.simple.query

import java.util.function.Supplier
import java.util.regex.Pattern

import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.springframework.util.Assert

import org.apache.grails.data.simple.querytail.SimpleMapQueryTail
import org.apache.grails.data.simple.querytail.SimpleMapStatements
import org.apache.grails.datastore.core.json.JsonPropertyPath
import org.apache.grails.datastore.core.json.JsonValueCodec
import org.grails.datastore.mapping.engine.types.CustomTypeMarshaller
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValue
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Custom
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.model.types.ToOne
import org.grails.datastore.mapping.query.AssociationQuery
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.Restrictions
import org.grails.datastore.mapping.query.api.QueryableCriteria
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.datastore.mapping.simple.SimpleMapSession
import org.grails.datastore.mapping.simple.engine.SimpleMapEntityPersister

/**
 * Simple query implementation that queries a map of objects.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
class SimpleMapQuery extends Query {

    /**
     * The criteria that apply to a property stored as JSON, whose entries hold the document as text.
     */
    private static final Set<Class> JSON_DOCUMENT_CRITERIA = [
            Query.Equals, Query.NotEquals, Query.In, Query.IsNull, Query.IsNotNull, Query.Like, Query.ILike, Query.RLike
    ] as Set<Class>

    /**
     * The criteria that compare the scalar at a path into a property stored as JSON.
     */
    private static final Set<Class> JSON_PATH_CRITERIA = [
            Query.Equals, Query.NotEquals, Query.GreaterThan, Query.GreaterThanEquals, Query.LessThan, Query.LessThanEquals,
            Query.Between, Query.Like, Query.ILike, Query.In, Query.IsNull, Query.IsNotNull
    ] as Set<Class>

    Map<String, Map> datastore
    private String family
    private SimpleMapEntityPersister entityPersister

    SimpleMapQuery(SimpleMapSession session, PersistentEntity entity, SimpleMapEntityPersister entityPersister) {
        super(session, entity)
        this.datastore = session.getBackingMap()
        family = getFamily(entity)
        this.entityPersister = entityPersister
    }

    /**
     * Runs the query, which query-tail records as one statement when capture is enabled: the entries it reads
     * to find, sort and load its rows are part of it.
     */
    protected List executeQuery(PersistentEntity entity, Query.Junction criteria) {
        SimpleMapQueryTail queryTail = ((SimpleMapDatastore) session.datastore).queryTail
        if (queryTail == null) {
            return runQuery(entity, criteria)
        }
        queryTail.enterQuery({ SimpleMapStatements.select(entity, family, this, criteria) } as Supplier<String>)
        try {
            return runQuery(entity, criteria)
        }
        finally {
            SimpleMapQueryTail.exit()
        }
    }

    private List runQuery(PersistentEntity entity, Query.Junction criteria) {
        def results = []
        def entityMap = [:]
        if (criteria.isEmpty()) {
            populateQueryResult(datastore[family].keySet().toList(), entityMap)
        }
        else {
            def criteriaList = criteria.getCriteria()
            entityMap = executeSubQuery(criteria, criteriaList)
            if (!entity.isRoot()) {
                def childKeys = datastore[family].keySet()
                entityMap = entityMap.subMap(childKeys)
            }
        }

        def nullEntries = entityMap.entrySet().findAll { it.value == null }
        entityMap.keySet().removeAll(nullEntries.collect { it.key })

        if (orderBy) {
            orderBy.reverseEach { Query.Order order ->
                boolean desc = order.direction == Query.Order.Direction.DESC
                JsonPropertyPath path = JsonPropertyPath.resolve(entity, order.property)
                // a path into a JSON document orders by the text of the scalar there, as SQL orders json_value
                Map<Object, Object> texts = path == null ? null : entityMap.collectEntries { key, instance ->
                    [(key): JsonPropertyPath.comparableScalar(scalarsAt(path, instance).find { it != null }, false)]
                }
                entityMap = entityMap.sort { a, b ->
                    int cmp = path != null
                            ? (texts[a.key] <=> texts[b.key])
                            : (a.value."${order.property}" <=> b.value."${order.property}")
                    return desc ? -cmp : cmp
                }
            }
        }
        if (projections.isEmpty()) {
            results = entityMap.values() as List
        }
        else {
            def projectionList = projections.projectionList
            def projectionCount = projectionList.size()
            def entityList = entityMap.values()

            projectionList.each { Query.Projection p ->
                if (p instanceof Query.DistinctProjection) {
                    if (projectionCount == 1) {
                        results = new ArrayList(entityList).unique()
                    }
                }

                if (p instanceof Query.IdProjection) {
                    if (projectionCount == 1) {
                        results = entityMap.keySet().toList()
                    }
                    else {
                        results.add(entityMap.keySet().toList())
                    }
                }
                else if (p instanceof Query.CountProjection) {
                    results.add(entityList.size())
                }
                else if (p instanceof Query.CountDistinctProjection) {
                    final uniqueList = new ArrayList(entityList).unique { it."$p.propertyName" }
                    results.add(uniqueList.size())
                }
                else if (p instanceof Query.PropertyProjection) {
                    def propertyValues = entityList.collect { it."$p.propertyName" }
                    if (p instanceof Query.MaxProjection) {
                        results.add(propertyValues.max())
                    }
                    else if (p instanceof Query.MinProjection) {
                        results.add(propertyValues.min())
                    }
                    else if (p instanceof Query.SumProjection) {
                        results.add(propertyValues.sum())
                    }
                    else if (p instanceof Query.AvgProjection) {
                        def average = propertyValues.sum() / propertyValues.size()
                        results.add(average)
                    }
                    else {
                        PersistentProperty prop = entity.getPropertyByName(p.propertyName)
                        boolean distinct = p instanceof Query.DistinctPropertyProjection
                        if (distinct) {
                            propertyValues = propertyValues.unique()
                        }

                        if (prop) {
                            if (prop instanceof ToOne) {
                                propertyValues = propertyValues.collect {
                                    if (prop.associatedEntity.isInstance(it)) {
                                        return it
                                    }
                                    session.retrieve(prop.type, it)
                                }
                            }
                            if (projectionCount == 1) {
                                results.addAll(propertyValues)
                            }
                            else {
                                results.add(propertyValues)
                            }
                        }
                    }
                }
            }
            if (results.size() <= 1)                            // [<col>]
                results
            else if (projectionCount == 1)                      // [<row>, <row>, ...]
                results
            else if (!(results[0] instanceof Collection))       // [<col>, <col>, ...]
                results = [results]
            else                                                // [[<col>, <col>, ...], ...]
                results = results.transpose()
        }
        if (results) {
            return applyMaxAndOffset(results)
        }
        return Collections.emptyList()
    }

    private List applyMaxAndOffset(List sortedResults) {
        final def total = sortedResults.size()
        def from = offset != null ? offset : 0
        if (from >= total) return Collections.emptyList()

        // 0..3
        // 0..-1
        // 1..1
        def max = this.max != null ? this.max : -1
        def to = max == -1 ? -1 : (from + max) - 1      // 15
        if (to >= total) to = -1

        return sortedResults[from..to]
    }

    def associationQueryHandlers = [
        (AssociationQuery): { allEntities, Association association, AssociationQuery aq ->
            Query.Junction queryCriteria = aq.criteria
            return executeAssociationSubQuery(datastore[getFamily(association.associatedEntity)], association.associatedEntity, queryCriteria, aq.association)
        },

        (FunctionCallingCriterion): { allEntities, Association association, FunctionCallingCriterion fcc ->
            def criterion = fcc.propertyCriterion
            def handler = associationQueryHandlers[criterion.class]
            def function = functionHandlers[fcc.functionName]
            if (handler != null && function != null) {
                try {
                   return handler.call(allEntities, association, criterion, function)
                }
                catch (MissingMethodException ignored) {
                    throw new InvalidDataAccessResourceUsageException("Unsupported function '$function' used in query")
                }
            }
            else {
                throw new InvalidDataAccessResourceUsageException("Unsupported function '$function' used in query")
            }
        },
        (Query.Like): { allEntities, Association association, Query.Like like, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                def regexFormat = like.pattern.replaceAll('%', '.*?')
                function(resolveIfEmbedded(like.property, it)) ==~ regexFormat
            }
        },
        (Query.RLike): { allEntities, Association association, Query.RLike like, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                def regexFormat = like.pattern
                function(resolveIfEmbedded(like.property, it)) ==~ regexFormat
            }
        },
        (Query.ILike): { allEntities, Association association, Query.Like like, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                def regexFormat = like.pattern.replaceAll('%', '.*?')
                def pattern = Pattern.compile(regexFormat, Pattern.CASE_INSENSITIVE)
                pattern.matcher(function(resolveIfEmbedded(like.property, it))).find()
            }
        },
        (Query.Equals): { allEntities, Association association, Query.Equals eq, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                final value = subqueryIfNecessary(eq)
                function(resolveIfEmbedded(eq.property, it)) == value
            }
        },
        (Query.IsNull): { allEntities, Association association, Query.IsNull eq, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                function(resolveIfEmbedded(eq.property, it)) == null
            }
        },
        (Query.NotEquals): { allEntities, Association association, Query.NotEquals eq , Closure function = { it } ->
            queryAssociation(allEntities, association) {
                final value = subqueryIfNecessary(eq)
                function(resolveIfEmbedded(eq.property, it)) != value
            }
        },
        (Query.IsNotNull): { allEntities, Association association, Query.IsNotNull eq , Closure function = { it } ->
            queryAssociation(allEntities, association) {
                function(resolveIfEmbedded(eq.property, it)) != null
            }
        },
        (Query.IdEquals): { allEntities, Association association, Query.IdEquals eq , Closure function = { it } ->
            queryAssociation(allEntities, association) {
                function(resolveIfEmbedded(eq.property, it)) == eq.value
            }
        },
        (Query.Between): { allEntities, Association association, Query.Between between, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                def from = between.from
                def to = between.to
                function(resolveIfEmbedded(between.property, it)) >= from && function(resolveIfEmbedded(between.property, it)) <= to
            }
        },
        (Query.GreaterThan): { allEntities, Association association, Query.GreaterThan gt, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                final value = subqueryIfNecessary(gt)
                function(resolveIfEmbedded(gt.property, it)) > value
            }
        },
        (Query.LessThan): { allEntities, Association association, Query.LessThan lt, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                final value = subqueryIfNecessary(lt)
                function(resolveIfEmbedded(lt.property, it)) < value
            }
        },
        (Query.GreaterThanEquals): { allEntities, Association association, Query.GreaterThanEquals gt, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                final value = subqueryIfNecessary(gt)
                function(resolveIfEmbedded(gt.property, it)) >= value
            }
        },
        (Query.LessThanEquals): { allEntities, Association association, Query.LessThanEquals lt, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                final value = subqueryIfNecessary(lt)
                function(resolveIfEmbedded(lt.property, it)) <= value
            }
        },
        (Query.In): { allEntities, Association association, Query.In inList, Closure function = { it } ->
            queryAssociation(allEntities, association) {
                inList.values?.contains(function(resolveIfEmbedded(inList.property, it)))
            }
        }
    ]

    protected queryAssociation(allEntities, Association association, Closure callable) {
        allEntities?.findAll {
            def propertyName = association.name
            if (association instanceof Embedded) {
                def embedded = it.value[propertyName]
                if (embedded != null) {
                    callable.call(embedded)
                }
            }
            else if (association instanceof ToOne) {

                def id = it.value[propertyName]

                // If the entity isn't mocked properly this will happen and can cause a NPE.
                PersistentEntity associatedEntity = association.associatedEntity
                if (associatedEntity == null) {
                    throw new IllegalStateException("No associated entity found for ${association.owner}.${association.name}")
                }

                def associated = session.retrieve(associatedEntity.javaClass, id)
                if (associated) {
                    callable.call(associated)
                }
            }
            else {
                def indexer = entityPersister.getAssociationIndexer(it.value, association)
                def results = indexer.query(it.key)
                if (results) {
                    def associatedEntities = session.retrieveAll(association.associatedEntity.javaClass, results)
                    return associatedEntities.any(callable)
                }
            }
        }?.keySet()?.toList()
    }

    protected queryAssociationList(allEntities, Association association, Closure callable) {
        allEntities.findAll {
            def indexer = entityPersister.getAssociationIndexer(it.value, association)
            def results = indexer.query(it.key)
            callable.call(results)
        }.keySet().toList()
    }

    def executeAssociationSubQuery(allEntities, PersistentEntity associatedEntity, Query.Junction queryCriteria, PersistentProperty property) {
        List resultList = []
        for (Query.Criterion criterion in queryCriteria.getCriteria()) {
            JsonPropertyPath path = jsonPathOf(associatedEntity, criterion)
            if (path != null) {
                requireJsonPathCriterion(associatedEntity, criterion)
                Closure<Boolean> test = jsonPathTest(criterion)
                resultList << queryAssociation(allEntities, (Association) property) { associated ->
                    acceptsJsonPath(test, scalarsAt(path, associated), false)
                }
                continue
            }
            def handler = associationQueryHandlers[criterion.getClass()]

            if (handler) {
                resultList << handler.call(allEntities, property, criterion)
            }
            else if (criterion instanceof Query.Junction) {
                Query.Junction junction = criterion
                resultList << executeAssociationSubQuery(allEntities, associatedEntity, junction, property)
            }
        }
        return applyJunctionToResults(queryCriteria, resultList)
    }

    def functionHandlers = [
            second: { it[Calendar.SECOND] },
            minute: { it[Calendar.MINUTE] },
            hour: { it[Calendar.HOUR_OF_DAY] },
            year: { it[Calendar.YEAR] },
            month: { it[Calendar.MONTH] },
            day: { it[Calendar.DAY_OF_MONTH] },
            lower: { it.toString().toLowerCase() },
            upper: { it.toString().toUpperCase() },
            trim: { it.toString().trim() },
            length: { it.toString().size() }
    ]
    def handlers = [
        (FunctionCallingCriterion): { FunctionCallingCriterion fcc, PersistentProperty property ->
            def criterion = fcc.propertyCriterion
            def handler = handlers[criterion.class]
            def function = functionHandlers[fcc.functionName]
            if (handler != null && function != null) {
                try {
                    handler.call(criterion, property, function, fcc.onValue)
                }
                catch (MissingMethodException e) {
                    throw new InvalidDataAccessResourceUsageException("Unsupported function '$function' used in query")
                }
            }
            else {
                throw new InvalidDataAccessResourceUsageException("Unsupported function '$function' used in query")
            }
        },
        (AssociationQuery): { AssociationQuery aq, PersistentProperty property ->
            Query.Junction queryCriteria = aq.criteria
            return executeAssociationSubQuery(datastore[family], aq.association.associatedEntity, queryCriteria, property)
        },
        (Query.EqualsAll): { Query.EqualsAll equalsAll, PersistentProperty property, Closure function=null, boolean onValue = false ->
            def name = equalsAll.property
            final values = subqueryIfNecessary(equalsAll, false)
            Assert.isTrue(values.every { property.type.isInstance(it) }, "Subquery returned values that are not compatible with the type of property '$name': $values")
            def allEntities = datastore[family]
            allEntities.findAll { entry ->
                values.every { (function != null ? function(resolveIfEmbedded(name, entry.value)) : resolveIfEmbedded(name, entry.value)) == it  }
            }
            .collect { it.key }
        },
        (Query.NotEqualsAll): { Query.NotEqualsAll notEqualsAll, PersistentProperty property, Closure function=null, boolean onValue = false ->
            def name = notEqualsAll.property
            final values = subqueryIfNecessary(notEqualsAll, false)
            Assert.isTrue(values.every { property.type.isInstance(it) }, "Subquery returned values that are not compatible with the type of property '$name': $values")
            def allEntities = datastore[family]
            allEntities.findAll { entry ->
                values.every { (function != null ? function(resolveIfEmbedded(name, entry.value)) : resolveIfEmbedded(name, entry.value)) != it  }
            }
            .collect { it.key }
        },
        (Query.GreaterThanAll): { Query.GreaterThanAll greaterThanAll, PersistentProperty property, Closure function=null, boolean onValue = false ->
            def name = greaterThanAll.property
            final values = subqueryIfNecessary(greaterThanAll, false)
            Assert.isTrue(values.every { property.type.isInstance(it) }, "Subquery returned values that are not compatible with the type of property '$name': $values")
            def allEntities = datastore[family]
            allEntities.findAll { entry ->
                values.every { (function != null ? function(resolveIfEmbedded(name, entry.value)) : resolveIfEmbedded(name, entry.value)) > it  }
            }
            .collect { it.key }
        },
        (Query.LessThanAll): { Query.LessThanAll lessThanAll, PersistentProperty property, Closure function=null, boolean onValue = false ->
            def name = lessThanAll.property
            final values = subqueryIfNecessary(lessThanAll, false)
            Assert.isTrue(values.every { property.type.isInstance(it) }, "Subquery returned values that are not compatible with the type of property '$name': $values")
            def allEntities = datastore[family]
            allEntities.findAll { entry ->
                values.every { (function != null ? function(resolveIfEmbedded(name, entry.value)) : resolveIfEmbedded(name, entry.value)) < it  }
            }
            .collect { it.key }
        },
        (Query.LessThanEqualsAll): { Query.LessThanEqualsAll lessThanEqualsAll, PersistentProperty property, Closure function=null, boolean onValue = false ->
            def name = lessThanEqualsAll.property
            final values = subqueryIfNecessary(lessThanEqualsAll, false)
            Assert.isTrue(values.every { property.type.isInstance(it) }, "Subquery returned values that are not compatible with the type of property '$name': $values")
            def allEntities = datastore[family]
            allEntities.findAll { entry ->
                values.every { (function != null ? function(resolveIfEmbedded(name, entry.value)) : resolveIfEmbedded(name, entry.value)) <= it  }
            }
            .collect { it.key }
        },
        (Query.GreaterThanEqualsAll): { Query.GreaterThanEqualsAll greaterThanAll, PersistentProperty property, Closure function=null, boolean onValue = false ->
            def name = greaterThanAll.property
            final values = subqueryIfNecessary(greaterThanAll, false)
            Assert.isTrue(values.every { property.type.isInstance(it) }, "Subquery returned values that are not compatible with the type of property '$name': $values")
            def allEntities = datastore[family]
            allEntities.findAll { entry ->
                values.every { (function != null ? function(resolveIfEmbedded(name, entry.value)) : resolveIfEmbedded(name, entry.value)) >= it  }
            }
            .collect { it.key }
        },
        (Query.Equals): { Query.Equals equals, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def indexer = entityPersister.getPropertyIndexer(property)
            def value = subqueryIfNecessary(equals)

            if (value && property instanceof ToOne && property.type.isInstance(value)) {
               value = entityPersister.getObjectIdentifier(value)
            }
            if (value != null && function == null) {
                // a property stored as JSON is compared as the document its entries hold
                value = entityPersister.entryValueOf(property, value)
            }

            if (function != null) {
                def allEntities = datastore[family]
                allEntities.findAll {
                    def calculatedValue = function(it.value[property.name])
                    calculatedValue == value
                }.collect { it.key }
            }
            else {
                if (equals.property.contains('.') || value == null) {
                    def allEntities = datastore[family]
                    return allEntities.findAll { resolveIfEmbedded(equals.property, it.value) == value }.collect { it.key }
                }
                else {
                    return indexer.query(value)
                }
            }
        },
        (Query.IsNull): { Query.IsNull equals, PersistentProperty property, Closure function = null , boolean onValue = false ->
            handlers[Query.Equals].call(new Query.Equals(equals.property, null), property, function)
        },
        (Query.IdEquals): { Query.IdEquals equals, PersistentProperty property ->
            def indexer = entityPersister.getPropertyIndexer(property)
            return indexer.query(equals.value)
        },
        (Query.NotEquals): { Query.NotEquals equals, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def indexed = handlers[Query.Equals].call(new Query.Equals(equals.property, equals.value), property, function)
            return negateResults(indexed)
        },
        (Query.IsNotNull): { Query.IsNotNull equals, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def indexed = handlers[Query.Equals].call(new Query.Equals(equals.property, null), property, function)
            return negateResults(indexed)
        },
        (Query.Like): { Query.Like like, PersistentProperty property ->
            def indexer = entityPersister.getPropertyIndexer(property)

            def root = indexer.indexRoot
            def regexFormat = like.pattern.replaceAll('%', '.*?')
            def pattern = "${root}:${regexFormat}"
            def matchingIndices = entityPersister.indices.findAll { key, value ->
                key ==~ pattern
            }

            Set result = []
            for (indexed in matchingIndices) {
                result.addAll(indexed.value)
            }

            return result.toList()
        },
        (Query.ILike): { Query.ILike like, PersistentProperty property ->
            def regexFormat = like.pattern.replaceAll('%', '.*?')
            return executeLikeWithRegex(entityPersister, property, regexFormat)
        },
        (Query.RLike): { Query.RLike like, PersistentProperty property ->
            def regexFormat = like.pattern
            return executeLikeWithRegex(entityPersister, property, regexFormat)
        },
        (Query.In): { Query.In inList, PersistentProperty property ->
            def disjunction = new Query.Disjunction()
            for (value in inList.values) {
                disjunction.add(Restrictions.eq(inList.name, value))
            }

            executeSubQueryInternal(disjunction, disjunction.criteria)
        },
        (Query.Between): { Query.Between between, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def from = between.from
            def to = between.to
            def name = between.property
            def allEntities = datastore[family]

            if (function != null) {
                allEntities.findAll { function(resolveIfEmbedded(name, it.value)) >= from && function(resolveIfEmbedded(name, it.value)) <= to }.collect { it.key }
            }
            else {
                allEntities.findAll { resolveIfEmbedded(name, it.value) >= from && resolveIfEmbedded(name, it.value) <= to }.collect { it.key }
            }
        },
        (Query.GreaterThan): { Query.GreaterThan gt, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def name = gt.property
            final value = subqueryIfNecessary(gt)
            def allEntities = datastore[family]

            allEntities.findAll { (function != null ? function(resolveIfEmbedded(name, it.value)) : resolveIfEmbedded(name, it.value)) > value }.collect { it.key }
        },
        (Query.GreaterThanProperty): { Query.GreaterThanProperty gt, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def name = gt.property
            def other = gt.otherProperty
            def allEntities = datastore[family]

            allEntities.findAll { (function != null ? function(resolveIfEmbedded(name, it.value)) : resolveIfEmbedded(name, it.value)) > it.value[other] }.collect { it.key }
        },
        (Query.GreaterThanEqualsProperty): { Query.GreaterThanEqualsProperty gt, PersistentProperty property, Closure function = null, boolean onValue = false ->
            def name = gt.property
            def other = gt.otherProperty
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) >= it.value[other] }.collect { it.key }
        },
        (Query.LessThanProperty): { Query.LessThanProperty gt, PersistentProperty property ->
            def name = gt.property
            def other = gt.otherProperty
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) < it.value[other] }.collect { it.key }
        },
        (Query.LessThanEqualsProperty): { Query.LessThanEqualsProperty gt, PersistentProperty property ->
            def name = gt.property
            def other = gt.otherProperty
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) <= it.value[other] }.collect { it.key }
        },
        (Query.EqualsProperty): { Query.EqualsProperty gt, PersistentProperty property ->
            def name = gt.property
            def other = gt.otherProperty
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) == it.value[other] }.collect { it.key }
        },
        (Query.NotEqualsProperty): { Query.NotEqualsProperty gt, PersistentProperty property ->
            def name = gt.property
            def other = gt.otherProperty
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) != it.value[other] }.collect { it.key }
        },
        (Query.SizeEquals): { Query.SizeEquals se, PersistentProperty property ->
            def allEntities = datastore[family]
            final value = subqueryIfNecessary(se)
            queryAssociationList(allEntities, property) { it.size() == value }
        },
       (Query.SizeNotEquals): { Query.SizeNotEquals se, PersistentProperty property ->
            def allEntities = datastore[family]
            final value = subqueryIfNecessary(se)
            queryAssociationList(allEntities, property) { it.size() != value }
        },
        (Query.SizeGreaterThan): { Query.SizeGreaterThan se, PersistentProperty property ->
            def allEntities = datastore[family]
            final value = subqueryIfNecessary(se)
            queryAssociationList(allEntities, property) { it.size() > value }
        },
        (Query.SizeGreaterThanEquals): { Query.SizeGreaterThanEquals se, PersistentProperty property ->
            def allEntities = datastore[family]
            final value = subqueryIfNecessary(se)
            queryAssociationList(allEntities, property) { it.size() >= value }
        },
        (Query.SizeLessThan): { Query.SizeLessThan se, PersistentProperty property ->
            def allEntities = datastore[family]
            final value = subqueryIfNecessary(se)
            queryAssociationList(allEntities, property) { it.size() < value }
        },
        (Query.SizeLessThanEquals): { Query.SizeLessThanEquals se, PersistentProperty property ->
            def allEntities = datastore[family]
            final value = subqueryIfNecessary(se)
            queryAssociationList(allEntities, property) { it.size() <= value }
        },
        (Query.GreaterThanEquals): { Query.GreaterThanEquals gt, PersistentProperty property ->
            def name = gt.property
            final value = subqueryIfNecessary(gt)
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) >= value }.collect { it.key }
        },
        (Query.LessThan): { Query.LessThan lt, PersistentProperty property ->
            def name = lt.property
            final value = subqueryIfNecessary(lt)
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) < value }.collect { it.key }
        },
        (Query.LessThanEquals): { Query.LessThanEquals lte, PersistentProperty property ->
            def name = lte.property
            final value = subqueryIfNecessary(lte)
            def allEntities = datastore[family]

            allEntities.findAll { resolveIfEmbedded(name, it.value) <= value }.collect { it.key }
        }
    ]

    protected def subqueryIfNecessary(Query.PropertyCriterion pc, boolean uniqueResult = true) {
        def value = pc.value
        if (value instanceof QueryableCriteria) {
            QueryableCriteria criteria = value
            if (uniqueResult) {
                value = criteria.find()
            }
            else {
                value = criteria.list()
            }
        }

        return value
    }

    /**
     * If the property name refers to an embedded property like 'foo.startDate', then we need
     * resolve the value of startDate by walking through the key list.
     *
     * @param propertyName the full property name
     * @return
     */
    protected resolveIfEmbedded(propertyName, obj) {
        if (propertyName.contains('.')) {
            def (embeddedProperty, nestedProperty) = propertyName.tokenize('.')
            obj?."${embeddedProperty}"?."${nestedProperty}"
        }
        else {
            obj?."${propertyName}"
        }
    }

    protected List executeLikeWithRegex(SimpleMapEntityPersister entityPersister, PersistentProperty property, regexFormat) {
        def indexer = entityPersister.getPropertyIndexer(property)

        def root = indexer.indexRoot
        def pattern = Pattern.compile("${root}:${regexFormat}", Pattern.CASE_INSENSITIVE)
        def matchingIndices = entityPersister.indices.findAll { key, value ->
            pattern.matcher(key).matches()
        }

        Set result = []
        for (indexed in matchingIndices) {
            result.addAll(indexed.value)
        }

        return result.toList()
    }

    /**
     * @param queried the entity the criterion is for
     * @param criterion the criterion
     * @return the path into a property stored as JSON that the criterion names, or {@code null} when it names none
     */
    protected JsonPropertyPath jsonPathOf(PersistentEntity queried, Query.Criterion criterion) {
        if (!(criterion instanceof Query.PropertyNameCriterion)) {
            return null
        }
        JsonPropertyPath path = JsonPropertyPath.resolve(queried, ((Query.PropertyNameCriterion) criterion).property)
        if (path == null && criterion instanceof Query.PropertyComparisonCriterion) {
            // a property compared with a path, which requireJsonPathCriterion refuses as it refuses the reverse
            path = JsonPropertyPath.resolve(queried, ((Query.PropertyComparisonCriterion) criterion).otherProperty)
        }
        path
    }

    /**
     * The entries whose document holds a scalar at the path that the criterion matches. Under a negation an entry
     * is kept when the criterion does not fail for it, so that the negation drops the entries SQL would not know a
     * result for.
     */
    protected List queryJsonPath(JsonPropertyPath path, Query.Criterion criterion, boolean negated) {
        requireJsonPathCriterion(entity, criterion)
        Closure<Boolean> test = jsonPathTest(criterion)
        datastore[family].findAll { key, entry ->
            acceptsJsonPath(test, path.associationPath ? scalarsAt(path, session.retrieve(entity.javaClass, (Serializable) key)) : [readScalar(path, entry)], negated)
        }.collect { it.key }
    }

    protected void requireJsonPathCriterion(PersistentEntity queried, Query.Criterion criterion) {
        if (!JSON_PATH_CRITERIA.contains(criterion.getClass())) {
            String name = ((Query.PropertyNameCriterion) criterion).property
            if (criterion instanceof Query.PropertyComparisonCriterion && JsonPropertyPath.resolve(queried, name) == null) {
                name = ((Query.PropertyComparisonCriterion) criterion).otherProperty
            }
            throw new InvalidDataAccessResourceUsageException("Cannot query [${name}] of class " +
                    "[${queried.name}] with [${criterion.getClass().simpleName}]: a path into a property stored as JSON is compared " +
                    'with eq, ne, gt, ge, lt, le, between, like, ilike, in, isNull and isNotNull')
        }
    }

    /**
     * The scalars at the path for an entity, one for each entity its associations lead to, or an entry of an
     * embedded entity.
     */
    protected List<Object> scalarsAt(JsonPropertyPath path, Object owner) {
        List<Object> owners = [owner]
        for (String association : path.associationPath.tokenize('.')) {
            owners = owners.collectMany { Object current ->
                Object value = current instanceof Map ? ((Map) current).get(association) : current?."${association}"
                value instanceof Collection ? ((Collection) value).toList() : (value == null ? [] : [value])
            }
        }
        owners.collect { Object current -> readScalar(path, current) }
    }

    /**
     * The scalar at the path in the document of an entity, or of an entry, which holds the JSON text.
     */
    protected Object readScalar(JsonPropertyPath path, Object owner) {
        String name = path.property.name
        JsonValueCodec codec = ((SimpleMapDatastore) session.datastore).jsonValueCodec
        Object document = owner instanceof Map
                ? codec.tree(((Map) owner).get(name), String)
                : codec.tree(owner?."${name}", JsonValueCodec.typeOf(path.property))
        path.readScalar(document)
    }

    /**
     * Whether an entity, with the scalars its path leads to, matches: one of them holds the criterion, or under a
     * negation none of them fails it.
     */
    protected static boolean acceptsJsonPath(Closure<Boolean> test, List<Object> scalars, boolean negated) {
        negated
                ? scalars.every { Object scalar -> test.call(scalar) != Boolean.FALSE }
                : scalars.any { Object scalar -> test.call(scalar) == Boolean.TRUE }
    }

    /**
     * The test of a criterion on the scalar at a path, which answers true, false, or {@code null} when SQL would not
     * know: there is no scalar, or it cannot be compared with the value as {@link JsonPropertyPath} defines.
     */
    protected Closure<Boolean> jsonPathTest(Query.Criterion criterion) {
        if (criterion instanceof Query.IsNull) {
            return { Object scalar -> scalar == null }
        }
        if (criterion instanceof Query.IsNotNull) {
            return { Object scalar -> scalar != null }
        }
        if (criterion instanceof Query.In) {
            Query.In inList = (Query.In) criterion
            Collection values = inList.subquery != null ? inList.subquery.list() : inList.values
            return { Object scalar ->
                Boolean result = Boolean.FALSE
                for (Object value : values) {
                    Boolean equal = compareAt(scalar, value) { int c -> c == 0 }
                    if (equal == Boolean.TRUE) {
                        return Boolean.TRUE
                    }
                    if (equal == null) {
                        result = null
                    }
                }
                result
            }
        }
        if (criterion instanceof Query.Between) {
            Query.Between between = (Query.Between) criterion
            return { Object scalar ->
                Boolean from = compareAt(scalar, between.from) { int c -> c >= 0 }
                Boolean to = compareAt(scalar, between.to) { int c -> c <= 0 }
                from == Boolean.FALSE || to == Boolean.FALSE ? Boolean.FALSE : (from == null || to == null ? null : Boolean.TRUE)
            }
        }
        Object value = subqueryIfNecessary((Query.PropertyCriterion) criterion)
        if (criterion instanceof Query.Like) {
            Pattern pattern = value == null ? null : likePattern(value.toString(), criterion instanceof Query.ILike)
            return { Object scalar ->
                Object text = JsonPropertyPath.comparableScalar(scalar, false)
                pattern == null || text == null ? null : pattern.matcher((String) text).matches()
            }
        }
        if (value == null && (criterion instanceof Query.Equals || criterion instanceof Query.NotEquals)) {
            boolean equals = criterion instanceof Query.Equals
            return { Object scalar -> (scalar == null) == equals }
        }
        Closure<Boolean> outcome
        switch (criterion) {
            case Query.Equals: outcome = { int c -> c == 0 }; break
            case Query.NotEquals: outcome = { int c -> c != 0 }; break
            case Query.GreaterThan: outcome = { int c -> c > 0 }; break
            case Query.GreaterThanEquals: outcome = { int c -> c >= 0 }; break
            case Query.LessThan: outcome = { int c -> c < 0 }; break
            default: outcome = { int c -> c <= 0 }
        }
        return { Object scalar -> compareAt(scalar, value, outcome) }
    }

    /**
     * Compares the scalar with the value of a criterion as {@link JsonPropertyPath#comparisonValue} and
     * {@link JsonPropertyPath#comparableScalar} define, or answers {@code null} when they cannot be compared.
     */
    protected static Boolean compareAt(Object scalar, Object value, Closure<Boolean> outcome) {
        Object expected = JsonPropertyPath.comparisonValue(value)
        Object actual = JsonPropertyPath.comparableScalar(scalar, expected instanceof Double)
        expected == null || actual == null ? null : outcome.call(((Comparable) actual) <=> expected)
    }

    /**
     * The pattern of SQL {@code like}: {@code %} for any text, {@code _} for any one character, and every other
     * character for itself.
     */
    protected static Pattern likePattern(String like, boolean ignoreCase) {
        StringBuilder regex = new StringBuilder()
        StringBuilder literal = new StringBuilder()
        for (char c : like.toCharArray()) {
            if (c == ('%' as char) || c == ('_' as char)) {
                if (literal.length() > 0) {
                    regex.append(Pattern.quote(literal.toString()))
                    literal.setLength(0)
                }
                regex.append(c == ('%' as char) ? '.*' : '.')
            }
            else {
                literal.append(c)
            }
        }
        if (literal.length() > 0) {
            regex.append(Pattern.quote(literal.toString()))
        }
        Pattern.compile(regex.toString(), Pattern.DOTALL | (ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0))
    }

    private ArrayList negateResults(List results) {
        def entityMap = datastore[family]
        def allIds = new ArrayList(entityMap.keySet())
        allIds.removeAll(results)
        return allIds
    }

    Map executeSubQuery(criteria, criteriaList) {

        def finalIdentifiers = executeSubQueryInternal(criteria, criteriaList)

        Map queryResult = [:]
        populateQueryResult(finalIdentifiers, queryResult)
        return queryResult
    }

    /**
     * @param negated whether the criteria are under an odd number of negations, where a criterion on a path into a
     * JSON document that SQL would neither hold nor reject, for want of a scalar to compare, must not end up negated
     * into a match
     */
    Collection executeSubQueryInternal(criteria, criteriaList, boolean negated = false) {
        boolean criterionNegated = negated ^ (criteria instanceof Query.Negation)
        SimpleMapResultList resultList = new SimpleMapResultList(this)
        for (Query.Criterion criterion in criteriaList) {
            if (criterion instanceof Query.Junction) {
                resultList.results << executeSubQueryInternal(criterion, criterion.criteria, criterionNegated)
            }
            else {
                JsonPropertyPath path = jsonPathOf(entity, criterion)
                if (path != null) {
                    resultList.results << queryJsonPath(path, criterion, criterionNegated)
                    continue
                }
                PersistentProperty property = getValidProperty(criterion)
                if (entityPersister.isStoredAsJson(property) && !JSON_DOCUMENT_CRITERIA.contains(criterion.getClass())) {
                    throw new InvalidDataAccessResourceUsageException("Cannot query property [${property.name}] of class [${entity.name}] " +
                            "with [${criterion.getClass().simpleName}]: it is stored as one JSON document, which a query compares as a whole " +
                            'with eq, ne, in, isNull and isNotNull, or matches as text with like, ilike and rlike')
                }

                if ((property instanceof Custom) && (criterion instanceof Query.PropertyCriterion)) {
                    CustomTypeMarshaller customTypeMarshaller = ((Custom) property).getCustomTypeMarshaller()
                    customTypeMarshaller.query(property, criterion, resultList)
                    continue
                }
                else {
                    def handler = handlers[criterion.getClass()]

                    def results = handler?.call(criterion, property) ?: []
                    resultList.results << results
                }
            }
        }
        return applyJunctionToResults(criteria, resultList.results)
    }

    private List applyJunctionToResults(Query.Junction criteria, List resultList) {
        def finalIdentifiers = []
        if (!resultList.isEmpty()) {
            if (resultList.size() > 1) {
                if (criteria instanceof Query.Conjunction) {
                    def total = resultList.size()
                    finalIdentifiers = resultList[0]
                    for (num in 1..<total) {
                        def secondList = resultList[num]
                        finalIdentifiers = finalIdentifiers.intersect(secondList)
                    }
                }
                else if (criteria instanceof Query.Negation) {
                    def total = resultList.size()
                    finalIdentifiers = negateResults(resultList[0])
                    for (num in 1..<total) {
                        def secondList = negateResults(resultList[num])
                        finalIdentifiers = finalIdentifiers.intersect(secondList)
                    }
                }
                else {
                    finalIdentifiers = resultList.flatten()
                }
            }
            else {
                if (criteria instanceof Query.Negation) {
                    finalIdentifiers = negateResults(resultList[0])
                }
                else {
                    finalIdentifiers = resultList[0]
                }
            }
        }
        return finalIdentifiers
    }

    protected PersistentProperty getValidProperty(criterion) {
        if (criterion instanceof Query.PropertyNameCriterion) {
            def property = entity.getPropertyByName(criterion.property)
            if (property == null) {
                def identity = entity.identity
                if (identity.name == criterion.property) return identity
                else {
                    throw new InvalidDataAccessResourceUsageException('Cannot query [' + entity + '] on non-existent property: ' + criterion.property)
                }
            }
            return property
        }
        else if (criterion instanceof AssociationQuery) {
            return criterion.association
        }
    }

    private boolean isIndexed(PersistentProperty property) {
        KeyValue kv = (KeyValue) property.getMapping().getMappedForm()
        return kv.isIndex()
    }

    protected populateQueryResult(identifiers, Map queryResult) {
        for (id in identifiers) {
            queryResult.put(id, session.retrieve(entity.javaClass, id))
        }
    }

    protected String getFamily(PersistentEntity entity) {
        def cm = entity.getMapping()
        String table = null
        if (cm.getMappedForm() != null) {
            table = cm.getMappedForm().getFamily()
        }
        if (table == null) table = entity.getJavaClass().getName()
        return table
    }
}
