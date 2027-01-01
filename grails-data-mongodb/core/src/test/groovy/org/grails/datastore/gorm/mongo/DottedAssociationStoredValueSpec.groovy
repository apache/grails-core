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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.bson.Document
import org.grails.datastore.mapping.mongo.MongoDatastore
import org.grails.datastore.mapping.mongo.config.MongoSettings
import spock.lang.AutoCleanup
import spock.lang.Shared

/**
 * What a document stores under the name of an association decides whether a dotted name on it can be answered: a value
 * without the field cannot, and a {@code ne} on it matches every document, which is logged.
 */
class DottedAssociationStoredValueSpec extends AutoStartedMongoSpec {

    @Shared
    @AutoCleanup
    MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        datastore = new MongoDatastore([
                (MongoSettings.SETTING_HOST): mongoHost,
                (MongoSettings.SETTING_PORT): mongoPort,
        ], ValueCrew, ValueNameOnly, ValueRenamed, ValueNamed, ValueEmbeddedList, ValueEnum, ValueUuid, ValueCalendar, ValueLocale,
                ValueStrings, ValueMap, ValueMember, ValueGuest, ValueStaff, ValueOffice)
    }

    void 'a value that cannot have the field is warned about, and the writes do what they did: #type.simpleName'() {
        given:
        ValueCrew red = ValueCrew.withNewSession {
            type.DB.drop()
            ValueCrew crew = new ValueCrew(name: 'red').save(flush: true, failOnError: true)
            type.newInstance(label: 'East', crew: crew, other: value).save(flush: true, failOnError: true)
            type.newInstance(label: 'West', crew: crew, other: value).save(flush: true, failOnError: true)
            crew
        }

        when:
        DottedWarnings update = DottedWarnings.during {
            type.withNewSession { new DetachedCriteria(type).build { ne('team.id', red.id) }.updateAll(label: 'hit') }
        }
        DottedWarnings delete = DottedWarnings.during {
            type.withNewSession { new DetachedCriteria(type).build { ne('team.id', red.id) }.deleteAll() }
        }

        then:
        update.messages.any { it.contains('[team.id]') }
        delete.messages == []
        update.result == 2
        delete.result == 2

        where:
        type              | value
        ValueNameOnly     | new ValueBadge(name: 'b')
        ValueEmbeddedList | [new ValueBadge(name: 'b')]
        ValueEnum         | ValueShade.RED
        ValueUuid         | UUID.randomUUID()
        ValueCalendar     | Calendar.instance
        ValueLocale       | Locale.FRANCE
        ValueStrings      | ['a', 'b']
    }

    void 'a value that can have the field is still queried: #type.simpleName'() {
        given:
        type.withNewSession {
            type.DB.drop()
            ValueCrew crew = new ValueCrew(name: 'red').save(flush: true, failOnError: true)
            type.newInstance(label: 'East', crew: crew, other: value).save(flush: true, failOnError: true)
        }

        when:
        DottedWarnings run = DottedWarnings.during { type.withNewSession { type.createCriteria().count { eq('team.name', 'red') } } }

        then:
        run.result == 1
        run.messages == []

        where:
        type       | value
        ValueNamed | new ValueTag(name: 'red')
        ValueMap   | [name: 'red']
    }

    void 'a subclass that embeds the inherited association is queried from the root'() {
        given:
        ValueMember.withNewSession {
            ValueMember.DB.drop()
            ValueCrew crew = new ValueCrew(name: 'red').save(flush: true, failOnError: true)
            new ValueMember(label: 'member', team: crew).save(flush: true, failOnError: true)
            new ValueGuest(label: 'guest').save(flush: true, failOnError: true)
            ValueMember.DB.getCollection('valueMember').updateOne(
                    new Document('label', 'guest'), new Document('$set', new Document('team', new Document('name', 'red'))))
        }

        when:
        DottedWarnings run = DottedWarnings.during {
            [ValueMember.withNewSession { ValueMember.createCriteria().count { eq('team.name', 'red') } },
             ValueMember.withNewSession { new DetachedCriteria(ValueMember).build { eq('team.name', 'red') }.count() }]
        }

        then:
        run.result == [1, 1]
        run.messages == []
    }

    void 'a field of a document that is the identifier of the association is queried: #operator'() {
        given:
        ValueStaff.withNewSession {
            ValueStaff.DB.drop()
            ValueOffice.DB.drop()
            ['east', 'west'].each { String zone ->
                ValueOffice office = new ValueOffice(region: zone)
                office.id = new Document('region', zone).append('number', 1)
                office.save(flush: true, failOnError: true)
                new ValueStaff(label: zone, office: office).save(flush: true, failOnError: true)
            }
        }

        when:
        DottedWarnings run = DottedWarnings.during {
            ValueStaff.withNewSession {
                ValueStaff.createCriteria().list { "$operator"('office.region', 'east'); projections { property('label') } }
            }
        }

        then:
        run.result == expected
        run.messages == []

        where:
        operator | expected
        'eq'     | ['east']
        'ne'     | ['west']
    }

    void 'the advice for a renamed collection gives queries that find the instance'() {
        given:
        ValueCrew red = ValueCrew.withNewSession {
            ValueRenamed.DB.drop()
            ValueCrew crew = new ValueCrew(name: 'red').save(flush: true, failOnError: true)
            new ValueRenamed(label: 'East', refs: [crew], members: [crew]).save(flush: true, failOnError: true)
            crew
        }

        when:
        DottedWarnings run = DottedWarnings.during {
            ValueRenamed.withNewSession {
                ValueRenamed.createCriteria().count { eq('refs.name', 'red') }
                ValueRenamed.createCriteria().count { eq('members.name', 'red') }
            }
        }

        then:
        run.messages.size() == 2
        run.messages[0].contains("eq('crewRefs.\$id', id)")
        run.messages[1].contains("eq('members', value)")
        run.messages[1].contains("stores this collection as 'members' and reads it as 'crewIds'")
        ValueRenamed.withNewSession { ValueRenamed.createCriteria().count { eq('crewRefs.$id', red.id) } } == 1
        ValueRenamed.withNewSession { ValueRenamed.createCriteria().count { eq('members', red) } } == 1
    }
}

enum ValueShade {
    RED, BLUE
}

class ValueBadge {
    String name
}

class ValueTag {
    String name
}

@Entity
class ValueCrew {
    Long id
    String name
}

@Entity
class ValueNameOnly {
    Long id
    String label
    ValueCrew team
    ValueBadge other
    static embedded = ['other']
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueNamed {
    Long id
    String label
    ValueCrew team
    ValueTag other
    static embedded = ['other']
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueEmbeddedList {
    Long id
    String label
    ValueCrew team
    List<ValueBadge> other
    static embedded = ['other']
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueEnum {
    Long id
    String label
    ValueCrew team
    ValueShade other
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueUuid {
    Long id
    String label
    ValueCrew team
    UUID other
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueCalendar {
    Long id
    String label
    ValueCrew team
    Calendar other
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueLocale {
    Long id
    String label
    ValueCrew team
    Locale other
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueStrings {
    Long id
    String label
    ValueCrew team
    List<String> other
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueMap {
    Long id
    String label
    ValueCrew team
    Map<String, String> other
    static mapping = { team field: 'crewKey'; other field: 'team' }

    void setCrew(ValueCrew crew) { team = crew }
}

@Entity
class ValueMember {
    Long id
    String label
    ValueCrew team
    static constraints = { team nullable: true }
}

@Entity
class ValueGuest extends ValueMember {
    static embedded = ['team']
}

@Entity
class ValueOffice {
    Document id
    String region
    static mapping = { id generator: 'assigned' }
}

@Entity
class ValueStaff {
    Long id
    String label
    ValueOffice office
}

@Entity
class ValueRenamed {

    Long id
    String label

    static hasMany = [refs: ValueCrew, members: ValueCrew]
    static mapping = {
        refs field: 'crewRefs', reference: true
        members field: 'crewIds'
    }
}
