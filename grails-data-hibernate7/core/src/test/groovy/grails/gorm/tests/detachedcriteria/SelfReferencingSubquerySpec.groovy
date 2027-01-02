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
package grails.gorm.tests.detachedcriteria

import jakarta.persistence.criteria.JoinType

import org.springframework.dao.InvalidDataAccessResourceUsageException
import spock.lang.Issue
import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.criteria.FunctionCallingCriterion

/**
 * An association of a class to itself, compared with a subquery of that class that has no projection, is compared with
 * the instances of the subquery, not with the same association of them.
 */
@Issue('https://github.com/apache/grails-core/issues/16811')
class SelfReferencingSubquerySpec extends HibernateGormDatastoreSpec {

    def setupSpec() {
        manager.registerDomainClasses(SelfReferencingNode, SelfReferencingSpecialNode)
    }

    // deleting the instances that others reference is refused by the database
    @Unroll
    void "#operation with #comparison of a self-referencing association and #route touches #expected"() {
        given:
        def root = new SelfReferencingNode(name: 'A').save()
        def middle = new SelfReferencingNode(name: 'B', parent: root).addToTags('x').save()
        new SelfReferencingNode(name: 'C', parent: middle).save()
        new SelfReferencingNode(name: 'D', parent: middle).save()
        new SelfReferencingNode(name: 'E', parent: root).save(flush: true)
        session.clear()

        and:
        DetachedCriteria<SelfReferencingNode> named = new DetachedCriteria<>(SelfReferencingNode).build { eq('name', 'B') }
        if (route == 'a requested join') {
            named = named.join('tags', JoinType.INNER)
        }
        DetachedCriteria<SelfReferencingNode> criteria = new DetachedCriteria<>(SelfReferencingNode).build {
            if (comparison == 'or') {
                or {
                    eq('name', 'nobody')
                    eq('parent', named)
                }
            }
            else {
                "${comparison}"('parent', named)
            }
        }

        expect:
        outcome(criteria, operation) == expected

        where:
        comparison | route              | operation   || expected
        'eq'       | 'no join'          | 'list'      || 'C,D'
        'eq'       | 'no join'          | 'updateAll' || 'C,D'
        'eq'       | 'no join'          | 'deleteAll' || 'C,D'
        'eq'       | 'a requested join' | 'list'      || 'C,D'
        'eq'       | 'a requested join' | 'updateAll' || 'C,D'
        'eq'       | 'a requested join' | 'deleteAll' || 'C,D'
        'or'       | 'no join'          | 'list'      || 'C,D'
        'or'       | 'no join'          | 'updateAll' || 'C,D'
        'or'       | 'no join'          | 'deleteAll' || 'C,D'
        'ne'       | 'no join'          | 'list'      || 'A,B,E'
        'ne'       | 'no join'          | 'updateAll' || 'A,B,E'
        'ne'       | 'no join'          | 'deleteAll' || 'DataIntegrityViolationException'
        'ne'       | 'a requested join' | 'list'      || 'A,B,E'
        'ne'       | 'a requested join' | 'updateAll' || 'A,B,E'
        'ne'       | 'a requested join' | 'deleteAll' || 'DataIntegrityViolationException'
    }

    @Unroll
    void "#operation with #comparison of an association to a subclass of the subquery entity touches #expected"() {
        given:
        def special = new SelfReferencingSpecialNode(name: 'S').save()
        def other = new SelfReferencingSpecialNode(name: 'T').save()
        new SelfReferencingNode(name: 'H', favorite: special).save()
        new SelfReferencingNode(name: 'I', favorite: other).save(flush: true)
        session.clear()

        and:
        DetachedCriteria<SelfReferencingNode> named = new DetachedCriteria<>(SelfReferencingNode).build { eq('name', 'S') }
        DetachedCriteria<SelfReferencingNode> criteria = new DetachedCriteria<>(SelfReferencingNode).build {
            "${comparison}"('favorite', named)
        }

        expect:
        outcome(criteria, operation, ['H', 'I', 'S', 'T']) == expected

        where:
        comparison | operation   || expected
        'eq'       | 'list'      || 'H'
        'eq'       | 'updateAll' || 'H'
        'eq'       | 'deleteAll' || 'H'
        'ne'       | 'list'      || 'I,S,T'
        'ne'       | 'updateAll' || 'I,S,T'
    }

    @Unroll
    void "#operation with an instance comparison #place is not run, and writes nothing"() {
        given:
        def root = new SelfReferencingNode(name: 'A').save()
        def middle = new SelfReferencingNode(name: 'B', parent: root).save()
        new SelfReferencingNode(name: 'C', parent: middle).save(flush: true)
        session.clear()

        and:
        DetachedCriteria<SelfReferencingNode> named = new DetachedCriteria<>(SelfReferencingNode).build { eq('name', 'B') }
        DetachedCriteria<SelfReferencingNode> children = new DetachedCriteria<>(SelfReferencingNode).build {
            projections { property('name') }
            eq('parent', named)
        }
        DetachedCriteria<SelfReferencingNode> criteria = new DetachedCriteria<>(SelfReferencingNode).build {
            if (place == 'in a subquery') {
                'in'('name', children)
            }
            else {
                parent { eq('parent', named) }
            }
        }

        when:
        operation == 'updateAll' ? criteria.updateAll(touched: true) : criteria.deleteAll()

        then:
        thrown(RuntimeException)

        when:
        session.clear()

        then:
        SelfReferencingNode.list()*.name.sort() == ['A', 'B', 'C']
        SelfReferencingNode.findAllByTouched(true).isEmpty()

        where:
        [operation, place] << [['updateAll', 'deleteAll'], ['in a subquery', 'in an association block']].combinations()
    }

    @Unroll
    void "updateAll of #values with an instance comparison that matches no row fails"() {
        given:
        new SelfReferencingNode(name: 'A').save(flush: true)
        DetachedCriteria<SelfReferencingNode> nobody = new DetachedCriteria<>(SelfReferencingNode).build { eq('name', 'nobody') }
        DetachedCriteria<SelfReferencingNode> criteria = new DetachedCriteria<>(SelfReferencingNode).build { eq('parent', nobody) }

        when:
        criteria.updateAll(properties)

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains(message)

        where:
        values                           | properties    || message
        'a property that does not exist' | [nosuch: 'x'] || 'specified in update does not exist'
        'no property'                    | [:]           || 'No properties specified to update'
    }

    @Unroll
    void "#operation with #kind beside an instance comparison fails and writes nothing"() {
        given:
        def root = new SelfReferencingNode(name: 'A').save()
        new SelfReferencingNode(name: 'B', parent: root).save(flush: true)
        session.clear()
        DetachedCriteria<SelfReferencingNode> named = new DetachedCriteria<>(SelfReferencingNode).build { eq('name', 'A') }
        DetachedCriteria<SelfReferencingNode> criteria = new DetachedCriteria<>(SelfReferencingNode).build { eq('parent', named) }
        criteria.add(criterion)

        when:
        operation == 'updateAll' ? criteria.updateAll(touched: true) : criteria.deleteAll()

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains(criterion.getClass().simpleName)
        SelfReferencingNode.count() == 2
        SelfReferencingNode.findAllByTouched(true).isEmpty()

        where:
        [operation, kind, criterion] << [['updateAll', 'deleteAll'], [
                ['an rlike', new Query.RLike('name', 'b')],
                ['a function', new FunctionCallingCriterion('lower', new Query.RLike('name', 'b'))]
        ]].combinations().collect { [it[0], it[1][0], it[1][1]] }
    }

    private String outcome(DetachedCriteria<SelfReferencingNode> criteria, String operation,
            List<String> names = ['A', 'B', 'C', 'D', 'E']) {
        try {
            if (operation == 'list') {
                return criteria.list()*.name.sort().join(',')
            }
            if (operation == 'updateAll') {
                criteria.updateAll(touched: true)
                session.clear()
                return SelfReferencingNode.findAllByTouched(true)*.name.sort().join(',')
            }
            criteria.deleteAll()
            session.clear()
            return (names - SelfReferencingNode.list()*.name).join(',')
        }
        catch (Exception e) {
            return e.class.simpleName
        }
    }

    void "a null in a negated list of a collection property is rejected, as before"() {
        given:
        new SelfReferencingNode(name: 'A').addToTags('x').save(flush: true)

        when:
        SelfReferencingNode.createCriteria().list { not { inList('tags', [null]) } }

        then:
        thrown(ConfigurationException)
    }
}

@Entity
class SelfReferencingNode implements HibernateEntity<SelfReferencingNode> {

    String name
    SelfReferencingNode parent
    SelfReferencingSpecialNode favorite
    Boolean touched = false

    static hasMany = [tags: String]

    static constraints = {
        parent nullable: true
        favorite nullable: true
    }
}

@Entity
class SelfReferencingSpecialNode extends SelfReferencingNode {
}
