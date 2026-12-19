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
package org.grails.datastore.gorm

import grails.gorm.DetachedCriteria
import org.apache.grails.data.simple.core.GrailsDataCoreTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.TestEntity

/**
 * A dynamic finder called on a where query that declares an alias of its root creates its query with that alias when
 * the session supports one. This session does not, so the finder queries as it always did.
 */
class DetachedCriteriaAliasFinderSpec extends GrailsDataTckSpec<GrailsDataCoreTckManager> {

    void "a finder called on a detached criteria with a root alias finds the same rows when the session has no alias support"() {
        given:
        new TestEntity(name: 'Fred').save()
        new TestEntity(name: 'Frank').save()
        new TestEntity(name: 'Jack').save(flush: true)
        DetachedCriteria<TestEntity> criteria = new DetachedCriteria<TestEntity>(TestEntity, 'e')

        expect:
        criteria.findAllByName('Fred')*.name == ['Fred']
        criteria.findByName('Jack').name == 'Jack'
        criteria.countByName('Frank') == 1
        criteria.findAllByNameLike('F%')*.name.sort() == ['Frank', 'Fred']
    }

    void "a finder called on a detached criteria without an alias finds the same rows"() {
        given:
        new TestEntity(name: 'Fred').save()
        new TestEntity(name: 'Jack').save(flush: true)
        DetachedCriteria<TestEntity> criteria = new DetachedCriteria<TestEntity>(TestEntity)

        expect:
        criteria.findAllByName('Fred')*.name == ['Fred']
        criteria.countByName('Jack') == 1
    }
}
