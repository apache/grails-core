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
import grails.gorm.DetachedCriteria
import grails.persistence.Entity
import org.bson.Document
import org.grails.datastore.mapping.dirty.checking.DirtyCheckable
import org.apache.grails.data.mongo.core.GrailsDataMongoTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import spock.lang.Issue
import spock.lang.Unroll

/**
 * Tests for usage of assigned identifiers
 */
class AssignedIdentifierSpec extends GrailsDataTckSpec<GrailsDataMongoTckManager> {
    void setupSpec() {
        manager.domainClasses.addAll([River, Lake, Volcano, Delta, Peak])
    }

    void "Test that entities can be saved, retrieved and updated with assigned ids"() {
        when: "An entity is saved with an assigned id"
        def r = new River(name: "Amazon", country: "Brazil")
        r.save flush: true
        manager.session.clear()
        r = River.get("Amazon")

        then: "The entity can be retrieved"
        r != null
        r.name == "Amazon"
        r.country == "Brazil"

        when: "The entity is updated"
        r.country = "Argentina"
        r.save flush: true
        manager.session.clear()
        r = River.get("Amazon")

        then: "The update is applied"
        r != null
        r.name == "Amazon"
        r.country == "Argentina"

        when: "The entity is deleted"
        r.delete(flush: true)

        then: "It is gone"
        River.count() == 0
        River.get("Amazon") == null
    }

    @Issue("GPMONGODB-152")
    void "Test that saving a second object with an assigned identifier produces an error"() {
        when: "An entity is saved with an assigned id"
        def r = new River(name: "Amazon", country: "Brazil")
        r.save flush: true
        manager.session.clear()
        r = River.get("Amazon")

        then: "The entity can be retrieved"
        r != null
        r.name == "Amazon"
        r.country == "Brazil"

        when: "A second object with the same id is saved"
        manager.session.clear()
        r = new River(name: "Amazon", country: "Brazil")
        r.save flush: true

        then: "An error is produced"
        thrown MongoBulkWriteException

        when: "A new session is created"
        def totalRivers = 0
        River.withNewSession {
            r = new River(name: "Nile", country: "Egype")
            r.save flush: true
            totalRivers = River.count()
        }

        then: "It is possible to save new instances"
        totalRivers == 2
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that an instance whose insert was rejected is not a detached instance that a later save updates"() {
        given: "a row with the identifier, and a new instance with the same identifier and another value"
        new River(name: "Amazon", country: "Brazil").save flush: true
        manager.session.clear()
        River rejected = new River(name: "Amazon", country: "Peru")

        when: "the new instance is inserted, and the database rejects the duplicate"
        rejected.save flush: true

        then:
        thrown MongoBulkWriteException

        when: "the same rejected instance is saved in a new session"
        River.withNewSession {
            rejected.save flush: true
        }

        then: "it is still an insert, and it fails the same way"
        thrown MongoBulkWriteException

        when: "the row is read in a new session"
        String country = River.withNewSession { River.get("Amazon").country }

        then: "the original row is unchanged"
        country == "Brazil"
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that an instance loaded in one session and saved after that session was cleared is updated"() {
        given:
        new River(name: "Amazon", country: "Brazil").save flush: true
        manager.session.clear()
        def r = River.get("Amazon")
        manager.session.clear()

        when: "the detached instance is changed and saved"
        r.country = "Argentina"
        r.save flush: true
        manager.session.clear()

        then: "the row is updated rather than inserted again"
        River.count() == 1
        River.get("Amazon").country == "Argentina"
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that a detached instance saved without a change is not inserted again"() {
        given:
        new River(name: "Amazon", country: "Brazil").save flush: true
        manager.session.clear()
        def r = River.get("Amazon")
        manager.session.clear()

        when: "the detached instance is saved as it is"
        r.save flush: true
        manager.session.clear()

        then: "there is still one row, unchanged"
        River.count() == 1
        River.get("Amazon").country == "Brazil"
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that a detached instance whose field was set directly is updated"() {
        given:
        new River(name: "Amazon", country: "Brazil").save flush: true
        manager.session.clear()
        def r = River.get("Amazon")
        manager.session.clear()

        when: "the field is set without the setter and the instance is saved"
        r.@country = "Peru"
        r.save flush: true
        manager.session.clear()

        then: "the row is updated"
        River.count() == 1
        River.get("Amazon").country == "Peru"
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that an instance that was inserted is updated after the session was cleared"() {
        given:
        def r = new River(name: "Amazon", country: "Brazil")
        r.save flush: true
        manager.session.clear()

        when: "the instance that was inserted is changed and saved"
        r.country = "Colombia"
        r.save flush: true
        manager.session.clear()

        then: "the row is updated"
        River.count() == 1
        River.get("Amazon").country == "Colombia"
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that a new instance that tracks changes is inserted, not treated as saved"() {
        given:
        new River(name: "Amazon", country: "Brazil").save flush: true
        manager.session.clear()

        when: "a new instance with the same id tracks a change and is saved"
        def r = new River(name: "Amazon", country: "Brazil")
        ((DirtyCheckable) r).trackChanges()
        r.country = "Peru"
        r.save flush: true

        then: "it is an insert, which the duplicate id rejects"
        thrown MongoBulkWriteException
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that an explicit insert of a detached instance is an insert"() {
        given:
        new River(name: "Amazon", country: "Brazil").save flush: true
        manager.session.clear()
        def r = River.get("Amazon")
        manager.session.clear()
        r.country = "Peru"

        when: "the detached instance is inserted"
        r.insert flush: true

        then: "the duplicate id is rejected"
        thrown MongoBulkWriteException
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    void "Test that an instance that was deleted is inserted again when it is saved"() {
        given:
        def r = new River(name: "Amazon", country: "Brazil")
        r.save flush: true
        manager.session.clear()
        r = River.get("Amazon")
        r.delete flush: true
        manager.session.clear()

        when: "the deleted instance is saved"
        r.save flush: true
        manager.session.clear()

        then: "the row exists again"
        River.count() == 1
        River.get("Amazon").country == "Brazil"
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    @Unroll
    void "Test that saving a #how #type.simpleName whose row was removed by #removal inserts it again"() {
        given: "an instance that is loaded or inserted, and then detached"
        def instance = type.newInstance(id: 'Teide', country: 'Spain')
        instance.save flush: true
        manager.session.clear()
        if (how == 'loaded') {
            instance = type.get('Teide')
            manager.session.clear()
        }

        when: "its row is removed behind its back"
        if (removal == 'a criteria') {
            new DetachedCriteria(type).build { eq 'id', 'Teide' }.deleteAll()
        } else if (removal == 'the driver') {
            type.collection.deleteMany(new Document())
        } else if (removal == 'another instance') {
            type.get('Teide').delete flush: true
        } else {
            instance = type.get('Teide')
            instance.delete flush: true
        }
        manager.session.clear()
        instance.country = 'Italy'
        instance.save flush: true
        manager.session.clear()

        then: "the row is stored again, with the changed value"
        type.count() == 1
        type.get('Teide').country == 'Italy'

        where:
        type  | how        | removal
        Lake  | 'loaded'   | 'a criteria'
        Lake  | 'inserted' | 'a criteria'
        Lake  | 'loaded'   | 'the driver'
        Lake  | 'inserted' | 'the driver'
        Lake  | 'loaded'   | 'another instance'
        Lake  | 'inserted' | 'another instance'
        Lake  | 'loaded'   | 'the same instance'
        Delta | 'loaded'   | 'a criteria'
        Delta | 'inserted' | 'a criteria'
        Delta | 'loaded'   | 'the driver'
        Delta | 'inserted' | 'the driver'
        Delta | 'loaded'   | 'another instance'
        Delta | 'inserted' | 'another instance'
        Delta | 'loaded'   | 'the same instance'
    }

    @Unroll
    void "Test that saving a detached #type.simpleName whose row is still there updates it, and a new one with the same id is refused"() {
        given: "a stored row and its detached instance"
        def stored = type.newInstance(id: 'Teide', country: 'Spain')
        stored.save flush: true
        manager.session.clear()
        def detached = type.get('Teide')
        manager.session.clear()

        when: "the detached instance is saved with a change"
        detached.country = 'Italy'
        detached.save flush: true
        manager.session.clear()

        then: "the row is updated and not duplicated"
        type.count() == 1
        type.get('Teide').country == 'Italy'

        when: "a new instance with the same id is saved, in a session that does not hold the row"
        manager.session.clear()
        type.newInstance(id: 'Teide', country: 'France').save flush: true

        then: "it is refused, as before, and the row is kept"
        thrown(Exception)

        when: "the stored row is read in a session that does not hold the refused instance"
        manager.session.clear()

        then: "it is the row that was updated"
        type.get('Teide').country == 'Italy'

        where:
        type << [Lake, Delta]
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    @Unroll
    void "Test that a detached #how #type.simpleName whose id was changed to the id of another row is refused and the other row is kept"() {
        given: "two stored rows and a detached instance of the first"
        type.newInstance(id: 'Teide', country: 'Spain').save flush: true
        type.newInstance(id: 'Etna', country: 'Italy').save flush: true
        manager.session.clear()
        def detached = type.get('Teide')
        manager.session.clear()

        when: "its id is changed to the id of the second row and it is saved"
        detached.id = 'Etna'
        detached.country = 'Changed'
        detached.save flush: true

        then: "the database refuses it, as it does for any new instance with that id"
        thrown(Exception)

        when: "the rows are read in a session that does not hold the refused instance"
        manager.session.clear()

        then: "both rows are as they were stored"
        type.count() == 2
        type.get('Etna').country == 'Italy'
        type.get('Teide').country == 'Spain'

        where:
        type << [Lake, Delta]
        how = 'loaded'
    }

    @Issue('https://github.com/apache/grails-core/issues/14511')
    @Unroll
    void "Test that a #how instance with a Long assigned id is updated after the session was cleared, and inserted again when its row was removed"() {
        given:
        def peak = new Peak(id: 8848L, country: 'Nepal')
        peak.save flush: true
        manager.session.clear()
        if (how == 'loaded') {
            peak = Peak.get(8848L)
            manager.session.clear()
        }

        when: "the detached instance is saved with a change"
        peak.country = 'China'
        peak.save flush: true
        manager.session.clear()

        then: "the row is updated"
        Peak.count() == 1
        Peak.get(8848L).country == 'China'

        when: "its row is removed behind its back and it is saved again"
        new DetachedCriteria(Peak).build { eq 'id', 8848L }.deleteAll()
        manager.session.clear()
        peak.country = 'Tibet'
        peak.save flush: true
        manager.session.clear()

        then: "the row is stored again"
        Peak.count() == 1
        Peak.get(8848L).country == 'Tibet'

        where:
        how << ['loaded', 'inserted']
    }

    @Issue("GPMONGODB-170")
    void "Test that assigned identifiers work with the constructor"() {
        when: "An entity is saved with an assigned id"
        def l = new Lake(id: "Lake Ontario", country: "Canada")
        l.save flush: true
        manager.session.clear()
        l = Lake.get("Lake Ontario")

        then: "The object is correctly retrieved by assigned id"
        l != null
        l.id == "Lake Ontario"
        l.country == "Canada"
    }

    @Issue("GPMONGODB-170")
    void "Test that assigned identifiers work with property setting"() {
        when: "An entity is saved with an assigned id"
        def l = new Lake(country: "Canada")
        l.id = "Lake Ontario"
        l.save flush: true
        manager.session.clear()
        l = Lake.get("Lake Ontario")

        then: "The object is correctly retrieved by assigned id"
        l != null
        l.id == "Lake Ontario"
        l.country == "Canada"
    }

    void "Test that assigned identifiers work with stateless domains"() {
        when: "A stateless entity is saved with an assigned id"
        Volcano v = new Volcano(country: "Spain")
        v.id = "Teide"
        v.insert(flush: true)
        manager.session.clear()
        v = Volcano.get("Teide")

        then: "The object is correctly retrieved by assigned id"
        v.id == "Teide"
        v.country == "Spain"
    }
}

@Entity
class River {
    String name
    String country
    static mapping = {
        id name: 'name', generator: 'assigned'
    }
}

@Entity
class Lake {
    String id
    String country
    static mapping = {
        id generator: 'assigned'
    }
}

@Entity
class Volcano {

    String id
    String country
    static mapping = {
        id generator: 'assigned'
        stateless true
    }

}

@Entity
class Delta {

    String id
    String country

    static mapping = {
        id generator: 'assigned'
        version false
    }
}

@Entity
class Peak {

    Long id
    String country

    static mapping = {
        id generator: 'assigned'
    }
}
