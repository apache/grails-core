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
        output.contains('has no projection')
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
