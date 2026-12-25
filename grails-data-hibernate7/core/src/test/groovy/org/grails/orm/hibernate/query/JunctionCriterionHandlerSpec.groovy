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

class JunctionCriterionHandlerSpec extends CriterionHandlerSpecBase {

    void 'a junction combines the predicates of its criteria: #form'() {
        expect:
        names { CriterionContext context -> new JunctionCriterionHandler().handle(context, criterion.call()) } == expected

        where:
        form          | criterion || expected
        'conjunction' | { new Query.Conjunction().add(new Query.IsNotNull('qty')).add(new Query.Equals('name', 'apple')) } || ['apple']
        'disjunction' | { new Query.Disjunction().add(new Query.Equals('qty', 2)).add(new Query.IsNull('qty')) } || ['apple', 'none']
        'negation'    | { new Query.Negation().add(new Query.Equals('qty', 2)).add(new Query.IsNull('qty')) } || ['Banana']
    }
}
