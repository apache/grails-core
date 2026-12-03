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

import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.transactions.Rollback
import org.grails.orm.hibernate.HibernateDatastore

/**
 * With {@code grails.gorm.leftJoinAssociationInOr}, an association block in an {@code or} requires the associated entity
 * by its mapped identifier. An ordinary property that is named {@code id}, and is not the identifier, must not stand in
 * for it.
 */
@Issue('https://github.com/apache/grails-core/issues/17245')
@Rollback
class LeftJoinInOrMappedIdentifierSpec extends Specification {

    @Shared
    @AutoCleanup
    HibernateDatastore datastore = new HibernateDatastore(
            ['dataSource.dbCreate': 'create-drop', 'grails.gorm.leftJoinAssociationInOr': true], MiClub, MiTeam, MiCompositeClub, MiCompositeTeam)

    private void createTeams() {
        new MiTeam(name: 'Arsenal side', club: new MiClub(code: 'ars', name: 'Arsenal').save(flush: true)).save(flush: true)
        new MiTeam(name: 'Chelsea side', club: new MiClub(code: 'che', name: 'Chelsea').save(flush: true)).save(flush: true)
        new MiTeam(name: 'Unattached').save(flush: true)
    }

    void 'a criteria block in an or finds the entity whose associated class has an ordinary id property'() {
        given:
        createTeams()

        when:
        def found = MiTeam.withCriteria {
            or {
                club { eq('name', 'Arsenal') }
                eq('name', 'Unattached')
            }
        }

        then:
        found*.name.sort() == ['Arsenal side', 'Unattached']
    }

    void 'a where query block in an or finds the entity whose associated class has an ordinary id property'() {
        given:
        createTeams()

        when:
        def found = new DetachedCriteria(MiTeam).build {
            or {
                club { eq('name', 'Arsenal') }
                eq('name', 'Unattached')
            }
        }.list()

        then:
        found*.name.sort() == ['Arsenal side', 'Unattached']
    }

    private void createCompositeTeams() {
        new MiCompositeTeam(name: 'Attached', club: new MiCompositeClub(code: 'a', region: 'north', name: 'Match').save(flush: true)).save(flush: true)
        new MiCompositeTeam(name: 'Unattached').save(flush: true)
    }

    void 'the composite fixture saves and a plain block and a plain property find what they should'() {
        given:
        createCompositeTeams()

        expect:
        MiCompositeTeam.count() == 2
        MiCompositeTeam.withCriteria { club { eq('name', 'Match') } }*.name == ['Attached']
        MiCompositeTeam.withCriteria { eq('name', 'Unattached') }*.name == ['Unattached']
    }

    void 'a criteria block in an or finds the entity whose associated class has an unnamed composite identifier and an ordinary id property'() {
        given:
        createCompositeTeams()

        when:
        def found = MiCompositeTeam.withCriteria {
            or {
                club { eq('name', 'Match') }
                eq('name', 'Unattached')
            }
        }

        then:
        found*.name.sort() == ['Attached', 'Unattached']
    }

    void 'a where query block in an or finds the entity whose associated class has an unnamed composite identifier and an ordinary id property'() {
        given:
        createCompositeTeams()

        when:
        def found = new DetachedCriteria(MiCompositeTeam).build {
            or {
                club { eq('name', 'Match') }
                eq('name', 'Unattached')
            }
        }.list()

        then:
        found*.name.sort() == ['Attached', 'Unattached']
    }

    void 'a block that requires the associated entity still leaves out the entity without it'() {
        given:
        createTeams()

        when:
        def found = MiTeam.withCriteria {
            club { isNotNull('name') }
        }

        then:
        found*.name.sort() == ['Arsenal side', 'Chelsea side']
    }
}

@jakarta.persistence.Entity
class MiClub {
    @jakarta.persistence.Id
    String code
    String id
    String name

    static constraints = {
        id nullable: true
    }
}

@Entity
class MiTeam {
    String name
    MiClub club

    static constraints = {
        club nullable: true
    }
}

@jakarta.persistence.Entity
class MiCompositeClub implements Serializable {
    @jakarta.persistence.Id
    String code
    @jakarta.persistence.Id
    String region
    String id
    String name

    static constraints = {
        id nullable: true
    }
}

@jakarta.persistence.Entity
class MiCompositeTeam {
    @jakarta.persistence.Id
    @jakarta.persistence.GeneratedValue
    Long teamId
    String name
    @jakarta.persistence.ManyToOne
    @jakarta.persistence.JoinColumns([
        @jakarta.persistence.JoinColumn(name = 'club_code', referencedColumnName = 'code'),
        @jakarta.persistence.JoinColumn(name = 'club_region', referencedColumnName = 'region')
    ])
    MiCompositeClub club

    static constraints = {
        club nullable: true
    }
}
