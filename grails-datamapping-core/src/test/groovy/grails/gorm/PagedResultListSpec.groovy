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

package grails.gorm

import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.query.Query
import spock.lang.Specification

class PagedResultListSpec extends Specification {

    void "projected total falls back to scalar count when the cloned query loses projections"() {
        given:
        TestQuery clone = new TestQuery([6])
        TestQuery query = new TestQuery(['page'], clone)

        when:
        PagedResultList results = new PagedResultList(query, true)
        int totalCount = results.totalCount

        then:
        results == ['page']
        totalCount == 6
        !clone.listCalled
        !clone.projections().isEmpty()
        query.cloneWithProjectionsCalled
        !query.cloneCalled
    }

    void "scalar total uses a projection-free clone"() {
        given:
        TestQuery clone = new TestQuery([6])
        TestQuery query = new TestQuery(['page'], clone)
        query.projections().property('name')

        when:
        PagedResultList results = new PagedResultList(query)
        int totalCount = results.totalCount

        then:
        results == ['page']
        totalCount == 6
        clone.projections().projectionList.size() == 1
        query.cloneCalled
        !query.cloneWithProjectionsCalled
    }

    private static class TestQuery extends Query {
        private final List results
        private final Query clonedQuery
        boolean listCalled
        boolean cloneCalled
        boolean cloneWithProjectionsCalled

        TestQuery(List results, Query clonedQuery = null) {
            super(null, null)
            this.results = results
            this.clonedQuery = clonedQuery
        }

        @Override
        Object clone() {
            cloneCalled = true
            clonedQuery
        }

        @Override
        Object cloneWithProjections() {
            cloneWithProjectionsCalled = true
            clonedQuery
        }

        @Override
        List list() {
            listCalled = true
            results
        }

        @Override
        Object singleResult() {
            results[0]
        }

        @Override
        protected List executeQuery(PersistentEntity entity, Query.Junction criteria) {
            results
        }
    }
}