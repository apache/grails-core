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
package grails.gorm.tests.detachedcriteria

import jakarta.persistence.criteria.JoinType

import spock.lang.Unroll

import org.springframework.dao.InvalidDataAccessResourceUsageException

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import grails.gorm.hibernate.HibernateEntity
import grails.gorm.tests.HibernateGormDatastoreSpec

/**
 * {@code updateAll} and {@code deleteAll} write the rows that {@code list} returns for the same criteria, also when an
 * association is read under {@code or} or {@code not}, inside a subquery, or by a row that has no associated row.
 */
class BulkWriteRowsSpec extends HibernateGormDatastoreSpec {

    def setupSpec() {
        manager.registerDomainClasses(BrCity, BrClub, BrTeam, BrMascot, BrWorker)
    }

    private void seedTeams() {
        BrCity london = new BrCity(name: 'London').save(flush: true)
        BrClub arsenal = new BrClub(name: 'Arsenal', city: london).save(flush: true)
        BrClub chelsea = new BrClub(name: 'Chelsea').save(flush: true)
        BrClub unnamed = new BrClub(city: london).save(flush: true)
        new BrTeam(name: 'arsenal10', wins: 10, club: arsenal).save(flush: true)
        new BrTeam(name: 'arsenal50', wins: 50, club: arsenal).save(flush: true)
        new BrTeam(name: 'chelsea10', wins: 10, club: chelsea).save(flush: true)
        new BrTeam(name: 'unnamed10', wins: 10, club: unnamed).save(flush: true)
        new BrTeam(name: 'stray10', wins: 10).save(flush: true)
        new BrTeam(name: 'stray50', wins: 50).save(flush: true)
        new BrMascot(name: 'Gunner', team: BrTeam.findByName('arsenal10')).save(flush: true)
        manager.session.clear()
    }

    private void seedWorkers() {
        BrWorker top = new BrWorker(name: 'top', age: 60).save(flush: true)
        BrWorker boss = new BrWorker(name: 'boss', age: 50, manager: top).save(flush: true)
        new BrWorker(name: 'worker50', age: 50, manager: boss).save(flush: true)
        new BrWorker(name: 'worker30', age: 30, manager: boss).save(flush: true)
        manager.session.clear()
    }

    private static List<String> readThenUpdate(Class type, DetachedCriteria criteria) {
        List<String> read = criteria.list()*.name.sort()
        type.withSession { it.clear() }
        long updated = criteria.updateAll(marked: true)
        type.withSession { it.clear() }
        List<String> written = type.findAllByMarked(true)*.name.sort()
        assert updated == written.size()
        assert written == read
        read
    }

    @Unroll
    void 'updateAll writes the rows that list returns: #shape'() {
        given:
        seedTeams()

        expect:
        readThenUpdate(BrTeam, criteria()) != null

        where:
        shape                                 | criteria
        'a path'                              | { new DetachedCriteria(BrTeam).build { eq('club.name', 'Arsenal') } }
        'a path in or'                        | { new DetachedCriteria(BrTeam).build { or { eq('club.name', 'Arsenal'); gt('wins', 40) } } }
        'a block in or'                       | { new DetachedCriteria(BrTeam).build { or { club { eq('name', 'Arsenal') }; gt('wins', 40) } } }
        'a negated path'                      | { new DetachedCriteria(BrTeam).build { not { eq('club.name', 'Arsenal') } } }
        'a negated path that matches no club' | { new DetachedCriteria(BrTeam).build { not { eq('club.name', 'Nobody') } } }
        'a negated block that matches no club' | { new DetachedCriteria(BrTeam).build { not { club { eq('name', 'Nobody') } } } }
        'a path in a negated and'             | { new DetachedCriteria(BrTeam).build { not { and { eq('club.name', 'Arsenal'); gt('wins', 40) } } } }
        'a negation of two criteria'          | { new DetachedCriteria(BrTeam).build { not { eq('club.name', 'Arsenal'); gt('wins', 40) } } }
        'a path in and in or'                 | { new DetachedCriteria(BrTeam).build { or { and { eq('club.name', 'Arsenal'); gt('wins', 5) }; gt('wins', 40) } } }
        'a null test on a path in or'         | { new DetachedCriteria(BrTeam).build { or { isNull('club.name'); gt('wins', 40) } } }
        'a nested block in or'                | { new DetachedCriteria(BrTeam).build { or { club { city { eq('name', 'London') } }; gt('wins', 40) } } }
        'a nested path in or'                 | { new DetachedCriteria(BrTeam).build { or { eq('club.city.name', 'London'); gt('wins', 40) } } }
        'a negated nested path'               | { new DetachedCriteria(BrTeam).build { not { eq('club.city.name', 'Nowhere') } } }
        'an or inside a block'                | { new DetachedCriteria(BrTeam).build { club { or { city { eq('name', 'London') }; eq('name', 'Chelsea') } } } }
        'a negation inside a block'           | { new DetachedCriteria(BrTeam).build { club { not { city { eq('name', 'Nowhere') } } } } }
        'a block twice in or'                 | { new DetachedCriteria(BrTeam).build { or { club { eq('name', 'Arsenal') }; club { eq('name', 'Chelsea') } } } }
        'an alias in or'                      | { new DetachedCriteria(BrTeam).build { createAlias('club', 'c'); or { eq('c.name', 'Arsenal'); gt('wins', 40) } } }
        'an alias in a negation'              | { new DetachedCriteria(BrTeam).build { createAlias('club', 'c'); not { eq('c.name', 'Nobody') } } }
        'a comparison on a path in or'        | { new DetachedCriteria(BrTeam).build { or { eqProperty('club.name', 'name'); gt('wins', 40) } } }
        'a negated comparison on a path'      | { new DetachedCriteria(BrTeam).build { not { eqProperty('club.name', 'name') } } }
        'a double negation'                   | { new DetachedCriteria(BrTeam).build { not { not { eq('club.name', 'Arsenal') } } } }
        'a negated or with a nested path'     | { new DetachedCriteria(BrTeam).build { not { or { eq('club.city.name', 'London'); gt('wins', 40) } } } }
        'a negated and of nested criteria'    | { new DetachedCriteria(BrTeam).build { not { and { club { city { eq('name', 'London') } }; eq('club.name', 'Arsenal') } } } }
        'a path to one level and its parent'  | { new DetachedCriteria(BrTeam).build { eq('club.name', 'Arsenal'); or { eq('club.city.name', 'Nowhere'); gt('wins', 5) } } }
        'an empty block beside a criterion'   | { new DetachedCriteria(BrTeam).build { club { }; gt('wins', 5) } }
        'an eager join without a join type'   | { new DetachedCriteria(BrTeam).join('club').build { or { eq('club.name', 'Arsenal'); gt('wins', 40) } } }
        'a requested inner join in or'        | { new DetachedCriteria(BrTeam).join('club', JoinType.INNER).build { or { eq('club.name', 'Arsenal'); gt('wins', 40) } } }
        'a requested left join in a negation' | { new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { not { eq('club.name', 'Nobody') } } }
        'a path to the other side of a one to one' | { new DetachedCriteria(BrTeam).build { or { eq('mascot.name', 'Gunner'); gt('wins', 40) } } }
        'an alias beside a criterion'         | { new DetachedCriteria(BrTeam).build { createAlias('club', 'c'); gt('wins', 5) } }
        'a where query with a path in or'     | { BrTeam.where { club.name == 'Arsenal' || wins > 40 } }
        'a negated where query'               | { BrTeam.where { !(club.name == 'Nobody') } }
        'a where query with a block in or'    | { BrTeam.where { club { name == 'Arsenal' } || wins > 40 } }
        'a requested inner join without a criterion on it' | { new DetachedCriteria(BrTeam).join('club', JoinType.INNER).build { gt('wins', 40) } }
        'a requested inner join and no criteria' | { new DetachedCriteria(BrTeam).join('club', JoinType.INNER) }
        'an eager join beside another criterion' | { new DetachedCriteria(BrTeam).join('club').build { gt('wins', 5) } }
        'a requested inner join of a nested path' | { new DetachedCriteria(BrTeam).join('club.city', JoinType.INNER).build { gt('wins', 5) } }
        'a requested inner join in a subquery'    | {
            def subquery = new DetachedCriteria(BrTeam).join('club', JoinType.INNER).build { gt('wins', 40) }.id()
            new DetachedCriteria(BrTeam).build { inList('id', subquery) }
        }
        'a requested left join and a block in or' | {
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { or { club { eq('name', 'Arsenal') }; gt('wins', 40) } }
        }
        'a range on a path in or'                  | { new DetachedCriteria(BrTeam).build { or { between('club.name', 'A', 'B'); gt('wins', 40) } } }
        'a negated range on a path'                | { new DetachedCriteria(BrTeam).build { not { between('club.name', 'A', 'B') } } }
        'a list of values on a path in or'         | { new DetachedCriteria(BrTeam).build { or { inList('club.name', ['Arsenal']); gt('wins', 40) } } }
        'a negated pattern on a path'              | { new DetachedCriteria(BrTeam).build { not { like('club.name', 'Ars%') } } }
        'a where query with a function in or'      | { BrTeam.where { lower(club.name) == 'arsenal' || wins > 40 } }
        'a range in a block in or'                 | { new DetachedCriteria(BrTeam).build { or { club { between('name', 'A', 'B') }; gt('wins', 40) } } }
        'a subquery with a block in or'       | {
            def subquery = BrTeam.where { club { name == 'Arsenal' } }.id()
            new DetachedCriteria(BrTeam).build { or { inList('id', subquery); eq('name', 'stray10') } }
        }
        'a path in or in a subquery'          | {
            def subquery = new DetachedCriteria(BrTeam).build { or { eq('club.name', 'Arsenal'); gt('wins', 40) } }.id()
            new DetachedCriteria(BrTeam).build { inList('id', subquery) }
        }
        'not in a subquery with a path'       | {
            def subquery = new DetachedCriteria(BrTeam).build { eq('club.name', 'Arsenal') }.id()
            new DetachedCriteria(BrTeam).build { notIn('id', subquery) }
        }
        'exists with a block in the subquery' | {
            def subquery = new DetachedCriteria(BrTeam).build { club { eq('name', 'Arsenal') } }
            new DetachedCriteria(BrTeam).build { exists(subquery); gt('wins', 40) }
        }
        'a requested left join in or'         | {
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { or { eq('club.name', 'Arsenal'); gt('wins', 40) } }
        }
        'a subquery with a requested left join' | {
            def subquery = new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { club { eq('name', 'Arsenal') } }.id()
            new DetachedCriteria(BrTeam).build { or { inList('id', subquery); eq('name', 'stray10') } }
        }
    }

    @Unroll
    void 'updateAll writes the rows that list returns for an association of the same class: #shape'() {
        given:
        seedWorkers()

        expect:
        readThenUpdate(BrWorker, criteria()) != null

        where:
        shape                                          | criteria
        'a comparison with the manager'                | { new DetachedCriteria(BrWorker).build { eqProperty('manager.age', 'age') } }
        'a comparison in a subquery'                   | {
            def subquery = new DetachedCriteria(BrWorker).build { eqProperty('manager.age', 'age') }.id()
            new DetachedCriteria(BrWorker).build { inList('id', subquery) }
        }
        'a comparison in a subquery of a subquery'     | {
            def inner = new DetachedCriteria(BrWorker).build { eqProperty('manager.age', 'age') }.id()
            def middle = new DetachedCriteria(BrWorker).build { inList('id', inner) }.id()
            new DetachedCriteria(BrWorker).build { inList('id', middle) }
        }
        'a comparison with the manager in or'          | { new DetachedCriteria(BrWorker).build { or { eqProperty('manager.age', 'age'); eq('name', 'top') } } }
        'a negated comparison with the manager'        | { new DetachedCriteria(BrWorker).build { not { eqProperty('manager.age', 'age') } } }
        'two comparisons with the manager'             | { new DetachedCriteria(BrWorker).build { geProperty('manager.age', 'age'); neProperty('manager.name', 'name') } }
        'a block of the manager of the manager'        | { new DetachedCriteria(BrWorker).build { manager { manager { eq('name', 'top') } } } }
        'a comparison inside a block of the manager'   | { new DetachedCriteria(BrWorker).build { manager { eqProperty('manager.age', 'age') } } }
        'a negated block of the manager of the manager' | { new DetachedCriteria(BrWorker).build { not { manager { manager { eq('name', 'nobody') } } } } }
        'a negated comparison in a block of the manager' | { new DetachedCriteria(BrWorker).build { not { manager { eqProperty('manager.age', 'age') } } } }
        'a negated comparison in a subquery'           | {
            def subquery = new DetachedCriteria(BrWorker).build { not { eqProperty('manager.age', 'age') } }.id()
            new DetachedCriteria(BrWorker).build { not { inList('id', subquery) } }
        }
        'a block of the manager in or'                 | { new DetachedCriteria(BrWorker).build { or { manager { eq('name', 'top') }; eq('name', 'top') } } }
        'a negated block of the manager'               | { new DetachedCriteria(BrWorker).build { not { manager { eq('name', 'nobody') } } } }
        'a block of the manager in a subquery'         | {
            def subquery = new DetachedCriteria(BrWorker).build { manager { eq('name', 'boss') } }.id()
            new DetachedCriteria(BrWorker).build { or { inList('id', subquery); eq('name', 'top') } }
        }
    }

    @Unroll
    void 'a bulk write is refused rather than writing other rows than list returns: #shape'() {
        given:
        seedTeams()

        when:
        criteria().updateAll(marked: true)

        then:
        InvalidDataAccessResourceUsageException e = thrown()
        e.message.contains(message)

        and:
        BrTeam.findAllByMarked(true).empty

        where:
        shape                                  | message                    | criteria
        'a null test through a left join'      | 'through an outer join'    | {
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { isNull('club.name') }
        }
        'a null value through a left join'     | 'through an outer join'    | {
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { club { isNotNull('name') } }
        }
        'a join type requested in a block'     | 'inside an association block' | {
            new DetachedCriteria(BrTeam).build { club { join('city', JoinType.LEFT); name == 'Chelsea' } }
        }
        'a left join of a nested path'         | 'more than one association' | {
            new DetachedCriteria(BrTeam).join('club.city', JoinType.LEFT).build { or { eq('club.city.name', 'London'); gt('wins', 40) } }
        }
        'a right join'                         | 'right join'               | {
            new DetachedCriteria(BrTeam).join('club', JoinType.RIGHT).build { gt('wins', 40) }
        }
        'a comparison with null on a path'     | 'use isNull or isNotNull'  | {
            new DetachedCriteria(BrTeam).build { or { ne('club.name', null); gt('wins', 40) } }
        }
        'a subquery criterion through a left join' | 'through an outer join' | {
            def names = new DetachedCriteria(BrCity).property('name')
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { club { notIn('name', names) } }
        }
        'a size through a left join'           | 'through an outer join'    | {
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { club { sizeEq('teams', 0) } }
        }
        'a restriction in SQL through a left join' | 'through an outer join' | {
            new DetachedCriteria(BrTeam).join('club', JoinType.LEFT).build { club { sqlRestriction('{alias}.name is null') } }
        }
        'an empty block in or'                 | 'without criteria'         | {
            new DetachedCriteria(BrTeam).build { or { club { }; gt('wins', 40) } }
        }
        'an empty block in a negation'         | 'without criteria'         | { new DetachedCriteria(BrTeam).build { not { club { } } } }
        'an alias of a path through two associations' | 'more than one association' | {
            new DetachedCriteria(BrTeam).build { createAlias('club.city', 'ct') }
        }
    }

    void 'updateAll writes the clubs that list returns for a requested inner join of their teams'() {
        given:
        seedTeams()
        new BrClub(name: 'empty').save(flush: true)
        BrClub.withSession { it.clear() }

        expect:
        readThenUpdate(BrClub, new DetachedCriteria(BrClub).join('teams', JoinType.INNER)) != null
    }

    void 'deleteAll keeps a row that list leaves out because it has no associated row'() {
        given:
        seedTeams()
        BrMascot.findByName('Gunner').delete(flush: true)
        BrTeam.withSession { it.clear() }
        DetachedCriteria<BrTeam> criteria = BrTeam.where { club.name == 'Arsenal' || wins > 40 }
        List<String> read = criteria.list()*.name.sort()
        BrTeam.withSession { it.clear() }

        when:
        long deleted = criteria.deleteAll()
        BrTeam.withSession { it.clear() }

        then:
        deleted == read.size()
        BrTeam.list()*.name.sort() == ['arsenal10', 'arsenal50', 'chelsea10', 'unnamed10', 'stray10', 'stray50'].sort() - read
    }
}

@Entity
class BrCity implements HibernateEntity<BrCity> {
    String name
}

@Entity
class BrClub implements HibernateEntity<BrClub> {
    String name
    BrCity city
    Boolean marked

    static hasMany = [teams: BrTeam]

    static constraints = {
        name nullable: true
        city nullable: true
        marked nullable: true
    }
}

@Entity
class BrTeam implements HibernateEntity<BrTeam> {
    String name
    Integer wins
    BrClub club
    Boolean marked

    static hasOne = [mascot: BrMascot]

    static constraints = {
        club nullable: true
        mascot nullable: true
        marked nullable: true
    }
}

@Entity
class BrMascot implements HibernateEntity<BrMascot> {
    String name
    BrTeam team
}

@Entity
class BrWorker implements HibernateEntity<BrWorker> {
    String name
    Integer age
    BrWorker manager
    Boolean marked

    static constraints = {
        manager nullable: true
        marked nullable: true
    }
}
