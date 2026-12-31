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

class AssociationCriterionHandlersSpec extends CriterionHandlerSpecBase {

    void 'the block of an association in a detached criteria restricts the associated entity'() {
        given:
        def block = new DetachedCriteria(HandlerSpecItem).build { owner { eq('name', name) } }.criteria.first()

        expect:
        names { CriterionContext context -> AssociationCriterionHandlers.handleAssociationCriteria(context, block) } == expected

        where:
        name  || expected
        'ann' || ['apple']
        'bob' || []
    }

    void 'the block of an association in a criteria query restricts the associated entity'() {
        expect:
        HandlerSpecItem.createCriteria().list { owner { eq('name', 'ann') } }*.name == ['apple']
    }
}
