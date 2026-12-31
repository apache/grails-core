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

class ExistsCriterionHandlerSpec extends CriterionHandlerSpecBase {

    void 'an exists subquery matches all rows or none: #form'() {
        expect:
        names { CriterionContext context -> new ExistsCriterionHandler().handle(context, criterion.call()) } == expected

        where:
        form                       | criterion || expected
        'a subquery with a row'    | { new Query.Exists(new DetachedCriteria(HandlerSpecItem).eq('name', 'apple')) } || ['Banana', 'apple', 'none']
        'a subquery without a row' | { new Query.Exists(new DetachedCriteria(HandlerSpecItem).eq('name', 'pear')) } || []
    }
}
