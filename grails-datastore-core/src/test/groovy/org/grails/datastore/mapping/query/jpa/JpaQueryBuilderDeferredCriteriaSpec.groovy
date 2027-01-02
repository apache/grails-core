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
package org.grails.datastore.mapping.query.jpa

import jakarta.persistence.Entity
import jakarta.persistence.Id
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.query.Projections
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.api.QueryableCriteria
import spock.lang.Specification

class JpaQueryBuilderDeferredCriteriaSpec extends Specification {

    PersistentEntity entity

    def setup() {
        def context = new KeyValueMappingContext('test')
        entity = context.addPersistentEntity(JpaDeferredTestPerson)
    }

    void "JpaQueryBuilder(QueryableCriteria) materializes deferred criteria on construction and in subqueries"() {
        given:
        QueryableCriteria materializedRoot = Stub(QueryableCriteria) {
            getPersistentEntity() >> entity
            getCriteria() >> [new Query.Equals('name', 'Alice')]
        }
        QueryableCriteria lazyRoot = Stub(QueryableCriteria) {
            getPersistentEntity() >> entity
            getCriteria() >> []
            materializeLazyCriteria() >> materializedRoot
        }

        when:
        def info = new JpaQueryBuilder(lazyRoot).buildDelete()

        then:
        info.query == "DELETE FROM ${JpaDeferredTestPerson.name} jpaDeferredTestPerson WHERE (jpaDeferredTestPerson.name=:p1)"
        info.parameters == ['Alice']
    }

    void "an In subquery that is deferred is materialized before its restriction is read"() {
        given:
        QueryableCriteria materializedSubquery = Stub(QueryableCriteria) {
            getPersistentEntity() >> entity
            getProjections() >> [Projections.property('name')]
            getCriteria() >> [new Query.Equals('name', 'Alice')]
        }
        QueryableCriteria deferredSubquery = Stub(QueryableCriteria) {
            getPersistentEntity() >> entity
            getProjections() >> []
            getCriteria() >> []
            materializeLazyCriteria() >> materializedSubquery
        }
        def criteria = [new Query.In('name', deferredSubquery)]

        when:
        def info = new JpaQueryBuilder(entity, criteria).buildDelete()

        then: 'the subquery carries the restriction and projection of the materialized criteria'
        info.query == "DELETE FROM ${JpaDeferredTestPerson.name} jpaDeferredTestPerson WHERE (jpaDeferredTestPerson.name IN (SELECT jpaDeferredTestPerson0.name FROM ${JpaDeferredTestPerson.name} jpaDeferredTestPerson0 WHERE jpaDeferredTestPerson0.name=:p1))"
        info.parameters == ['Alice']
    }

    void "QueryableCriteria materializeLazyCriteria returns self by default"() {
        given:
        QueryableCriteria criteria = [:] as QueryableCriteria

        when:
        QueryableCriteria materialized = criteria.materializeLazyCriteria()

        then:
        materialized.is(criteria)
    }
}

@Entity
class JpaDeferredTestPerson {
    @Id
    Long id
    String name
    Integer age
}
