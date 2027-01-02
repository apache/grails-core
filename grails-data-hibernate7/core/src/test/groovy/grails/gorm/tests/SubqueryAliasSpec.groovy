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
import grails.gorm.tests.entities.Club
import grails.gorm.tests.entities.Team
import grails.gorm.transactions.Rollback
import org.grails.datastore.gorm.query.transform.ApplyDetachedCriteriaTransform
import org.grails.orm.hibernate.HibernateDatastore
import org.springframework.dao.InvalidDataAccessResourceUsageException
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Created by graemerocher on 01/03/2017.
 */
@ApplyDetachedCriteriaTransform
class SubqueryAliasSpec extends Specification {

    @AutoCleanup @Shared HibernateDatastore datastore = new HibernateDatastore(
            Club, Team
    )

    @Shared PlatformTransactionManager transactionManager = datastore.getTransactionManager()

    private static final String WARNING = 'is ignored and the condition is not applied'

    @Rollback
    @Issue('https://github.com/apache/grails-core/issues/16884')
    void "a comparison with the root alias of the enclosing query is left out with a warning"() {
        given:
        Club c = new Club(name: "Manchester United").save()
        new Team(name: "First Team", club: c).save(flush:true)
        Team found = null

        when:
        def output = stderrWhile {
            found = Team.where {
                def t = Team
                name == "First Team"
                exists(Club.where {
                    id == t.club
                }.property('name'))
            }.find()
        }

        then:
        found != null
        output.contains(WARNING)
        output.contains('EqualsProperty(id, t.club)')
        output.contains(Club.name)
    }

    @Rollback
    @Issue('https://github.com/apache/grails-core/issues/16884')
    void "the comparison that is left out does not correlate the subquery, whichever side names the alias"() {
        given:
        Club united = new Club(name: "Manchester United").save()
        new Club(name: "Arsenal").save()
        new Team(name: "First Team", club: united).save()
        new Team(name: "Second Team").save(flush:true)
        List<String> correlated = null
        List<String> reversed = null

        when:
        def output = stderrWhile {
            correlated = Team.where {
                def t = Team
                exists(Club.where {
                    id == t.club
                }.property('name'))
            }.list()*.name.sort()
            reversed = Team.where {
                def t = Team
                exists(Club.where {
                    eqProperty('t.club', 'id')
                }.property('name'))
            }.list()*.name.sort()
        }

        then: 'the team without a club is listed too, as the condition is not applied'
        correlated == ['First Team', 'Second Team']
        reversed == correlated
        output.contains(WARNING)
    }

    @Rollback
    @Unroll
    void "#write with a comparison that would be left out #shape writes nothing"() {
        given:
        Club c = new Club(name: "Manchester United").save()
        new Team(name: "First Team", club: c).save(flush:true)
        def teams = shape == 'under exists' ?
                Team.where {
                    def t = Team
                    exists(Club.where {
                        id == t.club
                    }.property('name'))
                } :
                Team.where {
                    def t = Team
                    name in Team.where {
                        name == t.name
                    }.property('name')
                }

        when:
        write == 'updateAll' ? teams.updateAll(name: 'x') : teams.deleteAll()

        then:
        thrown(InvalidDataAccessResourceUsageException)
        Team.list()*.name == ['First Team']

        where:
        [write, shape] << [['updateAll', 'deleteAll'], ['under exists', 'under in']].combinations()
    }

    @Rollback
    void "a comparison with a property that no query declares is left out with a warning"() {
        given:
        Club c = new Club(name: "Manchester United").save()
        new Team(name: "First Team", club: c).save(flush:true)
        List found = null

        when:
        def output = stderrWhile {
            found = Team.where {
                exists(Club.where {
                    eqProperty('id', 'x.club')
                }.property('name'))
            }.list()
        }

        then:
        found*.name == ["First Team"]
        output.contains(WARNING)
        output.contains('[x.club] is not a property that the query can resolve')
    }

    @Rollback
    void "a property compared by order with a subquery without a projection is compared as before, with a warning"() {
        given:
        Club c = new Club(name: "Manchester United").save()
        new Team(name: "First Team", club: c).save(flush:true)
        List below = null
        List above = null

        when:
        def output = stderrWhile {
            below = Team.createCriteria().list { lt('name', new DetachedCriteria(Club)) }
            above = Team.createCriteria().list { gt('name', new DetachedCriteria(Club)) }
        }

        then: 'the name is compared with the text of the criteria object, which starts with a lower case letter'
        below*.name == ["First Team"]
        above == []
        output.contains('is not run')
    }

    private void twoClubs() {
        Club united = new Club(name: "Manchester United").save()
        Club arsenal = new Club(name: "Arsenal").save()
        new Team(name: "First Team", club: united).save()
        new Team(name: "Second Team", club: arsenal).save(flush: true)
    }

    @Rollback
    @Unroll
    void "#write with a comparison that cannot be resolved beside an instance comparison is rejected: #shape"() {
        given:
        twoClubs()
        DetachedCriteria<Team> criteria = new DetachedCriteria(Team).build(restrictions)

        when:
        write == 'updateAll' ? criteria.updateAll(name: 'hit') : criteria.deleteAll()

        then:
        thrown(InvalidDataAccessResourceUsageException)
        Team.list()*.name.sort() == ["First Team", "Second Team"]

        where:
        [write, row] << [['updateAll', 'deleteAll'], [
                ['misspelled', { eq('club', new DetachedCriteria(Club).build { eq('name', 'Arsenal') })
                    eqProperty('name', 'misspelled') }],
                ['in a subquery', { eq('club', new DetachedCriteria(Club).build { eq('name', 'Arsenal') })
                    exists(new DetachedCriteria(Club).build { eqProperty('name', 'misspelled') }.property('name')) }]
        ]].combinations()
        shape = row[0]
        restrictions = row[1]
    }

    @Rollback
    @Unroll
    void "a text property compared by order with a projected subquery is compared with the criteria text: #use"() {
        given:
        twoClubs()
        DetachedCriteria<Team> criteria = new DetachedCriteria(Team).build {
            lt('name', new DetachedCriteria(Team).build { projections { min('name') } })
        }
        Object result = null

        when: 'no name is below the least one, but both are below the text of the criteria object'
        def output = stderrWhile {
            result = use == 'list' ? criteria.list().size() :
                    use == 'updateAll' ? criteria.updateAll(name: 'hit') : criteria.deleteAll()
        }

        then:
        result == 2
        output.contains(warning)

        where:
        use         | warning
        'list'      | 'is not run'
        'updateAll' | 'compares with the text of the criteria object'
        'deleteAll' | 'compares with the text of the criteria object'
    }

    @Rollback
    @Unroll
    void "a number compared with a subquery that selects text is compared as before, with a warning: #comparison"() {
        given:
        twoClubs()
        List found = null

        when:
        def output = stderrWhile {
            found = Team.createCriteria().list {
                delegate."$comparison"('id', new DetachedCriteria(Team).build { eq('name', 'nobody') }.property('name'))
            }
        }

        then:
        found.size() == size
        output.contains('the database converts one of them')

        where:
        comparison | size
        'inList'   | 0
        'notIn'    | 2
    }

    @Rollback
    void "a text property compared by order with a subquery that selects no text is compared as before"() {
        given:
        twoClubs()

        expect: 'the name is compared with the text of the criteria object, which starts with a lower case letter'
        new DetachedCriteria(Team).build { lt('name', new DetachedCriteria(Team).build { projections { count() } }) }.count() == 2
    }

    @Rollback
    @Unroll
    void "an association compared with a subquery of its class is compared with the instances: #projection"() {
        given:
        twoClubs()
        DetachedCriteria<Club> arsenal = new DetachedCriteria(Club).build { eq('name', 'Arsenal') }

        expect:
        Team.createCriteria().list { eq('club', selected(arsenal)) }*.name == ["Second Team"]
        Team.createCriteria().list { ne('club', selected(arsenal)) }*.name == ["First Team"]

        where:
        projection | selected
        'none'     | { it }
        'id'       | { it.id() }
        'name'     | { it.property('name') }
    }

    @Rollback
    void "an association compared with a subquery of another class is compared with its identifiers, whatever it projects"() {
        given:
        Club united = new Club(name: "Manchester United").save()
        Club arsenal = new Club(name: "Arsenal").save()
        new Team(name: "First Team", club: arsenal).save()
        new Team(name: "Second Team", club: united).save(flush: true)
        DetachedCriteria<Team> first = new DetachedCriteria(Team).build { eq('name', 'First Team') }

        expect:
        Team.findByName("First Team").id == united.id
        Team.createCriteria().list { eq('club', first.property('club')) }*.name == ["Second Team"]
        Team.createCriteria().list { inList('club', first.property('club')) }*.name == ["First Team"]
    }

    @Rollback
    @Unroll
    void "a text property compared with a subquery that selects a number is left to the database: #comparison"() {
        given:
        Club united = new Club(name: "Manchester United").save()
        new Team(name: united.id.toString(), club: united).save()
        new Team(name: "0", club: united).save(flush: true)

        expect:
        Team.createCriteria().list {
            delegate."$comparison"('name', new DetachedCriteria(Club).build { projections { id() } })
        }*.name == [selectsClubId ? united.id.toString() : "0"]

        where:
        comparison | selectsClubId
        'inList'   | true
        'notIn'    | false
    }

    @Rollback
    void "a number compared with a subquery that selects an association logs no conversion warning"() {
        given:
        twoClubs()
        List found = null

        when:
        def output = stderrWhile {
            found = Team.createCriteria().list { inList('id', new DetachedCriteria(Team).build {}.property('club')) }
        }

        then:
        found*.name.sort() == Team.list().findAll { it.id in Team.list()*.club*.id }*.name.sort()
        !output.contains('the database converts one of them')
    }

    @Rollback
    @Unroll
    void "#write with #comparison of a text property and a subquery writes as before, with a warning"() {
        given:
        twoClubs()
        DetachedCriteria<Team> criteria = new DetachedCriteria(Team).build {
            delegate."$comparison"('name', new DetachedCriteria(Team).build { eq('name', 'First Team') }.property('name'))
        }
        Object result = null

        when:
        def output = stderrWhile {
            result = write == 'updateAll' ? criteria.updateAll(name: 'hit') : criteria.deleteAll()
        }

        then:
        result == written
        output.contains('compares with the text of the criteria object')

        where:
        comparison | write       | written
        'eq'       | 'updateAll' | 0
        'eq'       | 'deleteAll' | 0
        'ne'       | 'updateAll' | 2
        'ne'       | 'deleteAll' | 2
    }

    private static String stderrWhile(Closure work) {
        PrintStream original = System.err
        ByteArrayOutputStream captured = new ByteArrayOutputStream()
        System.err = new PrintStream(captured, true)
        try {
            work.call()
        }
        finally {
            System.err = original
        }
        captured.toString()
    }
}
