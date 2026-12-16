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
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.springframework.dao.DataIntegrityViolationException

import jakarta.persistence.criteria.JoinType

/**
 * An update, a delete, a list and a count with an inner join of a collection of a basic type, of an entity whose name
 * is the alias that the subquery of the Hibernate 7 update had, and of another entity.
 *
 * <p>The Hibernate 5 mirror of the Hibernate 7 specification of the same name: the same entities, data, calls,
 * features and rows. Each value is what Hibernate 5 returns; a row whose value differs from the one the Hibernate 7
 * specification asserts gives that value in a comment. Adaptations to Hibernate 5:
 * <ul>
 *     <li>the specification runs on the Hibernate 5 TCK manager, given the identity generator that the Hibernate 7
 *     TCK manager configures for every entity</li>
 * </ul>
 */
class RequestedJoinBulkAliasSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = { id generator: 'identity' }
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

        then: 'the foreign key of the table of the tags refuses the delete' // Hibernate 7: 1 deleted, the untagged one left
        DataIntegrityViolationException e = thrown()
        e.message.contains('_TAGS FOREIGN KEY')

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
