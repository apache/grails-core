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

import grails.gorm.annotation.Entity
import org.apache.grails.testing.mongo.AutoStartedMongoSpec
import org.grails.datastore.mapping.mongo.MongoDatastore
import spock.lang.AutoCleanup
import spock.lang.Shared

/**
 * The legacy engine stores a unidirectional collection under the name of the property, whatever field the mapping gives it,
 * so a dotted element of it is a field of the document.
 */
class DottedAssociationLegacyEngineSpec extends AutoStartedMongoSpec {

    @Shared
    @AutoCleanup
    MongoDatastore datastore

    @Override
    boolean shouldInitializeDatastore() {
        false
    }

    void setupSpec() {
        datastore = new MongoDatastore(['grails.mongodb.url': "mongodb://$mongoHost:$mongoPort/dottedLegacy".toString(),
                                        'grails.mongodb.engine': 'mapping'], LegacyRoster, LegacyTeam, LegacyReferrer, LegacyTarget)
    }

    void 'an element of a collection with a renamed field is reached under the name of the property'() {
        given:
        LegacyTeam team
        LegacyRoster.withNewSession {
            team = new LegacyTeam(name: 'red').save(failOnError: true)
            new LegacyRoster(label: 'East', teams: [team]).save(flush: true, failOnError: true)
        }

        expect:
        LegacyRoster.withNewSession {
            LegacyRoster.createCriteria().count { eq('teams.0', team.id) }
        } == 1
    }

    void 'a position of a renamed collection of identifiers reaches that element only, and the warning says so'() {
        given:
        LegacyTeam red
        LegacyTeam blue
        LegacyRoster.withNewSession {
            LegacyRoster.DB.drop()
            red = new LegacyTeam(name: 'red').save(flush: true, failOnError: true)
            blue = new LegacyTeam(name: 'blue').save(flush: true, failOnError: true)
            new LegacyRoster(label: 'East', teams: [red, blue]).save(flush: true, failOnError: true)
        }

        when:
        DottedWarnings run = DottedWarnings.during {
            LegacyRoster.withNewSession { LegacyRoster.createCriteria().count { eq('teams.name', 'red') } }
        }

        then:
        run.messages[0].contains("as in eq('teams.0', id), which matches the first element only")
        LegacyRoster.withNewSession { LegacyRoster.createCriteria().count { eq('teams.0', red.id) } } == 1
        LegacyRoster.withNewSession { LegacyRoster.createCriteria().count { eq('teams.0', blue.id) } } == 0
        LegacyRoster.withNewSession { LegacyRoster.createCriteria().count { eq('teams', red) } } == 0
    }

    void 'a part of a reference in a renamed collection is reached under the name of the property: #part'() {
        given:
        LegacyTarget target
        LegacyReferrer.withNewSession {
            LegacyReferrer.DB.drop()
            target = new LegacyTarget(sourceId: 's', referenceCode: 'r').save(flush: true, failOnError: true)
            new LegacyReferrer(label: 'East', refs: [target]).save(flush: true, failOnError: true)
        }

        when:
        DottedWarnings run = DottedWarnings.during {
            LegacyReferrer.withNewSession {
                LegacyReferrer.createCriteria().count { eq(part, part == 'refs.$id' ? target.id : 'legacyTarget') }
            }
        }

        then:
        run.result == 1
        run.messages == []

        where:
        part << ['refs.$id', 'refs.$ref']
    }

    void 'the advice for a renamed reference collection gives the query of this engine'() {
        given:
        LegacyTarget target
        LegacyReferrer.withNewSession {
            LegacyReferrer.DB.drop()
            target = new LegacyTarget(sourceId: 's', referenceCode: 'r').save(flush: true, failOnError: true)
            new LegacyReferrer(label: 'East', refs: [target]).save(flush: true, failOnError: true)
        }

        when:
        DottedWarnings run = DottedWarnings.during {
            LegacyReferrer.withNewSession { LegacyReferrer.createCriteria().count { eq('refs.sourceId', 's') } }
        }

        then:
        run.messages.size() == 1
        run.messages[0].contains("or eq('refs.\$id', id) with the 'mapping' engine")
        LegacyReferrer.withNewSession { LegacyReferrer.createCriteria().count { eq('refs.$id', target.id) } } == 1
    }
}

@Entity
class LegacyRoster {

    Long id
    String label

    static hasMany = [teams: LegacyTeam]
    static mapping = {
        teams field: 'crew'
    }
}

@Entity
class LegacyTeam {

    Long id
    String name

    static mapping = {
        name field: '0'
    }
}

@Entity
class LegacyReferrer {

    Long id
    String label

    static hasMany = [refs: LegacyTarget]
    static mapping = {
        refs field: 'crew', reference: true
    }
}

@Entity
class LegacyTarget {

    Long id
    String sourceId
    String referenceCode

    static mapping = {
        sourceId field: '$id'
        referenceCode field: '$ref'
    }
}
