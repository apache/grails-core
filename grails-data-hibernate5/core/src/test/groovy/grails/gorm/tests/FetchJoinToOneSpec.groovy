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
import org.hibernate.Hibernate
import spock.lang.Issue

@Issue('https://github.com/apache/grails-core/issues/14343')
class FetchJoinToOneSpec extends HibernateGormDatastoreSpec {

    /**
     * Whether the specification runs with the {@code grails.gorm.leftJoinAssociationSort} setting, with which a sort by a property
     * of an association joins the association with a left join
     */
    protected boolean isLeftJoinSort() {
        false
    }

    void setupSpec() {
        manager.configuration['grails.gorm.leftJoinAssociationSort'] = leftJoinSort
        manager.registerDomainClasses(FjFlight, FjLocation, FjTrip)
    }

    private long statements() {
        manager.sessionFactory.statistics.prepareStatementCount
    }

    void setup() {
        manager.sessionFactory.statistics.statisticsEnabled = true
        (1..3).each { new FjFlight(number: "F$it", destination: new FjLocation(city: "c$it").save(), origin: new FjLocation(city: "o$it").save()).save() }
        session.flush()
        session.clear()
    }

    void "findAll loads a to-one association mapped with fetch join in one statement"() {
        given:
        long before = statements()

        when:
        List<FjFlight> flights = FjFlight.findAll()
        List<String> cities = flights*.destination*.city

        then:
        cities.sort() == ['c1', 'c2', 'c3']
        statements() - before <= 2
    }

    void "list and the criteria builder honour the mapping too"() {
        when:
        long before = statements()
        FjFlight.list()*.destination*.city
        long listStatements = statements() - before
        session.clear()
        before = statements()
        FjFlight.createCriteria().list { }*.destination*.city

        then: 'the join-mapped association costs no extra statement per row'
        listStatements <= 2
        statements() - before <= 2
    }

    void "the total count of a paged list does not fetch the join-mapped association"() {
        when:
        def flights = FjFlight.list(max: 2)

        then: 'the page holds two flights, and the count counts the three, without a fetch in it'
        flights.size() == 2
        flights.totalCount == 3
    }

    void "the total count of a paged criteria does not fetch the join-mapped association"() {
        when:
        def flights = FjFlight.createCriteria().list(max: 2) { }

        then:
        flights.size() == 2
        flights.totalCount == 3
    }

    void "a sort by a join-mapped association keeps the rows and the first page that the sort has without the mapped fetch: #request"() {
        given: 'a trip whose destination is missing, and two with one'
        new FjTrip(label: 'first', destination: new FjLocation(city: 'A').save()).save()
        new FjTrip(label: 'second', destination: new FjLocation(city: 'B').save()).save()
        new FjTrip(label: 'missing').save()
        session.flush()
        session.clear()

        when:
        long before = statements()
        List<FjTrip> trips = call(request)
        List<String> labels = trips*.label

        then: 'the sort joins the association as it does without the mapped fetch: with the setting the trip without a destination stays, without it the trip is left out'
        leftJoinSort ? labels.sort(false) == ['first', 'missing', 'second'] : labels == ['first', 'second']

        and: 'the mapped fetch still loads the destination of each sorted trip, in the same statement'
        statements() - before <= 2
        trips.findAll { it.destination != null }.every { Hibernate.isInitialized(it.destination) }

        where:
        request << ['list', 'criteria builder', 'dynamic finder', 'where query', 'detached criteria', 'map sort']
    }

    void "the first page and the total of a sort by a join-mapped association are those of the sort without the mapped fetch"() {
        given:
        new FjTrip(label: 'first', destination: new FjLocation(city: 'A').save()).save()
        new FjTrip(label: 'second', destination: new FjLocation(city: 'B').save()).save()
        new FjTrip(label: 'missing').save()
        session.flush()
        session.clear()

        when:
        def page = FjTrip.list(sort: 'destination.city', max: 1)

        then:
        page.size() == 1
        page.totalCount == (leftJoinSort ? 3 : 2)
        page*.label.every { it in ['first', 'second', 'missing'] }
        leftJoinSort || page*.label == ['first']
    }

    private List<FjTrip> call(String request) {
        switch (request) {
            case 'list': return FjTrip.list(sort: 'destination.city')
            case 'criteria builder': return FjTrip.createCriteria().list(sort: 'destination.city') { }
            case 'where query': return FjTrip.where { label != 'none' }.list(sort: 'destination.city')
            case 'detached criteria': return new DetachedCriteria(FjTrip).build { ne('label', 'none') }.list(sort: 'destination.city')
            case 'map sort': return FjTrip.list(sort: 'destination.city', order: 'asc')
            default: return FjTrip.findAllByLabelNotEqual('none', [sort: 'destination.city'])
        }
    }

    @Unroll
    void "a call that locks the rows does not add the mapped fetch join, so the lock stays on the flights alone: #args"() {
        when: 'a locking query selects only from the table of the entity, as it does without the mapping'
        List<FjFlight> flights = FjFlight.withTransaction { FjFlight.list(args + [lock: true]) }

        then: 'the association is not fetched with the rows'
        flights.size() == expected
        flights.every { !Hibernate.isInitialized(it.destination) }

        where:
        args                                 | expected
        [:]                                  | 3
        [max: 2, sort: 'number']             | 2
        [max: 2, offset: 1, sort: 'number']  | 2
    }

    void "findAll with lock keeps the association of the mapping out of the statement"() {
        when:
        List<FjFlight> flights = FjFlight.withTransaction { FjFlight.findAll([lock: true]) }

        then:
        flights.size() == 3
        flights.every { !Hibernate.isInitialized(it.destination) }
    }

    @Unroll
    void "the rows of a #route with lock #lock and #detail are locked as asked and the mapped fetch join follows the lock"() {
        when:
        List<FjFlight> flights = FjFlight.withTransaction { readFlights(route, args + [lock: lock]) }

        then: 'the association of the mapping is fetched with the rows unless the rows are locked'
        flights.size() == expected
        flights.every { Hibernate.isInitialized(it.destination) == !lock }

        where:
        route     | lock  | detail          | args                                 || expected
        'list'    | false | 'no paging'     | [:]                                  || 3
        'list'    | false | 'a page'        | [max: 2, sort: 'number']             || 2
        'findAll' | false | 'no paging'     | [:]                                  || 3
        'findAll' | true  | 'no paging'     | [:]                                  || 3
    }

    void "a locking list that names another association to fetch with a join still fetches that one"() {
        when:
        List<FjFlight> flights = FjFlight.withTransaction { FjFlight.list([lock: true, fetch: [origin: 'join']]) }

        then: 'the argument of the call is honoured, the mapped association is left out'
        flights.size() == 3
        flights.every { Hibernate.isInitialized(it.origin) }
        flights.every { !Hibernate.isInitialized(it.destination) }
    }

    private static List readFlights(String route, Map args) {
        route == 'list' ? FjFlight.list(args) : FjFlight.findAll(args)
    }

    void "an association without fetch join stays lazy"() {
        when:
        long before = statements()
        FjFlight.findAll()*.origin*.city
        long used = statements() - before

        then: 'one statement for the flights, one per origin location'
        used >= 4
    }
}

@Entity
class FjLocation {
    String city
}

@Entity
class FjFlight {
    String number
    FjLocation destination
    FjLocation origin

    static mapping = {
        destination fetch: 'join'
    }
}

@Entity
class FjTrip {
    String label
    FjLocation destination

    static mapping = {
        destination fetch: 'join'
    }

    static constraints = {
        destination nullable: true
    }
}
