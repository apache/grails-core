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

import com.mongodb.WriteConcern
import com.mongodb.MongoBulkWriteException
import com.mongodb.client.model.IndexOptions
import grails.gorm.annotation.Entity
import grails.mongodb.MongoEntity
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.bson.Document
import org.grails.datastore.mapping.core.OptimisticLockingException
import spock.lang.Issue
import spock.lang.Unroll

/**
 * A detached instance with an assigned id: {@code save} and {@code merge} decide by its version and the stored row
 */
@Issue('https://github.com/apache/grails-core/issues/14511')
class DetachedAssignedIdentifierSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {

    void setupSpec() {
        manager.domainClasses.addAll([Summit, Mesa, Cliff, Ridge, Crag, SummitVolcano, SummitGlacier])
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

    void "a rejected unacknowledged insert saved again does not write over the stored row"() {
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

    void "save of a versioned instance whose row was changed is an optimistic locking failure"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        Summit other = Summit.get('Teide')
        other.country = 'France'
        other.save(flush: true)
        manager.session.clear()

        when:
        summit.country = 'Italy'
        summit.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        countries(Summit) == ['France']
    }

    void "save of a versioned instance whose row was removed inserts it again"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        Summit.collection.deleteMany(new Document())

        when:
        summit.save(flush: true)

        then:
        countries(Summit) == ['Spain']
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
    void "#method of a detached #type.simpleName without a version to read is an insert, as before"() {
        given:
        def detached = detachedCopy(type, 'Teide', 'Spain')

        when:
        detached.country = 'Italy'
        detached."$method"(flush: true)

        then:
        thrown(MongoBulkWriteException)
        countries(type) == ['Spain']

        where:
        type  | method
        Mesa  | 'save'
        Mesa  | 'merge'
        Ridge | 'save'
        Ridge | 'merge'
    }

    void "insert of a detached instance is still an insert"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')

        when:
        summit.insert(flush: true)

        then:
        thrown(MongoBulkWriteException)
    }

    void "merge updates the stored row of a detached versioned instance"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')

        when:
        summit.country = 'Italy'
        summit.merge(flush: true)

        then:
        countries(Summit) == ['Italy']
    }

    void "merge of a new instance whose id is not stored inserts it"() {
        when:
        fresh(Summit, 'Teide', 'Spain').merge(flush: true)

        then:
        countries(Summit) == ['Spain']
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

    void "retrying after an optimistic locking failure fails again"() {
        given:
        Summit old = detachedCopy(Summit, 'Teide', 'Spain')
        Summit other = Summit.get('Teide')
        other.country = 'France'
        other.save(flush: true)
        manager.session.clear()
        old.country = 'Italy'

        when:
        old.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        old.version == 0L

        when:
        manager.session.clear()
        old.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        countries(Summit) == ['France']
    }

    void "a detached instance takes the new version once the update is flushed, and can be saved again"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        summit.country = 'Italy'

        when:
        summit.save()

        then:
        summit.version == 0L

        when:
        manager.session.flush()

        then:
        summit.version == 1L
        countries(Summit) == ['Italy']

        when:
        manager.session.clear()
        summit.country = 'France'
        summit.save(flush: true)

        then:
        summit.version == 2L
        countries(Summit) == ['France']
    }

    void "an instance inserted by an unacknowledged flush is updated when it is saved again"() {
        given:
        Summit summit = fresh(Summit, 'Teide', 'Spain')
        summit.save()
        manager.session.flush(WriteConcern.UNACKNOWLEDGED)
        sleep(500)

        when:
        summit.country = 'Italy'
        summit.save(flush: true)

        then:
        countries(Summit) == ['Italy']
    }

    private static void changeStoredRow(Class type, String id, String country) {
        type.collection.updateOne(new Document('_id', id), new Document('$set', [country: country, version: 1L]))
    }

    void "a stale update before a rejected write of the same batch keeps its version"() {
        given:
        Summit.collection.createIndex(new Document('country', 1), new IndexOptions().unique(true))
        Summit stale = detachedCopy(Summit, 'Teide', 'Spain')
        detachedCopy(Summit, 'Etna', 'Italy')
        detachedCopy(Summit, 'Fuji', 'Japan')
        changeStoredRow(Summit, 'Teide', 'France')
        Summit current = Summit.get('Etna')
        stale.country = 'Chile'
        current.country = 'Japan'

        when:
        stale.save()
        current.save()
        manager.session.flush()

        then:
        thrown(MongoBulkWriteException)
        stale.version == 0L

        when:
        manager.session.clear()
        stale.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        Summit.collection.find(new Document('_id', 'Teide')).first().getString('country') == 'France'

        cleanup:
        Summit.collection.dropIndexes()
    }

    void "an attached update that failed keeps its version when it is retried detached"() {
        given:
        detachedCopy(Summit, 'Teide', 'Spain')
        Summit summit = Summit.get('Teide')
        changeStoredRow(Summit, 'Teide', 'France')
        summit.country = 'Italy'

        when:
        summit.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        summit.version == 0L

        when:
        manager.session.clear()
        summit.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        countries(Summit) == ['France']
    }

    void "clearing the session forgets a detached save that was not flushed"() {
        given:
        Summit detached = detachedCopy(Summit, 'Teide', 'Spain')
        detached.country = 'Italy'
        detached.save()
        manager.session.clear()
        Summit loaded = Summit.get('Teide')

        when:
        manager.session.flush()

        then:
        manager.session.contains(loaded)
        countries(Summit) == ['Spain']
    }

    void "a detached subclass update does not write over a row that became another subclass"() {
        given:
        SummitVolcano volcano = detachedCopy(SummitVolcano, 'Teide', 'Spain')
        volcano.country = 'Italy'
        volcano.save()
        SummitVolcano.collection.updateOne(new Document('_id', 'Teide'), new Document('$set', [_class: SummitGlacier.gormPersistentEntity.discriminator]))

        when:
        manager.session.flush()

        then:
        thrown(OptimisticLockingException)
        countries(SummitVolcano) == ['Spain']
    }

    void "a detached instance saved without changes is still written only over a row of its class"() {
        given:
        SummitVolcano volcano = detachedCopy(SummitVolcano, 'Teide', 'Spain')
        volcano.trackChanges()
        assert !volcano.hasChanged()
        volcano.save()
        SummitVolcano.collection.updateOne(new Document('_id', 'Teide'), new Document('$set', [_class: SummitGlacier.gormPersistentEntity.discriminator]))

        when:
        volcano.country = 'Italy'
        volcano.save(flush: true)

        then:
        thrown(OptimisticLockingException)
        countries(SummitVolcano) == ['Spain']
    }

    @Unroll
    void "a detached update flushed inside #scope is refused"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        def other = scope == 'withCollection' ? Summit.DB.getCollection('archive') : manager.mongoClient.getDatabase('archive').getCollection(Summit.collection.namespace.collectionName)
        other.drop()
        other.insertOne(new Document('_id', 'Teide').append('country', 'Japan').append('version', 0L))
        summit.country = 'Italy'
        summit.save()

        when:
        Summit."$scope"('archive') {
            manager.session.flush()
        }

        then:
        thrown(OptimisticLockingException)
        summit.version == 0L
        countries(Summit) == ['Spain']
        other.find().first().getString('country') == 'Japan'

        cleanup:
        other.drop()

        where:
        scope << ['withCollection', 'withDatabase']
    }

    void "a detached update that failed is checked again when it is retried in the same session"() {
        given:
        SummitVolcano volcano = detachedCopy(SummitVolcano, 'Teide', 'Spain')
        volcano.country = 'Italy'
        volcano.save()
        SummitVolcano.collection.updateOne(new Document('_id', 'Teide'), new Document('$set', [_class: SummitGlacier.gormPersistentEntity.discriminator]))

        when:
        manager.session.flush()

        then:
        thrown(OptimisticLockingException)

        when:
        volcano.country = 'Japan'
        volcano.save(flush: true)

        then:
        thrown(MongoBulkWriteException)
        countries(SummitVolcano) == ['Spain']
    }

    @Unroll
    void "a detached instance saved inside #scope is inserted, as before, flush: #flush"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        def other = scope == 'withCollection' ? Summit.DB.getCollection('archive') : manager.mongoClient.getDatabase('archive').getCollection(Summit.collection.namespace.collectionName)
        other.drop()
        other.insertOne(new Document('_id', 'Teide').append('country', 'Spain').append('version', 0L))
        summit.country = 'Italy'

        when:
        Summit."$scope"('archive') {
            summit.save(flush: flush)
        }
        manager.session.flush()

        then:
        thrown(MongoBulkWriteException)
        countries(Summit) == ['Spain']
        other.find().first().getString('country') == 'Spain'

        cleanup:
        other.drop()

        where:
        scope            | flush
        'withCollection' | true
        'withCollection' | false
        'withDatabase'   | true
        'withDatabase'   | false
    }

    @Unroll
    void "a detached instance saved after #call is inserted, as before"() {
        given:
        Summit summit = detachedCopy(Summit, 'Teide', 'Spain')
        String collection = Summit.collection.namespace.collectionName
        String database = Summit.DB.name
        def other = call == 'useCollection' ? Summit.DB.getCollection('archive') : manager.mongoClient.getDatabase('archive').getCollection(collection)
        other.drop()
        other.insertOne(new Document('_id', 'Teide').append('country', 'Spain').append('version', 0L))
        summit.country = 'Italy'
        Summit."$call"('archive')

        when:
        summit.save(flush: true)

        then:
        thrown(MongoBulkWriteException)
        other.find().first().getString('country') == 'Spain'

        cleanup:
        Summit."$call"(call == 'useCollection' ? collection : database)
        other.drop()

        where:
        call << ['useCollection', 'useDatabase']
    }

}

@Entity
class Summit implements MongoEntity<Summit> {
    String id
    String country

    static mapping = {
        id generator: 'assigned'
    }
    static constraints = {
        country nullable: false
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
    // declaring the version is not supported: this proves such a class cannot write over a stored row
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

@Entity
class SummitVolcano extends Summit {
}

@Entity
class SummitGlacier extends Summit {
}
