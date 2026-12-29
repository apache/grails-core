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
 * An update and a delete apply an inner join of a collection of a basic type as a subquery that selects from the
 * entity again under an alias of its own. The name of the entity here is the alias that the subquery had, so that
 * the subquery compared the alias with itself and the join left out no instance.
 */
class RequestedJoinBulkAliasSpec extends GrailsDataTckSpec<GrailsDataHibernate7TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(Join0_owner, RequestedJoinBulkAliasTagged)
    }

    void setup() {
        [Join0_owner, RequestedJoinBulkAliasTagged].each { Class type ->
            type.newInstance(name: 'tagged').addToTags('t1').save(failOnError: true)
            type.newInstance(name: 'untagged').save(failOnError: true, flush: true)
        }
        manager.session.clear()
    }

    void 'an update with an inner join of a basic collection leaves the #type.simpleName without an element alone'() {
        when:
        final Number updated = new DetachedCriteria(type).join('tags', JoinType.INNER).updateAll(name: 'changed')
        manager.session.clear()

        then:
        updated == 1
        type.list()*.name.sort() == ['changed', 'untagged']

        where:
        type << [Join0_owner, RequestedJoinBulkAliasTagged]
    }

    void 'an update with criteria and an inner join of a basic collection leaves the #type.simpleName without an element alone'() {
        when:
        final Number updated = new DetachedCriteria(type).build { like('name', '%tagged') }.join('tags', JoinType.INNER).updateAll(name: 'changed')
        manager.session.clear()

        then:
        updated == 1
        type.list()*.name.sort() == ['changed', 'untagged']

        where:
        type << [Join0_owner, RequestedJoinBulkAliasTagged]
    }

    void 'a delete with an inner join of a basic collection leaves the #type.simpleName without an element'() {
        when:
        final Number deleted = new DetachedCriteria(type).join('tags', JoinType.INNER).deleteAll()
        manager.session.clear()

        then:
        deleted == 1
        type.list()*.name == ['untagged']

        where:
        type << [Join0_owner, RequestedJoinBulkAliasTagged]
    }

    void 'a list and a count with an inner join of a basic collection leave out the #type.simpleName without an element'() {
        expect:
        new DetachedCriteria(type).join('tags', JoinType.INNER).list()*.name == ['tagged']
        new DetachedCriteria(type).join('tags', JoinType.INNER).count() == 1

        where:
        type << [Join0_owner, RequestedJoinBulkAliasTagged]
    }
}

@Entity
class Join0_owner {
    String name
    static hasMany = [tags: String]
}

@Entity
class RequestedJoinBulkAliasTagged {
    String name
    static hasMany = [tags: String]
}
