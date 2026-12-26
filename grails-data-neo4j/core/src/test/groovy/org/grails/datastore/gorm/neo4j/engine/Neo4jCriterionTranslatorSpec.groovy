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
package org.grails.datastore.gorm.neo4j.engine

import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.grails.datastore.gorm.neo4j.CypherBuilder
import org.grails.datastore.gorm.neo4j.GraphPersistentEntity
import org.grails.datastore.gorm.neo4j.Neo4jMappingContext
import org.grails.datastore.gorm.neo4j.connections.Neo4jConnectionSourceSettings
import org.grails.datastore.mapping.query.AssociationQuery
import org.grails.datastore.mapping.query.Query

class Neo4jCriterionTranslatorSpec extends Specification {

    @Shared
    Neo4jMappingContext mappingContext = new Neo4jMappingContext(new Neo4jConnectionSourceSettings(),
            HandledBook, HandledAuthor, HandledLoan, HandledReader)

    @Shared
    GraphPersistentEntity book = (GraphPersistentEntity) mappingContext.getPersistentEntity(HandledBook.name)

    CypherBuilder builder = new CypherBuilder(':HandledBook')

    void "a criterion is translated by the handler registered for its class"() {
        expect:
        Neo4jCriterionTranslator.translate(new Query.Equals('title', 'a'), book, builder, 'n').toString() == 'n.title=$1'
        Neo4jCriterionTranslator.translate(new Query.GreaterThan('pages', 3), book, builder, 'n').toString() == 'n.pages>$2'
        builder.params == ['1': 'a', '2': 3]
    }

    void "a criterion of a class without a handler is refused, also when a class above it has one"() {
        when:
        Neo4jCriterionTranslator.translate(new Query.Equals('title', 'a') { }, book, builder, 'n')

        then:
        UnsupportedOperationException e = thrown()
        e.message.endsWith('are not supported by GORM for Neo4j')
    }

    void "a handler put in the public map of the query is used"() {
        given:
        Neo4jQuery.CriterionHandler original = Neo4jQuery.CRITERION_HANDLERS[Query.IsNull]
        Neo4jQuery.CRITERION_HANDLERS[Query.IsNull] = { GraphPersistentEntity entity, Query.IsNull criterion, CypherBuilder cypherBuilder, String prefix ->
            new Neo4jQuery.CypherExpression("NOT exists(${prefix}.${criterion.property})")
        } as Neo4jQuery.CriterionHandler

        expect:
        Neo4jCriterionTranslator.translate(new Query.IsNull('title'), book, builder, 'n').toString() == 'NOT exists(n.title)'

        cleanup:
        Neo4jQuery.CRITERION_HANDLERS[Query.IsNull] = original
    }

    void "the map of the query holds a handler for every criterion the moved classes and the nested classes translate"() {
        expect:
        Neo4jQuery.CRITERION_HANDLERS.keySet() == (Neo4jJunctionHandlers.handlers().keySet() + Neo4jPropertyHandlers.handlers().keySet() + [
                AssociationQuery,
                Query.GreaterThan, Query.GreaterThanEquals, Query.LessThan, Query.LessThanEquals, Query.NotEquals,
                Query.GreaterThanProperty, Query.GreaterThanEqualsProperty, Query.LessThanProperty, Query.LessThanEqualsProperty,
                Query.NotEqualsProperty, Query.EqualsProperty,
                Query.SizeLessThanEquals, Query.SizeLessThan, Query.SizeEquals, Query.SizeNotEquals, Query.SizeGreaterThan,
                Query.SizeGreaterThanEquals] as Set)
        Neo4jQuery.CRITERION_HANDLERS.size() == 32
    }

    @Unroll
    void "the map of the query translates #criterion.simpleName with #handler.class.simpleName for #handler.operator"() {
        expect:
        Neo4jQuery.CRITERION_HANDLERS[criterion].is(handler)

        where:
        criterion                       || handler
        Query.GreaterThan               || Neo4jQuery.ComparisonCriterionHandler.GREATER_THAN
        Query.GreaterThanEquals         || Neo4jQuery.ComparisonCriterionHandler.GREATER_THAN_EQUALS
        Query.LessThan                  || Neo4jQuery.ComparisonCriterionHandler.LESS_THAN
        Query.LessThanEquals            || Neo4jQuery.ComparisonCriterionHandler.LESS_THAN_EQUALS
        Query.NotEquals                 || Neo4jQuery.ComparisonCriterionHandler.NOT_EQUALS
        Query.GreaterThanProperty       || Neo4jQuery.PropertyComparisonCriterionHandler.GREATER_THAN
        Query.GreaterThanEqualsProperty || Neo4jQuery.PropertyComparisonCriterionHandler.GREATER_THAN_EQUALS
        Query.LessThanProperty          || Neo4jQuery.PropertyComparisonCriterionHandler.LESS_THAN
        Query.LessThanEqualsProperty    || Neo4jQuery.PropertyComparisonCriterionHandler.LESS_THAN_EQUALS
        Query.NotEqualsProperty         || Neo4jQuery.PropertyComparisonCriterionHandler.NOT_EQUALS
        Query.EqualsProperty            || Neo4jQuery.PropertyComparisonCriterionHandler.EQUALS
        Query.SizeLessThanEquals        || Neo4jQuery.SizeCriterionHandler.LESS_THAN_EQUALS
        Query.SizeLessThan              || Neo4jQuery.SizeCriterionHandler.LESS_THAN
        Query.SizeEquals                || Neo4jQuery.SizeCriterionHandler.EQUALS
        Query.SizeNotEquals             || Neo4jQuery.SizeCriterionHandler.NOT_EQUALS
        Query.SizeGreaterThan           || Neo4jQuery.SizeCriterionHandler.GREATER_THAN
        Query.SizeGreaterThanEquals     || Neo4jQuery.SizeCriterionHandler.GREATER_THAN_EQUALS
    }

    void "the map of the query translates an association block with the association handler"() {
        expect:
        Neo4jQuery.CRITERION_HANDLERS[AssociationQuery] instanceof Neo4jQuery.AssociationQueryHandler
    }

    void "the map of the query compares equals null as a parameter, as the property handler does"() {
        expect:
        Neo4jCriterionTranslator.translate(new Query.Equals('title', null), book, builder, 'n').toString() == 'n.title=$1'
        Neo4jCriterionTranslator.translate(new Query.NotEquals('title', 'a'), book, builder, 'n').toString() == '(n.title<>$2 OR n.title IS NULL)'
    }

    void "the projection map of the query holds a handler for each projection and writes its column"() {
        expect:
        Neo4jQuery.PROJECT_HANDLERS.keySet() == [Query.CountProjection, Query.IdProjection, Query.CountDistinctProjection,
                                                 Query.MinProjection, Query.MaxProjection, Query.SumProjection,
                                                 Query.AvgProjection, Query.PropertyProjection] as Set
        Neo4jQuery.PROJECT_HANDLERS[Query.MaxProjection].handle(book, new Query.MaxProjection('pages'), builder) == 'max(n.pages)'
        Neo4jQuery.PROJECT_HANDLERS[Query.CountProjection].handle(book, new Query.CountProjection(), builder) == 'count(*)'
    }

    void "the value of a criterion becomes the next parameter, in the form the driver stores"() {
        given:
        builder.addParam('first')

        expect:
        Neo4jCriterionTranslator.addParameter(builder, book, new Query.Equals('status', HandledStatus.OUT)) == 2
        builder.params == ['1': 'first', '2': 'OUT']
    }
}
