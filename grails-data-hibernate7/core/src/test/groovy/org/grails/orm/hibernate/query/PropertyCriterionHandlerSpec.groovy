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

import grails.gorm.DetachedCriteria

import org.grails.datastore.mapping.query.Query

class PropertyCriterionHandlerSpec extends CriterionHandlerSpecBase {

    void 'a comparison of a property matches its rows: #form'() {
        expect:
        names { CriterionContext context -> new PropertyCriterionHandler().handle(context, criterion.call()) } == expected

        where:
        form                           | criterion || expected
        'equals'                       | { new Query.Equals('qty', 2) } || ['apple']
        'equals ignoring case'         | { new EqualsIgnoreCase('name', 'banana') } || ['Banana']
        'not equals, which keeps null' | { new Query.NotEquals('qty', 2) } || ['Banana', 'none']
        'not equals null'              | { new Query.NotEquals('qty', null) } || ['Banana', 'apple']
        'like'                         | { new Query.Like('name', 'app%') } || ['apple']
        'ilike'                        | { new Query.ILike('name', 'BAN%') } || ['Banana']
        'rlike'                        | { new Query.RLike('name', '^app.*') } || ['apple']
        'greater than'                 | { new Query.GreaterThan('qty', 2) } || ['Banana']
        'greater than or equal'        | { new Query.GreaterThanEquals('qty', 2) } || ['Banana', 'apple']
        'less than'                    | { new Query.LessThan('qty', 3) } || ['apple']
        'less than or equal'           | { new Query.LessThanEquals('qty', 3) } || ['Banana', 'apple']
        'between'                      | { new Query.Between('qty', 3, 4) } || ['Banana']
        'in a list'                    | { new Query.In('qty', [2, 3]) } || ['Banana', 'apple']
        'in an empty list'             | { new Query.In('qty', []) } || []
        'in a subquery'                | { new Query.In('qty', new DetachedCriteria(HandlerSpecItem).eq('name', 'apple').property('qty')) } || ['apple']
        'size equals'                  | { new Query.SizeEquals('tags', 1) } || ['apple']
        'size not equals'              | { new Query.SizeNotEquals('tags', 1) } || ['Banana', 'none']
        'size greater than'            | { new Query.SizeGreaterThan('tags', 0) } || ['apple']
        'size less than'               | { new Query.SizeLessThan('tags', 1) } || ['Banana', 'none']
    }

    void 'as the statement of an update, a property that is not equal to a value does not match null'() {
        expect:
        names(true) { CriterionContext context -> new PropertyCriterionHandler().handle(context, new Query.NotEquals('qty', 2)) } == ['Banana']
    }

    void 'a property that the entity does not have is refused'() {
        when:
        names { CriterionContext context -> new PropertyCriterionHandler().handle(context, new Query.Equals('missing', 1)) }

        then:
        thrown(org.grails.datastore.mapping.core.exceptions.ConfigurationException)
    }
}
