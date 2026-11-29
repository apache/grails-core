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

import jakarta.persistence.criteria.JoinType

import spock.lang.Unroll

import grails.gorm.DetachedCriteria
import org.apache.grails.data.simple.core.GrailsDataCoreTckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.apache.grails.data.testing.tck.domains.Face
import org.apache.grails.data.testing.tck.domains.Nose
import org.apache.grails.data.testing.tck.domains.Person
import org.apache.grails.data.testing.tck.domains.Pet
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.query.AssociationQuery
import org.grails.datastore.mapping.query.Query
import org.grails.datastore.mapping.query.jpa.JpaQueryBuilder
import org.springframework.dao.InvalidDataAccessResourceUsageException

/**
 * The HQL a bulk delete or update is built from: subqueries, exists, and to-one associations.
 */
class JpaQueryBuilderBulkWriteSpec extends GrailsDataTckSpec<GrailsDataCoreTckManager> {

    private static final String PET = 'org.apache.grails.data.testing.tck.domains.Pet'
    private static final String PERSON = 'org.apache.grails.data.testing.tck.domains.Person'
    private static final String FACE = 'org.apache.grails.data.testing.tck.domains.Face'
    private static final String NOSE = 'org.apache.grails.data.testing.tck.domains.Nose'

    void setupSpec() {
        manager.registerDomainClasses(Person, Pet, Face, Nose)
    }

    private JpaQueryBuilder builder(Class type, DetachedCriteria criteria) {
        PersistentEntity entity = manager.session.mappingContext.getPersistentEntity(type.name)
        new JpaQueryBuilder(entity, criteria.criteria)
    }

    void "a subquery with several criteria joins them with AND"() {
        given:
        DetachedCriteria between = new DetachedCriteria(Person).build {
            gt 'age', 15
            lt 'age', 35
        }.property('firstName')
        DetachedCriteria criteria = new DetachedCriteria(Person).build { 'in'('firstName', between) }

        when:
        def info = builder(Person, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PERSON} person WHERE (person.firstName IN (SELECT person0.firstName FROM ${PERSON} person0 WHERE person0.age > :p1 AND person0.age < :p2))"
        info.parameters == [15, 35]
    }

    void "a subquery without criteria has no WHERE"() {
        given:
        DetachedCriteria all = new DetachedCriteria(Person).property('firstName')
        DetachedCriteria criteria = new DetachedCriteria(Person).build { 'in'('firstName', all) }

        when:
        def info = builder(Person, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PERSON} person WHERE (person.firstName IN (SELECT person0.firstName FROM ${PERSON} person0))"
        info.parameters == []
    }

    void "two subqueries keep their own parameters and aliases in an update"() {
        given:
        DetachedCriteria young = new DetachedCriteria(Person).build { lt 'age', 20 }.property('firstName')
        DetachedCriteria notBob = new DetachedCriteria(Person).build { ne 'firstName', 'Bob' }.property('firstName')
        DetachedCriteria criteria = new DetachedCriteria(Person).build {
            'in'('firstName', young)
            'in'('firstName', notBob)
        }

        when:
        def info = builder(Person, criteria).buildUpdate(lastName: 'X')

        then:
        info.query == "UPDATE ${PERSON} person SET person.lastName=:p1 WHERE (person.firstName IN (SELECT person1.firstName FROM ${PERSON} person1 WHERE person1.age < :p2) AND person.firstName IN (SELECT person2.firstName FROM ${PERSON} person2 WHERE person2.firstName != :p3))"
        info.parameters == ['X', 20, 'Bob']
    }

    void "exists writes an EXISTS subquery"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Person).build {
            exists(new DetachedCriteria(Pet).build { eq 'name', 'Ted' })
            eq 'firstName', 'Bob'
        }

        when:
        def info = builder(Person, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PERSON} person WHERE (EXISTS (SELECT DISTINCT pet0 FROM ${PET} pet0 WHERE pet0.name=:p1) AND person.firstName=:p2)"
        info.parameters == ['Ted', 'Bob']
    }

    void "notExists writes a NOT EXISTS subquery"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Person).build {
            notExists(new DetachedCriteria(Pet).build { eq 'name', 'Ted' })
        }

        when:
        def info = builder(Person, criteria).buildUpdate(lastName: 'X')

        then:
        info.query == "UPDATE ${PERSON} person SET person.lastName=:p1 WHERE (NOT EXISTS (SELECT DISTINCT pet1 FROM ${PET} pet1 WHERE pet1.name=:p2))"
        info.parameters == ['X', 'Ted']
    }

    void "a to-one association block becomes an identifier subquery"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            owner { eq 'lastName', 'Simpson' }
            eq 'name', 'Ted'
        }

        when:
        def info = builder(Pet, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PET} pet WHERE (pet.owner.id IN (SELECT person0.id FROM ${PERSON} person0 WHERE person0.lastName=:p1) AND pet.name=:p2)"
        info.parameters == ['Simpson', 'Ted']
    }

    void "a dotted path through a to-one association becomes the same subquery"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            eq 'name', 'Ted'
            eq 'owner.lastName', 'Simpson'
            lt 'age', 5
        }

        when:
        def info = builder(Pet, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PET} pet WHERE (pet.name=:p1 AND pet.owner.id IN (SELECT person1.id FROM ${PERSON} person1 WHERE person1.lastName=:p2) AND pet.age < :p3)"
        info.parameters == ['Ted', 'Simpson', 5]
    }

    void "an alias of a to-one association resolves the dotted path in an update"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            createAlias('owner', 'o')
            eq 'o.lastName', 'Simpson'
        }

        when:
        def info = builder(Pet, criteria).buildUpdate(name: 'X')

        then:
        info.query.contains("pet.owner.id IN (SELECT person1.id FROM ${PERSON} person1 WHERE person1.lastName=:p2)")
        info.parameters == ['X', 'Simpson']
    }

    void "a dotted path through a to-many association is still refused"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Person).build {
            pets { eq 'name', 'Ted' }
        }

        when:
        builder(Person, criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message == 'Joins cannot be used in a DELETE or UPDATE operation'
    }

    void "a dotted property that is not an association is left to the property check"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build { eq 'name.length', 3 }

        when:
        builder(Pet, criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message.contains('non-existent property')
    }

    void "a property path that starts with a dot is not read as an association path"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build { eq '.lastName', 'Simpson' }

        when:
        builder(Pet, criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message.contains('non-existent property: .lastName')
    }

    void "a to-one association in an or is also required by the statement"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            or {
                owner { eq 'lastName', 'Simpson' }
                eq 'name', 'Ted'
            }
        }

        when:
        def info = builder(Pet, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PET} pet WHERE ((pet.owner.id IN (SELECT person0.id FROM ${PERSON} person0 WHERE person0.lastName=:p1) OR pet.name=:p2)) AND pet.owner.id IN (SELECT person0_1.id FROM ${PERSON} person0_1)"
        info.parameters == ['Simpson', 'Ted']
    }

    void "a negated to-one association is written as NOT IN the rows that do not match"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            not { eq 'owner.lastName', 'Simpson' }
        }

        when:
        def info = builder(Pet, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PET} pet WHERE ( NOT(pet.owner.id NOT IN (SELECT person0.id FROM ${PERSON} person0 WHERE  NOT(person0.lastName=:p1)))) AND pet.owner.id IN (SELECT person0_1.id FROM ${PERSON} person0_1)"
        info.parameters == ['Simpson']
    }

    void "a negated property comparison negates the comparison inside the subquery"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            not { eqProperty 'owner.age', 'age' }
        }

        when:
        def info = builder(Pet, criteria).buildDelete()

        then:
        info.query.contains("pet.owner.id NOT IN (SELECT person0.id FROM ${PERSON} person0 WHERE  NOT(person0.age=pet.age))")
    }

    void "two subqueries at the same position get names of their own"() {
        given:
        DetachedCriteria named = new DetachedCriteria(Person).build { isNotNull 'firstName' }.property('firstName')
        DetachedCriteria criteria = new DetachedCriteria(Person).build {
            'in'('firstName', named)
            'in'('lastName', named)
        }

        when:
        def info = builder(Person, criteria).buildDelete()

        then:
        info.query.contains("SELECT person0.firstName FROM ${PERSON} person0 WHERE")
        info.query.contains("SELECT person0_1.firstName FROM ${PERSON} person0_1 WHERE")
    }

    void "an association block without criteria is refused in an or"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            or {
                owner { }
                eq 'name', 'Ted'
            }
        }

        when:
        builder(Pet, criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message == 'An association block without criteria (owner) cannot be used in an or, or in a not, of a DELETE or UPDATE operation'
    }

    void "a requested left join leaves the association out of what the statement requires"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).join('owner', JoinType.LEFT).build {
            or {
                eq 'owner.lastName', 'Simpson'
                eq 'name', 'Ted'
            }
        }

        when:
        def info = new JpaQueryBuilder(criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PET} pet WHERE ((pet.owner.id IN (SELECT person0.id FROM ${PERSON} person0 WHERE person0.lastName=:p1) OR pet.name=:p2))"
    }

    void "a null test through a requested left join is refused"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).join('owner', JoinType.LEFT).build { isNull 'owner.lastName' }

        when:
        new JpaQueryBuilder(criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message == 'A IsNull criterion through an outer join cannot be used in a DELETE or UPDATE operation'
    }

    @Unroll
    void "a property comparison #operator through a to-one association keeps each side where it was written"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build { "$method"('owner.age', 'age') }

        expect:
        builder(Pet, criteria).buildDelete().query ==
                "DELETE FROM ${PET} pet WHERE (pet.owner.id IN (SELECT person0.id FROM ${PERSON} person0 WHERE person0.age${operator}pet.age))"

        where:
        method       | operator
        'eqProperty' | '='
        'neProperty' | '!='
        'gtProperty' | '>'
        'geProperty' | '>='
        'ltProperty' | '<'
        'leProperty' | '<='
    }

    void "a comparison of two properties of the same association reads both on the association"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build { eqProperty 'owner.firstName', 'owner.lastName' }

        expect:
        builder(Pet, criteria).buildDelete().query.contains('WHERE person0.firstName=person0.lastName)')
    }

    void "a third subquery at the same position is numbered after the second"() {
        given:
        DetachedCriteria named = new DetachedCriteria(Person).build { isNotNull 'firstName' }.property('firstName')
        DetachedCriteria criteria = new DetachedCriteria(Person).build {
            'in'('firstName', named)
            'in'('lastName', named)
            'in'('firstName', named)
        }

        expect:
        builder(Person, criteria).buildDelete().query.contains("SELECT person0_2.firstName FROM ${PERSON} person0_2 WHERE")
    }

    void "an or of one criterion requires the association by itself"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            or { eq 'owner.lastName', 'Simpson' }
        }

        expect:
        builder(Pet, criteria).buildDelete().query ==
                "DELETE FROM ${PET} pet WHERE ((pet.owner.id IN (SELECT person0.id FROM ${PERSON} person0 WHERE person0.lastName=:p1)))"
    }

    void "an association of an association is required inside the required association"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Nose).build {
            or {
                eq 'face.person.lastName', 'Simpson'
                eq 'hasFreckles', true
            }
        }

        when:
        String query = builder(Nose, criteria).buildDelete().query

        then:
        query.contains(" AND nose.face.id IN (SELECT face0_1.id FROM ${FACE} face0_1 WHERE face0_1.person.id IN (SELECT person0_1.id FROM ${PERSON} person0_1))")
    }

    void "an association used in a subquery is required by the subquery"() {
        given:
        DetachedCriteria named = new DetachedCriteria(Pet).build {
            or {
                eq 'owner.lastName', 'Simpson'
                eq 'name', 'Ted'
            }
        }.property('name')
        DetachedCriteria criteria = new DetachedCriteria(Pet).build { 'in'('name', named) }

        expect:
        builder(Pet, criteria).buildDelete().query.contains(" AND pet0.owner.id IN (SELECT person0_1.id FROM ${PERSON} person0_1)))")
    }

    void "a select statement keeps the path of a subquery as it was written"() {
        given:
        DetachedCriteria named = new DetachedCriteria(Pet).build { eq 'owner.lastName', 'Simpson' }.property('name')
        DetachedCriteria criteria = new DetachedCriteria(Pet).build { 'in'('name', named) }

        expect:
        new JpaQueryBuilder(manager.session.mappingContext.getPersistentEntity(Pet.name), criteria.criteria)
                .buildDelete().query.contains('pet0.owner.id IN (SELECT')
    }

    void "a query on an association is written like a block"() {
        given:
        PersistentEntity pet = manager.session.mappingContext.getPersistentEntity(Pet.name)
        AssociationQuery owner = new OwnerQuery(manager.session, pet.getPropertyByName('owner') as Association)
        owner.add(new Query.Equals('lastName', 'Simpson'))
        DetachedCriteria criteria = new DetachedCriteria(Pet)
        criteria.add(owner)

        expect:
        builder(Pet, criteria).buildDelete().query ==
                "DELETE FROM ${PET} pet WHERE (pet.owner.id IN (SELECT person0.id FROM ${PERSON} person0 WHERE person0.lastName=:p1))"
    }

    @Unroll
    void "#comparison on an association read through a left join is written"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).join('owner', JoinType.LEFT)
        criteria.add(new Query.Disjunction([criterion, new Query.Equals('name', 'Ted')]))

        expect:
        new JpaQueryBuilder(criteria).buildDelete().query.startsWith("DELETE FROM ${PET} pet WHERE ((pet.owner.id IN (SELECT")

        where:
        comparison          | criterion
        'an equality'       | new Query.Equals('owner.age', 1)
        'an inequality'     | new Query.NotEquals('owner.age', 1)
        'a greater than'    | new Query.GreaterThan('owner.age', 1)
        'a greater or equal' | new Query.GreaterThanEquals('owner.age', 1)
        'a less than'       | new Query.LessThan('owner.age', 1)
        'a less or equal'   | new Query.LessThanEquals('owner.age', 1)
        'a range'           | new Query.Between('owner.age', 1, 2)
        'a pattern'         | new Query.Like('owner.lastName', 'S%')
        'a list of values'  | new Query.In('owner.age', [1, 2])
        'a property comparison' | new Query.EqualsProperty('owner.age', 'age')
    }

    @Unroll
    void "#comparison on an association read through a left join is refused"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).join('owner', JoinType.LEFT)
        criteria.add(criterion)

        when:
        new JpaQueryBuilder(criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message.contains('through an outer join')

        where:
        comparison           | criterion
        'an empty list'      | new Query.In('owner.age', [])
        'a null value'       | new Query.Equals('owner.age', null)
        'a non-null test'    | new Query.IsNotNull('owner.age')
        'a size'             | new Query.SizeEquals('owner.pets', 0)
    }

    void "a left join of one association does not reach past it"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Nose).join('face', JoinType.LEFT).build {
            isNull 'face.person.lastName'
        }

        when:
        new JpaQueryBuilder(criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message.contains('through an outer join')
    }

    void "a comparison with null is refused on an association and written on the entity"() {
        when:
        builder(Pet, new DetachedCriteria(Pet).build { eq 'name', null }).buildDelete()

        then:
        noExceptionThrown()

        when:
        builder(Pet, new DetachedCriteria(Pet).build { eq 'owner.lastName', null }).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message.contains('(owner.lastName)')
    }

    void "a join type requested inside an association block is refused"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet).build {
            owner {
                join('pets', JoinType.LEFT)
                eq 'lastName', 'Simpson'
            }
        }

        when:
        builder(Pet, criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message.contains('inside an association block (owner)')
    }

    void "a renderer registered for a criterion type writes it into a bulk statement"() {
        given:
        JpaQueryBuilder.registerHqlRenderer(ShoutCriterion) { Query.Criterion criterion, PersistentEntity entity, String logicalName,
                                                              StringBuilder where, int position, List parameters ->
            where.append(logicalName).append('.name = :p').append(++position)
            parameters.add(((ShoutCriterion) criterion).text.toUpperCase())
            position
        }
        DetachedCriteria criteria = new DetachedCriteria(Pet)
        criteria.add(new ShoutCriterion('ted'))
        criteria.add(new Query.Equals('age', 5))

        when:
        def info = builder(Pet, criteria).buildDelete()

        then:
        info.query == "DELETE FROM ${PET} pet WHERE (pet.name = :p1 AND pet.age=:p2)"
        info.parameters == ['TED', 5]
    }

    void "a criterion type with no handler or renderer is refused by name"() {
        given:
        DetachedCriteria criteria = new DetachedCriteria(Pet)
        criteria.add(new UnknownCriterion())

        when:
        builder(Pet, criteria).buildDelete()

        then:
        def e = thrown(InvalidDataAccessResourceUsageException)
        e.message == 'Queries of type UnknownCriterion are not supported by this implementation'
    }

    static class OwnerQuery extends AssociationQuery {
        OwnerQuery(Session session, Association association) {
            super(session, association.associatedEntity, association)
        }
    }

    static class ShoutCriterion implements Query.Criterion {
        final String text

        ShoutCriterion(String text) {
            this.text = text
        }
    }

    static class UnknownCriterion implements Query.Criterion {
    }
}
