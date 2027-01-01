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

import jakarta.persistence.criteria.Predicate

class ElementsInAllCriterionHandlerSpec extends CriterionHandlerSpecBase {

    void setup() {
        new HandlerSpecItem(name: 'cherry').addToTags('red').addToTags('blue').save(flush: true, failOnError: true)
    }

    // the handler runs on the join of the collection, the root that the block of a collection has
    private Predicate onTags(CriterionContext context, List restrictions) {
        CriterionContext onElements = new CriterionContext(context.criteriaQuery, context.root.join('tags'), context.queryContext,
                null, generator, sessionFactory.criteriaBuilder, session.datastore.mappingContext.conversionService,
                context.comparedAsStatement)
        new ElementsInAllCriterionHandler().handle(onElements, new ElementsInAll(restrictions))
    }

    void 'the joined element has to satisfy every restriction, with a row for each that does: #restrictions'() {
        expect:
        names { CriterionContext context -> onTags(context, restrictions) } == expected

        where:
        restrictions                 || expected
        [['red']]                    || ['apple', 'cherry']
        [['red', 'blue']]            || ['apple', 'cherry', 'cherry']
        [['red', 'blue'], ['blue']]  || ['cherry']
        [['red'], ['blue']]          || []
        [['red'], []]                || []
        [[], ['red']]                || []
    }

    void 'the statement of an update or a delete matches nothing with a null: #restrictions'() {
        expect:
        names(true) { CriterionContext context -> onTags(context, restrictions) } == expected

        where:
        restrictions                   || expected
        [['blue', null], ['blue']]     || ['cherry']
        [['blue'], [null]]             || []
    }
}
