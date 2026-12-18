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

import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue

/**
 * Where queries that a nested alias path could reach and must leave as 7.0.x had them: a nested path of an alias is
 * written only in the subquery of exists itself, so the same path in an inList or notIn subquery nested in it, or
 * through an alias spelled like the root that a subquery generates, reads as it did. A dynamic finder takes the alias of
 * the where query as its root only when the query compares through that alias, so a this-qualified restriction and a
 * generated association alias keep their meaning. The was column is what 7.0.x gave, measured when the row was written
 * and not asserted: every row here is a result that this change keeps.
 * <p>
 * Fixture: clubs Manchester United and Arsenal; teams United First Team and United Reserves of Manchester United,
 * and Arsenal First Team of Arsenal.
 */
@Issue('https://github.com/apache/grails-core/issues/16813')
class NestedAliasPathScopeHibernateSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([Club, Team])
    }

    void setup() {
        def united = new Club(name: 'Manchester United').save(failOnError: true)
        def arsenal = new Club(name: 'Arsenal').save(failOnError: true)
        new Team(club: united, name: 'United First Team').save(failOnError: true)
        new Team(club: united, name: 'United Reserves').save(failOnError: true)
        new Team(club: arsenal, name: 'Arsenal First Team').save(flush: true, failOnError: true)
        manager.session.clear()
    }

    void "#row"() {
        expect:
        outcome(query) == expected

        where:
        row | was || expected | query
        'an inList nested in exists, t.club.id' | 'throws MissingPropertyException' || 'throws MissingPropertyException' | { -> Team.where { def t = Team; exists(Club.where { inList('id', Team.where { id == t.club.id && name == 'United First Team' }.property('id')) }.property('id')) }.list() }
        'a notIn nested in exists, t.club.id' | 'throws MissingPropertyException' || 'throws MissingPropertyException' | { -> Team.where { def t = Team; exists(Club.where { notIn('id', Team.where { id == t.club.id && name == 'United First Team' }.property('id')) }.property('id')) }.list() }
        'a gtAll nested in exists, t.club.id'          | 'throws MissingPropertyException' || 'throws MissingPropertyException' | { -> Team.where { def t = Team; exists(Club.where { gtAll('id', Team.where { id == t.club.id }.property('id')) }.property('id')) }.list() }
        'an in operator nested in exists, t.club.id'   | 'throws MissingPropertyException' || 'throws MissingPropertyException' | { -> Team.where { def t = Team; exists(Club.where { name in Team.where { id == t.club.id }.property('name') }.property('id')) }.list() }
        'a notExists nested in exists, t.club.id'      | 'throws MissingPropertyException' || 'throws MissingPropertyException' | { -> Team.where { def t = Team; exists(Club.where { notExists(Team.where { id == t.club.id }.property('id')) }.property('id')) }.list() }
        'an alias spelled like the generated root, Team_alias' | 'throws MissingPropertyException' || 'throws MissingPropertyException' | { -> Team.where { def Team_alias = Team; exists(Team.where { id == Team_alias.club.id && name == 'United First Team' }.property('id')) }.list() }
        'the same alias declared in both branches of a condition' | ['Arsenal First Team', 'United First Team', 'United Reserves'] || ['Arsenal First Team', 'United First Team', 'United Reserves'] | { -> Team.where { if (Boolean.TRUE) { def t = Team; exists(Club.where { t.club.id == id && name == 'Manchester United' }.property('id')) } else { def t = Team; exists(Club.where { t.club.id == id && name == 'Arsenal' }.property('id')) } }.list() }
        'a one-level alias of a sibling subquery and a later local map' | 'throws HibernateException' || 'throws HibernateException' | { -> Team.where { exists(Club.where { def c = Club; name == 'Arsenal' }.property('id')); exists(Club.where { Map c = [name: 'Arsenal']; name == c.name }.property('id')) }.list() }
        'a finder on a query with an alias and a this-qualified restriction' | ['Arsenal First Team'] || ['Arsenal First Team'] | { -> Team.where { def t = Team; eq('this.name', 'Arsenal First Team') }.findAllByNameLike('%') }
        'a finder on a query with an alias named like a generated association alias' | ['Arsenal First Team'] || ['Arsenal First Team'] | { -> Team.where { def club_alias0 = Team; club.name == 'Arsenal' }.findAllByNameLike('%') }
        'a finder on a comparison with an aggregate subquery of the alias' | 'throws HibernateException' || 'throws HibernateException' | { -> Team.where { def t = Team; id > max('id').of { club == t.club } }.findAllByNameLike('%') }
        'a finder on a gtAll subquery of the alias'    | 'throws ClassCastException' || 'throws ClassCastException' | { -> Team.where { def t = Team; gtAll('id', Team.where { club == t.club }.property('id')) }.findAllByNameLike('%') }
        'a finder on a query that compares through its alias' | ['Arsenal First Team'] || ['Arsenal First Team'] | { -> Team.where { def t = Team; exists(Club.where { def c = Club; c.id == t.club.id && name == 'Arsenal' }.property('id')) }.findAllByName('Arsenal First Team') }
    }

    private static Object outcome(Closure query) {
        try {
            return query().collect { it.name }.sort()
        } catch (Throwable e) {
            return 'throws ' + e.class.simpleName
        }
    }
}
