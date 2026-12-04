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
package grails.gorm.tests

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate7.core.GrailsDataHibernate7TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

import jakarta.persistence.criteria.JoinType

/**
 * A hasMany property mapped as a serializable column is not a joinable collection.
 * These public queries preserve the unrestricted result for both an empty set and
 * a populated set, as they do without a requested join type.
 */
class RequestedJoinScalarCollectionSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(RequestedJoinScalarCollectionItem)
    }

    void setup() {
        new RequestedJoinScalarCollectionItem(name: 'populated', tags: ['one', 'two'] as Set)
                .save(failOnError: true)
        new RequestedJoinScalarCollectionItem(name: 'empty', tags: [] as Set)
                .save(failOnError: true, flush: true)
        RequestedJoinScalarCollectionItem.withSession { it.clear() }
    }

    void 'control persists and reloads serializable sets without a requested join'() {
        expect:
        new DetachedCriteria(RequestedJoinScalarCollectionItem).count() == 2
        RequestedJoinScalarCollectionItem.findByName('populated').tags == (['one', 'two'] as Set)
        RequestedJoinScalarCollectionItem.findByName('empty').tags == ([] as Set)
    }

    void 'detached count with #joinType does not join a serializable collection column'() {
        when:
        Number count = new DetachedCriteria(RequestedJoinScalarCollectionItem)
                .join('tags', joinType)
                .count()

        then:
        count == 2

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'criteria rowCount with #joinType does not join a serializable collection column'() {
        when:
        List counts = RequestedJoinScalarCollectionItem.createCriteria().list {
            join('tags', joinType)
            projections {
                rowCount()
            }
        }

        then:
        counts == [2L]

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }

    void 'bulk update with #joinType does not join a serializable collection column'() {
        when:
        Number updated = new DetachedCriteria(RequestedJoinScalarCollectionItem)
                .join('tags', joinType)
                .updateAll(name: 'changed')
        RequestedJoinScalarCollectionItem.withSession { it.clear() }

        then:
        updated == 2
        RequestedJoinScalarCollectionItem.list()*.name == ['changed', 'changed']
        RequestedJoinScalarCollectionItem.list().collect { it.tags.size() }.sort() == [0, 2]

        where:
        joinType << [JoinType.INNER, JoinType.RIGHT]
    }
}

@Entity
class RequestedJoinScalarCollectionItem {
    Long id
    String name
    Set<String> tags

    static hasMany = [tags: String]

    static mapping = {
        tags type: 'serializable'
    }
}
