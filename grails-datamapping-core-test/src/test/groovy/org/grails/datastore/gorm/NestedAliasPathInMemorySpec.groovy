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
package org.grails.datastore.gorm

import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.simple.SimpleMapDatastore

/**
 * The in-memory datastore cannot follow an association in a property comparison, so a where query that compares with
 * a property of an association of its root alias fails there instead of selecting rows by a missing value.
 */
@Issue('https://github.com/apache/grails-core/issues/16813')
class NestedAliasPathInMemorySpec extends Specification {

    @Shared
    @AutoCleanup
    SimpleMapDatastore datastore = new SimpleMapDatastore(NapClub, NapTeam)

    void "a comparison with a property of an association of the root alias fails: #operator"() {
        when:
        query.call().list()

        then:
        thrown(UnsupportedOperationException)

        where:
        operator | query
        '=='     | { NapTeam.where { def t = NapTeam; name == t.club.name } }
        '!='     | { NapTeam.where { def t = NapTeam; name != t.club.name } }
        '>'      | { NapTeam.where { def t = NapTeam; name > t.club.name } }
        '>='     | { NapTeam.where { def t = NapTeam; name >= t.club.name } }
        '<'      | { NapTeam.where { def t = NapTeam; name < t.club.name } }
        '<='     | { NapTeam.where { def t = NapTeam; name <= t.club.name } }
    }
}

@Entity
class NapClub {
    String name
}

@Entity
class NapTeam {
    String name
    NapClub club
}
