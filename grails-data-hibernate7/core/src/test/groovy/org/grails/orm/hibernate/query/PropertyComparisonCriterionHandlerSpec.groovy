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

import org.grails.datastore.mapping.query.Query

class PropertyComparisonCriterionHandlerSpec extends CriterionHandlerSpecBase {

    void 'a comparison of two properties matches its rows: #form'() {
        expect:
        names { CriterionContext context -> new PropertyComparisonCriterionHandler().handle(context, criterion.call()) } == expected

        where:
        form                    | criterion || expected
        'equals'                | { new Query.EqualsProperty('name', 'label') } || ['apple']
        'not equals'            | { new Query.NotEqualsProperty('name', 'label') } || ['Banana']
        'greater than'          | { new Query.GreaterThanProperty('qty', 'id') } || ['Banana', 'apple']
        'less than'             | { new Query.LessThanProperty('qty', 'id') } || []
        'greater than or equal' | { new Query.GreaterThanEqualsProperty('qty', 'qty') } || ['Banana', 'apple']
        'less than or equal'    | { new Query.LessThanEqualsProperty('qty', 'qty') } || ['Banana', 'apple']
    }

    void 'a comparison with a property that cannot be resolved is left out with a warning: #missing'() {
        given:
        def query = sessionFactory.criteriaBuilder.createQuery(String)
        def context = context(query, query.from(HandlerSpecItem))
        PrintStream original = System.err
        ByteArrayOutputStream captured = new ByteArrayOutputStream()

        when:
        System.err = new PrintStream(captured, true)
        def predicate = new PropertyComparisonCriterionHandler().handle(context, criterion.call())

        then:
        predicate == null
        captured.toString().contains("[$missing] is not a property that the query can resolve")

        cleanup:
        System.err = original

        where:
        missing    | criterion
        'missing'  | { new Query.EqualsProperty('name', 'missing') }
        'unknown'  | { new Query.EqualsProperty('unknown', 'name') }
    }

}
