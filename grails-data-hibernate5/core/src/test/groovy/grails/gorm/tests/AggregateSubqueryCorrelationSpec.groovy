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

import spock.lang.Issue

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * An aggregate subquery of a where query reads its own rows and compares them with the row of the enclosing query.
 */
@Issue('https://github.com/apache/grails-core/issues/16813')
class AggregateSubqueryCorrelationSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(CorrelatedClub, CorrelatedTeam)
    }

    void "an aggregate subquery is correlated through an association of the enclosing alias: #function"() {
        given:
        CorrelatedClub a = new CorrelatedClub(name: 'A').save(failOnError: true)
        CorrelatedClub b = new CorrelatedClub(name: 'B').save(failOnError: true)
        new CorrelatedTeam(name: 't1', rank: 1, club: a).save(failOnError: true)
        new CorrelatedTeam(name: 't2', rank: 2, club: a).save(failOnError: true)
        new CorrelatedTeam(name: 't3', rank: 3, club: b).save(failOnError: true)
        new CorrelatedTeam(name: 't4', rank: 4, club: b).save(flush: true, failOnError: true)

        expect:
        query.call().list()*.name.sort() == names

        where:
        function | names        | query
        'avg'    | ['t2', 't4'] | { CorrelatedTeam.where { def t = CorrelatedTeam; rank > avg(rank).of { club.id == t.club.id } } }
        'max'    | ['t2', 't4'] | { CorrelatedTeam.where { def t = CorrelatedTeam; rank == max(rank).of { club.id == t.club.id } } }
        'min'    | ['t1', 't3'] | { CorrelatedTeam.where { def t = CorrelatedTeam; rank == min(rank).of { club.id == t.club.id } } }
        'count'  | ['t3', 't4'] | { CorrelatedTeam.where { def t = CorrelatedTeam; rank > count(rank).of { club.id == t.club.id } } }
    }

    void "a subquery that qualifies its own property with this keeps reading its own rows"() {
        given:
        new CorrelatedTeam(name: 't1', rank: 1).save(failOnError: true)
        new CorrelatedTeam(name: 't2', rank: 1).save(flush: true, failOnError: true)
        def ranks = new DetachedCriteria<>(CorrelatedTeam).build { eq('this.name', 't1') }.property('rank')

        when:
        List<String> names = new DetachedCriteria<>(CorrelatedTeam).build { inList('rank', ranks) }.list()*.name.sort()

        then:
        names == ['t1', 't2']
    }
}

@Entity
class CorrelatedClub {
    String name
}

@Entity
class CorrelatedTeam {
    String name
    Integer rank
    CorrelatedClub club
}
