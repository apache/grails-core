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
 * A subquery of a where query that names a nested path of the alias of the enclosing query, {@code t.club.id},
 * is compared through the association of that alias. It used to throw a MissingPropertyException because the
 * transform left {@code t.club.id} as an expression on the class.
 */
@Issue('https://github.com/apache/grails-core/issues/16813')
class NestedAliasPathSubqueryHibernateSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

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

    void "a subquery compares with the id reached through an association of the enclosing alias"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id == t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then: 'only the teams of the club the subquery names are returned'
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery compares with the association of the enclosing alias"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id == t.club && name == 'Arsenal' }.property('name'))
        }.list()

        then:
        teams*.name == ['Arsenal First Team']
    }

    void "a subquery that aliases its own root compares it with a nested path of the enclosing alias"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id == t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then: 'the comparison is kept, so only the teams of the club the subquery names are returned'
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery that aliases its own root compares it with the association of the enclosing alias"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id == t.club && name == 'Arsenal' }.property('name'))
        }.list()

        then:
        teams*.name == ['Arsenal First Team']
    }

    void "the order of the two sides of the comparison does not matter for a subquery that aliases its own root"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id == c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a comparison with a nested path of the enclosing alias is kept next to other criteria of the subquery"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id == t.club.id && name != 'Arsenal' }.property('name'))
        }.list()

        then: 'the comparison and the second criterion both apply'
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the id of the subquery on the right keeps the comparison =="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id == id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the id of the subquery on the right keeps the comparison !="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id != id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the id of the subquery on the right keeps the comparison <"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id < id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == []
    }

    void "a subquery with the nested path of the enclosing alias on the left and the id of the subquery on the right keeps the comparison <="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id <= id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the id of the subquery on the right keeps the comparison >"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id > id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the id of the subquery on the right keeps the comparison >="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id >= id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team', 'United First Team', 'United Reserves']
    }

    void "a subquery with the id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison =="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id == t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison !="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id != t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison >"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id > t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == []
    }

    void "a subquery with the id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison >="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id >= t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison <"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id < t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison <="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { id <= t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team', 'United First Team', 'United Reserves']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the aliased id of the subquery on the right keeps the comparison =="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id == c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the aliased id of the subquery on the right keeps the comparison !="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id != c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the aliased id of the subquery on the right keeps the comparison <"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id < c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == []
    }

    void "a subquery with the nested path of the enclosing alias on the left and the aliased id of the subquery on the right keeps the comparison <="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id <= c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the aliased id of the subquery on the right keeps the comparison >"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id > c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the nested path of the enclosing alias on the left and the aliased id of the subquery on the right keeps the comparison >="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; t.club.id >= c.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team', 'United First Team', 'United Reserves']
    }

    void "a subquery with the aliased id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison =="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id == t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the aliased id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison !="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id != t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the aliased id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison >"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id > t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == []
    }

    void "a subquery with the aliased id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison >="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id >= t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a subquery with the aliased id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison <"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id < t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team']
    }

    void "a subquery with the aliased id of the subquery on the left and the nested path of the enclosing alias on the right keeps the comparison <="() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.id <= t.club.id && name == 'Manchester United' }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team', 'United First Team', 'United Reserves']
    }

    void "an alias declared in one method does not turn a local variable of a later method into an alias"() {
        when: 'a Map named t, while an earlier method of this class declared t as an alias'
        Map t = [club: [name: 'Arsenal']]
        def clubs = Club.where { name == t.club.name }.list()

        then:
        clubs*.name == ['Arsenal']
    }

    void "a property of a collection of the enclosing alias is not written, and the query fails as before"() {
        when: 'a join of a collection would repeat the rows of the enclosing query'
        Team.where {
            def t = Team
            exists(Club.where { name == t.players.name }.property('name'))
        }.list()

        then:
        MissingPropertyException e = thrown()
        e.message.contains('players')
    }

    void "an alias declared in an association block does not reach a later comparison with a map of the same name"() {
        when:
        def teams = Team.where {
            club { def c = Club; name == 'Arsenal' }
            Map c = [club: [name: 'Arsenal First Team']]
            name == c.club.name
        }.list()

        then: 'c is the map, as it was before, and not the alias of the block'
        teams*.name == ['Arsenal First Team']
    }

    void "a this-qualified restriction in an inList or notIn subquery keeps its meaning"() {
        when:
        def inTeams = Team.where {
            def t = Team
            inList('id', Team.where { eq('this.name', 'Arsenal First Team') }.property('id'))
        }.list()
        def notInTeams = Team.where {
            def t = Team
            notIn('id', Team.where { eq('this.name', 'Arsenal First Team') }.property('id'))
        }.list()

        then:
        inTeams*.name == ['Arsenal First Team']
        notInTeams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "an alias of an inList subquery that has the name of the root of another query does not collide"() {
        when:
        def teams = Team.where {
            inList('id', Team.where { createAlias('club', 'Team_alias'); eq('Team_alias.name', 'Arsenal') }.property('id'))
        }.list()

        then:
        teams*.name == ['Arsenal First Team']
    }

    void "an alias declared in an association block is the alias of the subquery inside the block"() {
        when:
        def teams = Team.where {
            club {
                def c = Club
                exists(Club.where { id == c.id && name == 'Arsenal' }.property('id'))
            }
        }.list()

        then:
        teams*.name == ['Arsenal First Team']
    }

    void "a map named like an alias of an earlier subquery is a value"() {
        given:
        Map c = [club: [name: 'Arsenal']]

        when:
        def clubs = Club.where {
            exists(Club.where { def x = Club; x.id == id && name == 'Arsenal' }.property('id'))
            name == c.club.name
        }.list()

        then:
        clubs*.name == ['Arsenal']
    }

    void "an alias in one branch of a condition is not an alias in the other branch"() {
        given:
        boolean useAlias = false

        when:
        def teams = Team.where {
            if (useAlias) {
                def t = Team
                exists(Team.where { club.id == t.club.id }.property('id'))
            } else {
                Map t = [club: [name: 'Arsenal First Team']]
                name == t.club.name
            }
        }.list()

        then:
        teams*.name == ['Arsenal First Team']
    }

    void "a nested alias path outside exists fails as it does without this change"() {
        when:
        Team.where {
            def t = Team
            notExists(Team.where { club.id == t.club.id && name == 'Arsenal First Team' }.property('id'))
        }.list()

        then:
        MissingPropertyException e = thrown()
        e.message.contains('club')
    }

    void "a nested alias path that does not end in the id of the association is not written, and the query gives the rows it gave before"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { def c = Club; c.name == t.club.name }.property('name'))
        }.list()

        then:
        teams*.name.sort() == ['Arsenal First Team', 'United First Team', 'United Reserves']
    }

    void "a comparison that swaps the sides of an alias path is written inside exists only"() {
        when:
        Team.where {
            def t = Team
            notExists(Club.where { t.id == id }.property('name'))
        }.list()

        then:
        thrown(MissingPropertyException)
    }

    void "an aggregate block inside exists does not read the alias of the enclosing query, so an unsupported correlation still throws"() {
        when:
        Team.where {
            def t = Team
            exists(Team.where {
                id == max(id).of { club.id == t.club.id } && name == 'Arsenal First Team'
            }.property('id'))
        }.list()

        then: 'as on 7.0.x: neither United team can match the Arsenal condition, and the correlation is not silently dropped'
        thrown(MissingPropertyException)
    }

    void "a local variable named like a class alias that another method declares is not read as that alias"() {
        given:
        otherMethodAliasesClub()
        Map Club_alias = [id: -1L]

        when:
        def teams = Team.where {
            exists(Club.where { Club_alias.id != id && name == 'Manchester United' }.property('id'))
        }.list()

        then: 'every club id differs from -1, as on 7.0.x'
        teams*.name.sort() == ['Arsenal First Team', 'United First Team', 'United Reserves']
    }

    private static otherMethodAliasesClub() {
        Club.where { def Club_alias = Club; name == 'Arsenal' }
    }

    void "an alias spelled like the root that an intervening query generates is not read as the alias of the outer query"() {
        when:
        Team.where {
            def Team_alias = Team
            exists(Team.where {
                name == 'United First Team' &&
                    exists(Club.where { id == Team_alias.club.id && name == 'Manchester United' }.property('id'))
            }.property('id'))
        }.list()

        then: 'the ambiguous reference is refused, as on 7.0.x, and does not return the Arsenal team'
        thrown(MissingPropertyException)
    }

    void "the same query with another name for the outer alias returns the teams of the club"() {
        when:
        def teams = Team.where {
            def outerTeam = Team
            exists(Team.where {
                name == 'United First Team' &&
                    exists(Club.where { id == outerTeam.club.id && name == 'Manchester United' }.property('id'))
            }.property('id'))
        }.list()

        then: 'the correlation holds: only the teams of the club the innermost query names are returned'
        teams*.name.sort() == ['United First Team', 'United Reserves']
    }

    void "a dynamic finder on a query with a correlated exists keeps the correlation: #finder"() {
        when:
        def teams = Team.where {
            def t = Team
            exists(Club.where { t.club.id == id && name == 'Manchester United' }.property('id'))
        }."$finder"(*args)

        then:
        teams*.name.sort() == expected

        where:
        finder             | args                  | expected
        'findAllByName'    | ['United Reserves']   | ['United Reserves']
        'findAllByName'    | ['Arsenal First Team'] | []
        'findAllByNameLike' | ['%']                | ['United First Team', 'United Reserves']
    }

    void "a dynamic finder on a query with a correlated exists inside #block keeps the correlation and the other criterion: #finder"() {
        when:
        def teams = Team.where {
            def t = Team
            "$block" {
                exists(Club.where { t.club.id == id && name == 'Manchester United' }.property('id'))
                eq('name', other)
            }
        }."$finder"(*args)

        then:
        teams*.name.sort() == expected

        where:
        block | other                | finder              | args                 || expected
        'or'  | 'Arsenal First Team' | 'findAllByNameLike' | ['%']                || ['Arsenal First Team', 'United First Team', 'United Reserves']
        'or'  | 'Arsenal First Team' | 'findAllByName'     | ['Arsenal First Team'] || ['Arsenal First Team']
        'and' | 'United Reserves'    | 'findAllByNameLike' | ['%']                || ['United Reserves']
        'and' | 'United Reserves'    | 'findAllByName'     | ['United First Team'] || []
    }
}
