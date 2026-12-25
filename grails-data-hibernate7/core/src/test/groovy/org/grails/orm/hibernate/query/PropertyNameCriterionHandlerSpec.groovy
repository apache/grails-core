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

class PropertyNameCriterionHandlerSpec extends CriterionHandlerSpecBase {

    void 'a test for null or emptiness matches its rows: #form'() {
        expect:
        names { CriterionContext context -> new PropertyNameCriterionHandler().handle(context, criterion.call()) } == expected

        where:
        form           | criterion || expected
        'is null'      | { new Query.IsNull('qty') } || ['none']
        'is not null'  | { new Query.IsNotNull('qty') } || ['Banana', 'apple']
        'is empty'     | { new Query.IsEmpty('tags') } || ['Banana', 'none']
        'is not empty' | { new Query.IsNotEmpty('tags') } || ['apple']
    }
}
