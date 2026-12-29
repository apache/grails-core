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

import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

import jakarta.persistence.criteria.JoinType
import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.hibernate.FetchMode
import org.hibernate.Hibernate
import org.hibernate.metamodel.spi.ValueAccess
import org.hibernate.type.descriptor.WrapperOptions
import org.hibernate.usertype.CompositeUserType
import org.hibernate.usertype.UserType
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
        manager.grailsConfig.grails.gorm.leftJoinAssociationSort = leftJoinSort
        manager.registerDomainClasses(FjFlight, FjLocation, FjTrip, FjHotel, FjParcel, FjRegisteredParcel, FjCrate)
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

    void "a domain typed property that a composite user type stores in columns is not fetch joined by #form of #parcel.simpleName"() {
        given:
        parcel.newInstance(label: 'p', stored: new FjLocation(city: 'x')).save(flush: true, failOnError: true)
        session.clear()

        expect:
        query(parcel)*.stored*.city == ['x']

        where:
        [form, query, parcel] << [
                [['list', { Class type -> type.list() }],
                 ['findAll', { Class type -> type.findAll() }],
                 ['the criteria builder', { Class type -> type.createCriteria().list { } }],
                 ['a where query', { Class type -> type.where { label == 'p' }.list() }],
                 ['a dynamic finder', { Class type -> type.findAllByLabel('p') }]],
                [FjParcel, FjRegisteredParcel]
        ].combinations().collect { [it[0][0], it[0][1], it[1]] }
    }

    void "a domain typed property that a user type stores in a column is returned by #form beside a joined association"() {
        given:
        def owner = new FjLocation(city: 'o').save(failOnError: true)
        new FjCrate(label: 'c', code: new FjLocation(city: 'x'), owner: owner).save(flush: true, failOnError: true)
        session.clear()

        when:
        List<FjCrate> crates = query()

        then:
        crates*.code*.city == ['x']
        Hibernate.isInitialized(crates[0].owner)

        where:
        form                   | query
        'list'                 | { FjCrate.list() }
        'findAll'              | { FjCrate.findAll() }
        'the criteria builder' | { FjCrate.createCriteria().list { } }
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

        then:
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

    void "a locking query does not add the mapped fetch join: #request"() {
        when: 'the query runs with an explicit select, which has no fetch join'
        long before = statements()
        session.clear()
        query.call([destination: 'select'])
        long expected = statements() - before

        and: 'and with the mapping alone'
        session.clear()
        before = statements()
        query.call([:])

        then: 'it takes the same statements: the select that reads the rows locks them'
        statements() - before == expected

        where:
        request            | query
        'list'             | { Map fetch -> FjFlight.list(lock: true, fetch: fetch) }
        'sorted list'      | { Map fetch -> FjFlight.list(sort: 'number', lock: true, fetch: fetch) }
        'paged list'       | { Map fetch -> FjFlight.list(max: 2, lock: true, fetch: fetch) }
        'findAll'          | { Map fetch -> FjFlight.findAll([lock: true, fetch: fetch]) }
        'finder'           | { Map fetch -> FjFlight.findAllByNumberLike('F%', [lock: true, fetch: fetch]) }
        'where query'      | { Map fetch -> FjFlight.where { number != null }.list(lock: true, fetch: fetch) }
        'criteria builder' | { Map fetch -> FjFlight.createCriteria().list {
            lock true
            if (fetch) {
                fetchMode('destination', FetchMode.SELECT)
            }
        } }
    }

    private static final Map<String, Closure> FETCH_REQUESTS = [
        'the criteria builder'        : { String assoc, String mode ->
            FjFlight.createCriteria().list {
                if (mode != 'none') {
                    fetchMode(assoc, mode == 'select' ? FetchMode.SELECT : FetchMode.JOIN)
                }
            }
        },
        'a detached criteria'         : { String assoc, String mode ->
            DetachedCriteria<FjFlight> criteria = new DetachedCriteria<FjFlight>(FjFlight)
            if (mode == 'select') {
                criteria = criteria.select(assoc)
            } else if (mode == 'join') {
                criteria = criteria.join(assoc)
            }
            criteria.list()
        },
        'the fetch argument of list'  : { String assoc, String mode ->
            mode == 'none' ? FjFlight.list() : FjFlight.list(fetch: [(assoc): mode])
        },
        'a where query'               : { String assoc, String mode ->
            mode == 'none' ? FjFlight.where { number != null }.list() : FjFlight.where { number != null }.list(fetch: [(assoc): mode])
        },
        'a dynamic finder'            : { String assoc, String mode ->
            mode == 'none' ? FjFlight.findAllByNumberLike('F%') : FjFlight.findAllByNumberLike('F%', [fetch: [(assoc): mode]])
        },
    ]

    void "the list of flights through #request with #mode for #assoc costs #expectedStatements statements and has #state"() {
        given:
        long before = statements()

        when:
        List<FjFlight> flights = FETCH_REQUESTS[request].call(assoc, mode)
        long used = statements() - before
        List<Boolean> initialized = flights.collect { Hibernate.isInitialized(it."$assoc") }

        then: 'the rows are the same whatever the association is loaded with'
        flights*.number.sort() == ['F1', 'F2', 'F3']

        and: 'a fetch join is one statement; the destination is mapped eager, so a select for it is a statement for each location'
        used == expectedStatements

        and:
        initialized.every { it == loaded }

        where:
        [request, assoc, mode] << [
                FETCH_REQUESTS.keySet().toList(), ['destination', 'origin'], ['none', 'select', 'join']].combinations()
                .findAll { String request, String assoc, String mode ->
                    // a select is a fetch mode of the criteria builder and of the fetch argument of list: through a detached criteria,
                    // a where query and a finder it is a projection of the association with Hibernate 7
                    (mode != 'select' || request in ['the criteria builder', 'the fetch argument of list']) &&
                    // fetchMode(path, JOIN) of the criteria builder does not fetch a lazy association, on 8.0.x as well
                    !(request == 'the criteria builder' && mode == 'join' && assoc == 'origin')
                }
        expectedStatements = (assoc == 'destination' && mode == 'select') ? 4 : 1
        // the destination is mapped eager, so it is loaded with the flights however the query asks; the origin is loaded by a join only
        loaded = assoc == 'destination' || mode == 'join'
        state = loaded ? 'it loaded' : 'it left to load'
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

    void "a select that the caller names keeps the mapped join off: #request"() {
        given:
        long before = statements()

        when:
        List<FjFlight> flights = call.call()
        long used = statements() - before

        then: 'one statement for the flights and one for each destination'
        flights.size() == expected
        used == expected + 1

        where:
        request                                  | call || expected
        'list with a join type for another path' | { FjFlight.list(fetch: [destination: 'select', origin: JoinType.LEFT]) } || 3
        'sorted list with a join of another'     | { FjFlight.list(sort: 'number', fetch: [destination: 'select', origin: 'join']) } || 3
        'findAllWhere'                           | { FjFlight.findAllWhere([number: 'F1'], [fetch: [destination: 'select']]) } || 1
        'sorted findAllWhere'                    | { FjFlight.findAllWhere([number: 'F1'], [sort: 'number', fetch: [destination: 'select']]) } || 1
    }

    void "a select of an embedded property still lists instances: #request"() {
        given:
        new FjHotel(name: 'h', address: new FjAddress(city: 'c'), place: new FjLocation(city: 'p').save()).save(flush: true)
        session.clear()

        expect:
        call.call()*.getClass() == [FjHotel]

        where:
        request             | call
        'list'              | { FjHotel.list(fetch: [address: 'select', place: JoinType.LEFT]) }
        'findAllWhere'      | { FjHotel.findAllWhere([name: 'h'], [fetch: [address: 'select']]) }
        'sorted by name'    | { FjHotel.findAllWhere([name: 'h'], [sort: 'name', fetch: [address: 'lazy']]) }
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

@Entity
class FjHotel {
    String name
    FjAddress address
    FjLocation place

    static embedded = ['address']
}

class FjAddress {
    String city
}

@Entity
class FjParcel {
    String label
    FjLocation stored

    static mapping = {
        stored type: FjLocationType, fetch: 'join'
    }
}

@Entity
class FjRegisteredParcel {
    String label
    FjLocation stored

    static mapping = {
        'user-type'(type: FjLocationType, class: FjLocation)
        stored fetch: 'join'
    }
}

class FjLocationColumns {
    String town
}

class FjLocationType implements CompositeUserType<FjLocation> {

    @Override
    Object getPropertyValue(FjLocation component, int property) {
        component.city
    }

    @Override
    FjLocation instantiate(ValueAccess values) {
        String city = values.getValue(0, String)
        city == null ? null : new FjLocation(city: city)
    }

    @Override
    Class<?> embeddable() {
        FjLocationColumns
    }

    @Override
    Class<FjLocation> returnedClass() {
        FjLocation
    }

    @Override
    boolean equals(FjLocation x, FjLocation y) {
        x?.city == y?.city
    }

    @Override
    int hashCode(FjLocation x) {
        x?.city?.hashCode() ?: 0
    }

    @Override
    FjLocation deepCopy(FjLocation value) {
        value
    }

    @Override
    boolean isMutable() {
        false
    }

    @Override
    Serializable disassemble(FjLocation value) {
        value?.city
    }

    @Override
    FjLocation assemble(Serializable cached, Object owner) {
        cached == null ? null : new FjLocation(city: (String) cached)
    }

    @Override
    FjLocation replace(FjLocation detached, FjLocation managed, Object owner) {
        detached
    }
}

@Entity
class FjCrate {
    String label
    FjLocation code
    FjLocation owner

    static mapping = {
        code type: FjCityCodeType, fetch: 'join'
        owner fetch: 'join'
    }
}

class FjCityCodeType implements UserType<Object> {

    @Override
    int getSqlType() {
        Types.VARCHAR
    }

    @Override
    Class<Object> returnedClass() {
        Object
    }

    @Override
    Object nullSafeGet(ResultSet rs, int position, WrapperOptions options) {
        String city = rs.getString(position)
        city == null ? null : new FjLocation(city: city)
    }

    @Override
    void nullSafeSet(PreparedStatement st, Object value, int index, WrapperOptions options) {
        if (value == null) {
            st.setNull(index, Types.VARCHAR)
        }
        else {
            st.setString(index, ((FjLocation) value).city)
        }
    }

    @Override
    Object deepCopy(Object value) {
        value
    }

    @Override
    boolean isMutable() {
        false
    }
}
