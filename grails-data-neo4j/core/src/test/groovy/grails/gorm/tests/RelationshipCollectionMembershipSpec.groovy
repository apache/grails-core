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

import org.apache.grails.data.neo4j.core.Neo4jGormDatastoreSpec
import spock.lang.Issue

/**
 * A collection of relationship entities holds relationships of one type, so a comparison on it is made with the
 * identities of the relationships of that type, and never with the nodes they reach or with another type.
 */
@Issue('16584')
class RelationshipCollectionMembershipSpec extends Neo4jGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(NullTestMate, NullTestBond, NullTestFeud)
    }

    private NullTestMate mate(String name) {
        new NullTestMate(name: name).save(flush: true, failOnError: true)
    }

    void "#criterion on a collection of relationship entities compares the identity of the relationship"() {
        given: 'a bond whose identity differs from the identities of the nodes at its ends'
        NullTestMate filler = mate('filler')
        NullTestMate a = mate('a')
        NullTestMate b = mate('b')
        new NullTestBond(from: a, to: b).save(flush: true, failOnError: true)
        NullTestMate.withSession { it.clear() }
        Long bond = NullTestBond.list().first().id
        assert bond != null && bond != b.id && filler.id != null

        expect: 'the relationship is found by its own identity, and not by that of the node it reaches'
        query(criterion, 'connections', bond) == ['a']
        query(criterion, 'connections', b.id) == []

        where:
        criterion << ['inList', 'eq']
    }

    void "#criterion on a collection of relationship entities does not see a relationship of another type"() {
        given: 'only a feud between the two nodes, and no bond'
        mate('filler')
        NullTestMate a = mate('a')
        NullTestMate b = mate('b')
        new NullTestFeud(from: a, to: b).save(flush: true, failOnError: true)
        NullTestMate.withSession { it.clear() }
        Long feud = NullTestFeud.list().first().id
        assert feud != null

        expect:
        query(criterion, 'connections', b.id) == []
        query(criterion, 'connections', feud) == []
        query(criterion, 'feuds', feud) == ['a']

        where:
        criterion << ['inList', 'eq']
    }

    void "ne on a collection of relationship entities is about the relationships of its type"() {
        given: 'a bond and a feud between the same nodes'
        mate('filler')
        NullTestMate a = mate('a')
        NullTestMate b = mate('b')
        new NullTestBond(from: a, to: b).save(flush: true, failOnError: true)
        new NullTestFeud(from: a, to: b).save(flush: true, failOnError: true)
        NullTestMate.withSession { it.clear() }
        Long bond = NullTestBond.list().first().id
        Long feud = NullTestFeud.list().first().id
        assert bond != null && feud != null && bond != feud

        expect: 'the only bond is the one compared with, so no bond differs from it; the feud is not a bond'
        query('ne', 'connections', bond) == []
        query('ne', 'connections', feud) == ['a']
    }

    private static List<String> query(String criterion, String property, Long id) {
        NullTestMate.createCriteria().list {
            if (criterion == 'inList') {
                inList(property, [id])
            } else {
                "$criterion"(property, id)
            }
        }*.name.sort()
    }
}
