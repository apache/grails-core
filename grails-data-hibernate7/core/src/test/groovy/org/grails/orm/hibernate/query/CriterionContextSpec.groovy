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
package org.grails.orm.hibernate.query

import jakarta.persistence.criteria.Expression
import org.grails.datastore.mapping.query.Query

class CriterionContextSpec extends CriterionHandlerSpecBase {

    void 'a value is converted to the type of its property'() {
        given:
        def query = sessionFactory.criteriaBuilder.createQuery(String)
        CriterionContext context = context(query, query.from(HandlerSpecItem))

        expect:
        context.convertValue('qty', '2', context.queryContext.getFullyQualifiedExpression('qty')) == 2
        context.asExpression(2, context.queryContext.getFullyQualifiedExpression('qty')) instanceof Expression
    }

    void 'a null in a comparison is rejected for a list and bound for a statement'() {
        given:
        def query = sessionFactory.criteriaBuilder.createQuery(String)
        def root = query.from(HandlerSpecItem)

        expect:
        context(query, root, true).convertValue('qty', null, null) == null

        when:
        context(query, root).convertValue('qty', null, null)

        then:
        thrown(org.grails.datastore.mapping.core.exceptions.ConfigurationException)
    }

    void 'arithmetic on a property is compared as an expression'() {
        expect:
        names { CriterionContext context ->
            new PropertyCriterionHandler().handle(context,
                    new Query.GreaterThan('qty', new PropertyArithmetic('qty', PropertyArithmetic.Operator.SUBTRACT, 1)))
        } == ['Banana', 'apple']
    }

    void 'a criterion is dispatched by its class or else by its nearest superclass'() {
        given:
        def subclass = new Query.Equals('qty', 2) { }

        expect:
        names { CriterionContext context -> generator.handleCriterion(context.criteriaQuery, context.root,
                context.queryContext, context.entity, subclass) } == ['apple']
    }
}
