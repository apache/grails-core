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
                                        'grails.mongodb.engine': 'mapping'], LegacyRoster, LegacyTeam)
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
