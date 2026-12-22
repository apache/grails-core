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
package org.grails.datastore.gorm.mongo

import com.mongodb.MongoBulkWriteException
import com.mongodb.WriteConcern
import grails.gorm.annotation.Entity
import grails.mongodb.MongoEntity
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.bson.Document
import org.grails.datastore.mapping.core.OptimisticLockingException
import spock.lang.Issue
import spock.lang.Unroll

/**
 * A detached instance with an assigned id: {@code save} decides by its version, {@code merge} by the stored row
 */
@Issue('https://github.com/apache/grails-core/issues/14511')
class DetachedAssignedIdentifierSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([Summit, Mesa, Cliff, Ridge, Crag])
    }

    private static List<String> countries(Class type) {
        type.collection.find().sort(new Document('_id', 1)).into([])*.getString('country')
    }

    private <T> T detachedCopy(Class<T> type, String id, String country) {
        T instance = type.newInstance(country: country)
        instance.id = id
        instance.save(flush: true)
        manager.session.clear()
        T loaded = type.get(id)
        manager.session.clear()
        loaded
    }

    private static <T> T fresh(Class<T> type, String id, String country) {
        T instance = type.newInstance(country: country)
        instance.id = id
        instance
    }

    @Unroll
    void "save updates a versioned instance that was #how before the session was cleared"() {
        given:
        Summit summit = fresh(Summit, 'Teide', 'Spain')
        summit.save(flush: true)
        manager.session.clear()
        if (how == 'loaded') {
            summit = Summit.get('Teide')
            manager.session.clear()
        }

        when:
        summit.country = 'Italy'
        summit.save(flush: true)

        then:
        countries(Summit) == ['Italy']
        summit.version == 1

        where:
        how << ['loaded', 'inserted']
    }

    void "a rejected insert leaves the instance new"() {
        given:
        detachedCopy(Summit, 'Teide', 'Spain')
        Summit duplicate = fresh(Summit, 'Teide', 'Italy')

        when:
        duplicate.save(flush: true)

        then:
        thrown(MongoBulkWriteException)
        duplicate.version == null

        when:
        manager.session.clear()
        duplicate.save(flush: true)

        then:
        thrown(MongoBulkWriteException)
        countries(Summit) == ['Spain']
    }

    void "in one flush only the inserts that were written keep a version"() {
        given:
        detachedCopy(Summit, 'Teide', 'Spain')
        Summit written = fresh(Summit, 'Etna', 'Italy')
        Summit rejected = fresh(Summit, 'Teide', 'France')
        Summit unsent = fresh(Summit, 'Fuji', 'Japan')

        when:
        written.save()
        rejected.save()
        unsent.save()
        manager.session.flush()

        then:
        thrown(MongoBulkWriteException)
        written.version == 0
        rejected.version == null
        unsent.version == null
    }

    @Unroll
    void "saving a rejected instance again is still an insert when the stored row is at version #stored, clear: #clear"() {
        given:
        Summit.collection.insertOne(new Document('_id', 'Teide').append('country', 'Spain').append('version', stored))
        Summit duplicate = fresh(Summit, 'Teide', 'Italy')

        when:
        duplicate.save(flush: true)

        then:
        thrown(MongoBulkWriteException)

        when:
        if (clear) {
            manager.session.clear()
        }
        duplicate.save(flush: true)

        then:
        thrown(MongoBulkWriteException)
        duplicate.version == null
        countries(Summit) == ['Spain']

        where:
        stored | clear
        0L     | false
        2L     | false
        2L     | true
    }

    void "an unacknowledged insert does not give the instance a version"() {
        given:
        Cliff.collection.insertOne(new Document('_id', 'Teide').append('country', 'Spain').append('version', 0L))
        Cliff duplicate = fresh(Cliff, 'Teide', 'Italy')

        when:
        duplicate.save(flush: true)
        manager.session.clear()
        duplicate.country = 'France'
        duplicate.save(flush: true)
        sleep(500)

        then:
        duplicate.version == null
        countries(Cliff) == ['Spain']
    }

    void "a vetoed insert does not give the instance a version"() {
        given:
        Crag crag = fresh(Crag, 'Teide', 'veto')

        when:
        crag.save(flush: true)

        then:
        crag.version == null
        Crag.collection.countDocuments() == 0
    }

    @Unroll
    void "save of a versioned instance whose row was #change is an optimistic locking failure"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        if (change == 'removed') {
            Summit.collection.deleteMany(new Document())
        }
        else {
            Summit other = Summit.get('Teide')
            other.country = 'France'
            other.save(flush: true)
            manager.session.clear()
        }

        when:
        summit.country = 'Italy'
        summit.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        countries(Summit) == rows

        where:
        change    | rows
        'removed' | []
        'changed' | ['France']
    }

    void "saveAll of an unchanged instance whose row was removed is an optimistic locking failure"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        Summit.collection.deleteMany(new Document())

        when:
        Summit.saveAll([summit])
        manager.session.flush()

        then:
        thrown(OptimisticLockingException)
    }

    void "a merge that fails validation does not leave the instance in the session"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')

        when:
        summit.country = null

        then:
        summit.merge() == null
        Summit.get('Teide').country == 'Spain'
    }

    @Unroll
    void "save of a detached #type.simpleName without a version to read is an insert, as before"() {
        given:
        def detached = detachedCopy(type, 'Teide', 'Spain')

        when:
        detached.country = 'Italy'
        detached.save(flush: true)

        then:
        thrown(MongoBulkWriteException)
        countries(type) == ['Spain']

        where:
        type << [Mesa, Ridge]
    }

    void "insert of a detached instance is still an insert"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')

        when:
        summit.insert(flush: true)

        then:
        thrown(MongoBulkWriteException)
    }

    @Unroll
    void "merge updates the stored row of a detached #type.simpleName"() {
        given:
        def detached = detachedCopy(type, 'Teide', 'Spain')

        when:
        detached.country = 'Italy'
        detached.merge(flush: true)

        then:
        countries(type) == ['Italy']

        where:
        type << [Summit, Mesa, Ridge]
    }

    @Unroll
    void "merge of a new #type.simpleName whose id is not stored inserts it"() {
        when:
        fresh(type, 'Teide', 'Spain').merge(flush: true)

        then:
        countries(type) == ['Spain']

        where:
        type << [Summit, Mesa]
    }

    void "merge of a new unversioned instance writes over the stored row"() {
        given:
        detachedCopy(Mesa, 'Teide', 'Spain')

        when:
        fresh(Mesa, 'Teide', 'Italy').merge()
        manager.session.flush()

        then:
        countries(Mesa) == ['Italy']
    }

    void "merge of a new versioned instance does not write over the stored row"() {
        given:
        detachedCopy(Summit, 'Teide', 'Spain')

        when:
        fresh(Summit, 'Teide', 'Italy').merge(flush: true)

        then:
        thrown(MongoBulkWriteException)
        countries(Summit) == ['Spain']
    }

    void "merge of an old versioned copy is an optimistic locking failure"() {
        given:
        Summit old = detachedCopy(Summit, 'Teide', 'Spain')
        Summit other = Summit.get('Teide')
        other.country = 'France'
        other.save(flush: true)
        manager.session.clear()

        when:
        old.country = 'Italy'
        old.merge(flush: true)

        then:
        thrown(OptimisticLockingException)
        countries(Summit) == ['France']
    }

    void "merge of an unversioned instance whose row was removed inserts it again"() {
        given:
        Mesa mesa = detachedCopy(Mesa, 'Teide', 'Spain')
        Mesa.collection.deleteMany(new Document())

        when:
        mesa.merge(flush: true)

        then:
        countries(Mesa) == ['Spain']
    }

    void "merge looks for the row in the database that the write goes to"() {
        given:
        Mesa detached = detachedCopy(Mesa, 'Teide', 'Spain')
        def other = Mesa.DB.name + 'Other'

        when:
        detached.country = 'Italy'
        Mesa.withDatabase(other) {
            detached.merge(flush: true)
        }

        then: "there is no row there, so it is inserted there"
        countries(Mesa) == ['Spain']
        Mesa.withDatabase(other) { countries(Mesa) } == ['Italy']

        cleanup:
        Mesa.withDatabase(other) { Mesa.collection.drop() }
    }
}

@Entity
class Summit implements MongoEntity<Summit> {
    String id
    String country

    static mapping = {
        id generator: 'assigned'
    }
}

@Entity
class Mesa implements MongoEntity<Mesa> {
    String id
    String country

    static mapping = {
        id generator: 'assigned'
        version false
    }
}

@Entity
class Cliff implements MongoEntity<Cliff> {
    String id
    String country

    static mapping = {
        id generator: 'assigned'
        writeConcern WriteConcern.UNACKNOWLEDGED
    }
}

@Entity
class Ridge implements MongoEntity<Ridge> {
    String id
    String country
    long version

    static mapping = {
        id generator: 'assigned'
    }
}

@Entity
class Crag implements MongoEntity<Crag> {
    String id
    String country

    static mapping = {
        id generator: 'assigned'
    }

    def beforeInsert() {
        country != 'veto'
    }
}
