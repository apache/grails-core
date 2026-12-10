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

import grails.gorm.DetachedCriteria
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.exceptions.ConfigurationException
import jakarta.persistence.Embeddable
import jakarta.persistence.Embedded
import jakarta.persistence.EmbeddedId
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id
import jakarta.persistence.ManyToOne

/**
 * Hibernate does not compare entities of classes that are not related, so two associations to such classes are
 * compared by their identifiers, one property at a time when the identifier is composite, as Hibernate 5 compares the
 * columns of the foreign keys. An association compared with a value that is not an entity is compared by its
 * identifier.
 */
class SiblingAssociationPropertyComparisonSpec extends HibernateGormDatastoreSpec {

    def setupSpec() {
        manager.registerDomainClasses(SpcLeft, SpcRight, SpcPlainLeft, SpcPlainRight, SpcHolder, SpcOwnerA, SpcOwnerB, SpcRefLeft, SpcRefRight, SpcRefHolder,
                SpcMixed, SpcTextNum, SpcLongPair, SpcIntPair, SpcDoublePair, SpcTypeHolder, SpcInexactHolder, SpcEmbLeft, SpcEmbRight, SpcEmbHolder,
                SpcCharPair, SpcStrPair, SpcDatePair, SpcSqlDatePair, SpcDecimalPair, SpcBoolPair, SpcTextAmount, SpcBoolAmount, SpcFamilyHolder)
    }

    private void seedComposite() {
        SpcLeft left = new SpcLeft(area: 'a', code: 'b').save(flush: true)
        SpcRight same = new SpcRight(area: 'a', code: 'b').save(flush: true)
        SpcRight other = new SpcRight(area: 'c', code: 'd').save(flush: true)
        new SpcHolder(name: 'same', left: left, right: same).save(flush: true)
        new SpcHolder(name: 'other', left: left, right: other).save(flush: true)
        manager.session.clear()
    }

    def 'two associations to sibling classes with a composite id are compared by their identifiers'() {
        given:
        seedComposite()

        expect:
        SpcHolder.withCriteria { eqProperty('left', 'right') }*.name == ['same']
        SpcHolder.withCriteria { neProperty('left', 'right') }*.name == ['other']
    }

    def 'two associations to sibling classes with a composite id are compared by their identifiers in a detached criteria'() {
        given:
        seedComposite()

        expect:
        new DetachedCriteria(SpcHolder).build { eqProperty('left', 'right') }.list()*.name == ['same']
    }

    def 'two associations to sibling classes with a generated id are compared by their identifiers'() {
        given:
        SpcPlainLeft left = new SpcPlainLeft(name: 'l').save(flush: true)
        SpcPlainRight right = new SpcPlainRight(name: 'r').save(flush: true)
        new SpcHolder(name: 'plain', plainLeft: left, plainRight: right).save(flush: true)
        manager.session.clear()
        boolean sameId = left.id == right.id

        expect:
        SpcHolder.withCriteria { eqProperty('plainLeft', 'plainRight') }*.name == (sameId ? ['plain'] : [])
    }

    def 'an association with a composite id and one with a generated id are refused by name, in every form'() {
        given:
        SpcLeft left = new SpcLeft(area: 'a', code: 'b').save(flush: true)
        SpcPlainLeft plain = new SpcPlainLeft(name: 'l').save(flush: true)
        new SpcHolder(name: 'mixed', left: left, plainLeft: plain).save(flush: true)
        manager.session.clear()

        when:
        call.call()

        then: 'the call threw on 8.0.x and still throws, with a message that names the two classes'
        ConfigurationException e = thrown()
        e.message.contains('SpcLeft') && e.message.contains('SpcPlainLeft')

        where:
        call << [
            { -> SpcHolder.withCriteria { eqProperty('left', 'plainLeft') } },
            { -> SpcHolder.withCriteria { neProperty('left', 'plainLeft') } },
            { -> SpcHolder.withCriteria { not { eqProperty('left', 'plainLeft') } } },
            { -> new DetachedCriteria(SpcHolder).build { eqProperty('left', 'plainLeft') }.list() }
        ]
    }

    private void seedTypes() {
        SpcLeft text = new SpcLeft(area: 'a', code: 'b').save(flush: true)
        SpcMixed mixed = new SpcMixed(amount: 1L, code: 'b').save(flush: true)
        SpcTextNum textNum = new SpcTextNum(code: 't', number: 1L).save(flush: true)
        SpcLongPair longPair = new SpcLongPair(amount: 5L, code: 'x').save(flush: true)
        SpcIntPair samePair = new SpcIntPair(amount: 5, code: 'x').save(flush: true)
        SpcIntPair otherPair = new SpcIntPair(amount: 6, code: 'x').save(flush: true)
        new SpcTypeHolder(name: 'texts', leftText: text, mixed: mixed, textNum: textNum).save(flush: true)
        new SpcTypeHolder(name: 'widened', longPair: longPair, intPair: samePair).save(flush: true)
        new SpcTypeHolder(name: 'widened differs', longPair: longPair, intPair: otherPair).save(flush: true)
        new SpcTypeHolder(name: 'nulls', leftText: text).save(flush: true)
        manager.session.clear()
    }

    def 'two composite identifiers whose parts have the same names are compared part by part'() {
        given:
        seedTypes()

        expect: 'the criteria builder and a detached criteria answer alike'
        SpcTypeHolder.withCriteria(criteria)*.name.sort() == expected
        new DetachedCriteria(SpcTypeHolder).build(criteria).list()*.name.sort() == expected

        where:
        [criteria, expected] << [
            [{ eqProperty('longPair', 'intPair') }, ['widened']],
            [{ neProperty('longPair', 'intPair') }, ['widened differs']],
            [{ not { eqProperty('longPair', 'intPair') } }, ['widened differs']]
        ]
    }

    def 'two composite identifiers whose parts have other names are refused, whatever the order of the names, in every form'() {
        given:
        seedTypes()

        when:
        call.call()

        then: 'the parts are not paired by position, so the call throws as it does on 8.0.x, and names the two classes'
        ConfigurationException e = thrown()
        e.message.contains(first) && e.message.contains(second) && e.message.contains('other names')

        where:
        [call, first, second] << [
            [{ -> SpcTypeHolder.withCriteria { eqProperty('leftText', 'mixed') } }, 'SpcLeft', 'SpcMixed'],
            [{ -> SpcTypeHolder.withCriteria { neProperty('leftText', 'mixed') } }, 'SpcLeft', 'SpcMixed'],
            [{ -> SpcTypeHolder.withCriteria { not { eqProperty('leftText', 'mixed') } } }, 'SpcLeft', 'SpcMixed'],
            [{ -> SpcTypeHolder.withCriteria { eqProperty('leftText', 'textNum') } }, 'SpcLeft', 'SpcTextNum'],
            [{ -> new DetachedCriteria(SpcTypeHolder).build { neProperty('leftText', 'textNum') }.list() }, 'SpcLeft', 'SpcTextNum']
        ]
    }

    def 'an integral identifier part and a floating point one are compared as the database compares them'() {
        given: 'a long that a double cannot hold, against the double next to it'
        SpcLongPair longPair = new SpcLongPair(amount: 9007199254740993L, code: 'x').save(flush: true)
        SpcDoublePair doublePair = new SpcDoublePair(amount: 9007199254740992d, code: 'x').save(flush: true)
        new SpcInexactHolder(name: 'big', longPair: longPair, doublePair: doublePair).save(flush: true)
        new SpcInexactHolder(name: 'no double', longPair: longPair).save(flush: true)
        manager.session.clear()

        expect: 'the database does not take the long and the double next to it for equal, so nothing matches ==, and != matches the row that has both associations, not the one with a null'
        SpcInexactHolder.withCriteria { eqProperty('longPair', 'doublePair') }.isEmpty()
        SpcInexactHolder.withCriteria { neProperty('longPair', 'doublePair') }*.name == ['big']
        new DetachedCriteria(SpcInexactHolder).build { eqProperty('longPair', 'doublePair') }.list().isEmpty()
        new DetachedCriteria(SpcInexactHolder).build { neProperty('longPair', 'doublePair') }.list()*.name == ['big']
    }

    def 'two composite identifiers whose embedded parts have different classes are compared by the leaves of those parts'() {
        given: 'the parts have the same leaves in two classes: the same row has equal leaves, the other row differs in one of them'
        SpcEmbLeft left = new SpcEmbLeft(id: new SpcEmbKeyLeft(pos: new SpcPoint(x: 1, y: 2), code: 'a')).save(flush: true)
        SpcEmbRight same = new SpcEmbRight(id: new SpcEmbKeyRight(pos: new SpcSpot(x: 1, y: 2), code: 'a')).save(flush: true)
        SpcEmbRight other = new SpcEmbRight(id: new SpcEmbKeyRight(pos: new SpcSpot(x: 1, y: 3), code: 'a')).save(flush: true)
        new SpcEmbHolder(name: 'same', left: left, right: same).save(flush: true)
        new SpcEmbHolder(name: 'other', left: left, right: other).save(flush: true)
        manager.session.clear()

        expect: 'the criteria builder and a detached criteria answer alike'
        SpcEmbHolder.withCriteria(criteria)*.name.sort() == expected
        new DetachedCriteria(SpcEmbHolder).build(criteria).list()*.name.sort() == expected

        where:
        [criteria, expected] << [
            [{ eqProperty('left', 'right') }, ['same']],
            [{ neProperty('left', 'right') }, ['other']]
        ]
    }

    private void seedAssociationParts() {
        SpcOwnerA ownerA7 = new SpcOwnerA(id: 7L, name: 'a7').save(flush: true, failOnError: true)
        SpcOwnerB ownerB7 = new SpcOwnerB(id: 7L, name: 'b7').save(flush: true, failOnError: true)
        SpcOwnerB ownerB8 = new SpcOwnerB(id: 8L, name: 'b8').save(flush: true, failOnError: true)
        SpcRefLeft left = new SpcRefLeft(owner: ownerA7, code: 'x').save(flush: true, failOnError: true)
        SpcRefRight same = new SpcRefRight(owner: ownerB7, code: 'x').save(flush: true, failOnError: true)
        SpcRefRight otherOwner = new SpcRefRight(owner: ownerB8, code: 'x').save(flush: true, failOnError: true)
        SpcRefRight otherCode = new SpcRefRight(owner: ownerB7, code: 'y').save(flush: true, failOnError: true)
        new SpcRefHolder(name: 'same', leftRef: left, rightRef: same).save(flush: true, failOnError: true)
        new SpcRefHolder(name: 'otherOwner', leftRef: left, rightRef: otherOwner).save(flush: true, failOnError: true)
        new SpcRefHolder(name: 'otherCode', leftRef: left, rightRef: otherCode).save(flush: true, failOnError: true)
        manager.session.clear()
    }

    def 'two associations whose composite ids start with an association to different classes are compared by the identifiers of those parts too'() {
        given: 'the owners have the same id 7 on the first two rows and 7 and 8 on the second'
        seedAssociationParts()

        expect:
        SpcRefHolder.withCriteria { eqProperty('leftRef', 'rightRef') }*.name == ['same']
        SpcRefHolder.withCriteria { neProperty('leftRef', 'rightRef') }*.name.sort() == ['otherCode', 'otherOwner']
    }

    def 'two associations whose composite ids start with an association are compared the same way in a detached criteria'() {
        given:
        seedAssociationParts()

        expect:
        new DetachedCriteria(SpcRefHolder).build { eqProperty('leftRef', 'rightRef') }.list()*.name == ['same']
    }

    private static final List<Map> NULLABLE_PAIRS = [
        [holder: SpcHolder, left: 'left', right: 'right',
         makeLeft: { new SpcLeft(area: 'a', code: 'b').save(flush: true) },
         makeRight: { new SpcRight(area: 'c', code: 'd').save(flush: true) }],
        [holder: SpcTypeHolder, left: 'longPair', right: 'intPair',
         makeLeft: { new SpcLongPair(amount: 5L, code: 'x').save(flush: true) },
         makeRight: { new SpcIntPair(amount: 6, code: 'x').save(flush: true) }]
    ]

    /**
     * SQL three-valued logic over the two associations. The comparison and its negation are unknown when an association
     * is null, so no row with a null is matched, except where the form adds a test of the null itself: the row is then
     * matched when that test is true and the other branch is not false.
     */
    private static boolean rowMatches(String state, String form) {
        if (form == 'orIsNull') {
            return state in ['present', 'rightNull', 'bothNull']
        }
        return state == 'present' && form in ['ne', 'notEq']
    }

    def 'a row with a null association is matched only as SQL matches it, in every form of the comparison: #left #right #state #form #api'() {
        given: 'one row, whose two associations differ when both are there'
        Object holder = pair.holder.newInstance(name: 'row')
        if (state in ['present', 'rightNull']) {
            holder[pair.left] = pair.makeLeft()
        }
        if (state in ['present', 'leftNull']) {
            holder[pair.right] = pair.makeRight()
        }
        holder.save(flush: true)
        manager.session.clear()
        String l = pair.left
        String r = pair.right
        Closure criteria = [
            eq: { eqProperty(l, r) },
            ne: { neProperty(l, r) },
            notEq: { not { eqProperty(l, r) } },
            notNe: { not { neProperty(l, r) } },
            orIsNull: { or { not { eqProperty(l, r) }; isNull(r) } }
        ][form]

        expect: 'a null makes the comparison unknown, and its negation is unknown too'
        (api == 'criteria' ? pair.holder.withCriteria(criteria) : new DetachedCriteria(pair.holder).build(criteria).list())*.name == expected

        where:
        [pair, state, form, api] << [NULLABLE_PAIRS, ['present', 'leftNull', 'rightNull', 'bothNull'], ['eq', 'ne', 'notEq', 'notNe', 'orIsNull'], ['criteria', 'detached']].combinations()
        left = pair.left
        right = pair.right
        expected = rowMatches(state, form) ? ['row'] : []
    }

    /**
     * Two parts of identifiers are compared when Hibernate compares them in a query written by hand: a Character and a String are
     * both text, a LocalDate and a java.sql.Date are both a date, and a Long, an Integer, a Double and a BigDecimal are all numbers,
     * so the rows with the same value are equal; a text and a number, and a boolean and a number, are refused by Hibernate, so those
     * two are refused with a ConfigurationException. The pairs are not sorted into families
     * by the handler, so the table does not repeat a table of families: {@code compared} is what the HQL of the pair says, checked below.
     */
    private static final List<Map> FAMILY_PAIRS = [
        [name: 'a Character and a String', left: 'charPair', right: 'strPair', leftPart: 'letter', rightPart: 'letter', compared: true,
         makeLeft: { String v -> new SpcCharPair(letter: v as Character, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcStrPair(letter: v, code: 'x').save(flush: true) }, same: 'a', other: 'b'],
        [name: 'a LocalDate and a java.sql.Date', left: 'datePair', right: 'sqlDatePair', leftPart: 'dated', rightPart: 'dated', compared: true,
         makeLeft: { String v -> new SpcDatePair(dated: java.time.LocalDate.parse(v), code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcSqlDatePair(dated: java.sql.Date.valueOf(v), code: 'x').save(flush: true) }, same: '2026-01-02', other: '2026-01-03'],
        [name: 'an Integer and a Long', left: 'intPair', right: 'longPair', leftPart: 'amount', rightPart: 'amount', compared: true,
         makeLeft: { String v -> new SpcIntPair(amount: v as Integer, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcLongPair(amount: v as Long, code: 'x').save(flush: true) }, same: '5', other: '6'],
        [name: 'a Long and a Double', left: 'longPair', right: 'doublePair', leftPart: 'amount', rightPart: 'amount', compared: true,
         makeLeft: { String v -> new SpcLongPair(amount: v as Long, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcDoublePair(amount: v as Double, code: 'x').save(flush: true) }, same: '5', other: '6'],
        [name: 'an Integer and a Double', left: 'intPair', right: 'doublePair', leftPart: 'amount', rightPart: 'amount', compared: true,
         makeLeft: { String v -> new SpcIntPair(amount: v as Integer, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcDoublePair(amount: v as Double, code: 'x').save(flush: true) }, same: '5', other: '6'],
        [name: 'a Long and a BigDecimal', left: 'longPair', right: 'decimalPair', leftPart: 'amount', rightPart: 'amount', compared: true,
         makeLeft: { String v -> new SpcLongPair(amount: v as Long, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcDecimalPair(amount: v as BigDecimal, code: 'x').save(flush: true) }, same: '5', other: '6'],
        [name: 'a Double and a BigDecimal', left: 'doublePair', right: 'decimalPair', leftPart: 'amount', rightPart: 'amount', compared: true,
         makeLeft: { String v -> new SpcDoublePair(amount: v as Double, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcDecimalPair(amount: v as BigDecimal, code: 'x').save(flush: true) }, same: '5', other: '6'],
        [name: 'a String and a Long', left: 'textAmount', right: 'longPair', leftPart: 'amount', rightPart: 'amount', compared: false,
         makeLeft: { String v -> new SpcTextAmount(amount: v, code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcLongPair(amount: v as Long, code: 'x').save(flush: true) }, same: '5', other: '6'],
        [name: 'a Boolean and an Integer', left: 'boolAmount', right: 'intPair', leftPart: 'amount', rightPart: 'amount', compared: false,
         makeLeft: { String v -> new SpcBoolAmount(amount: v == '1', code: 'x').save(flush: true) },
         makeRight: { String v -> new SpcIntPair(amount: v as Integer, code: 'x').save(flush: true) }, same: '1', other: '0'],
    ]

    def 'a pair of identifier parts is compared exactly when Hibernate accepts the comparison of the two properties written by hand: #name'() {
        when:
        Throwable refused = null
        try {
            manager.hibernateSession.createQuery("select h.label from SpcFamilyHolder h where h.${pair.left}.${pair.leftPart} = h.${pair.right}.${pair.rightPart}".toString()).list()
        }
        catch (Exception e) {
            refused = e
        }

        then:
        (refused == null) == pair.compared

        where:
        pair << FAMILY_PAIRS
        name = pair.name
    }

    def 'two associations whose identifiers are of #name are compared as the database compares them: #data rows, #form, #api'() {
        given:
        Object holder = new SpcFamilyHolder(label: 'row')
        holder[pair.left] = pair.makeLeft.call(pair.same)
        holder[pair.right] = pair.makeRight.call(data == 'same' ? pair.same : pair.other)
        holder.save(flush: true)
        manager.session.clear()
        String l = pair.left
        String r = pair.right
        Closure criteria = form == 'eq' ? { eqProperty(l, r) } : { neProperty(l, r) }

        when:
        def rows = (api == 'criteria' ? SpcFamilyHolder.withCriteria(criteria) : new DetachedCriteria(SpcFamilyHolder).build(criteria).list())*.label

        then: 'a pair that Hibernate compares gives the rows of the database'
        rows == (((form == 'eq') == (data == 'same')) ? ['row'] : [])

        where:
        [pair, data, form, api] << [FAMILY_PAIRS.findAll { it.compared }, ['same', 'different'], ['eq', 'ne'], ['criteria', 'detached']].combinations()
        name = pair.name
    }

    def 'two associations whose identifier parts Hibernate does not compare are refused, naming the two classes: #name, #form, #api'() {
        given:
        Object holder = new SpcFamilyHolder(label: 'row')
        holder[pair.left] = pair.makeLeft.call(pair.same)
        holder[pair.right] = pair.makeRight.call(pair.same)
        holder.save(flush: true)
        manager.session.clear()
        String l = pair.left
        String r = pair.right
        Closure criteria = form == 'eq' ? { eqProperty(l, r) } : { neProperty(l, r) }

        when:
        api == 'criteria' ? SpcFamilyHolder.withCriteria(criteria) : new DetachedCriteria(SpcFamilyHolder).build(criteria).list()

        then:
        ConfigurationException e = thrown()
        e.message.contains('Hibernate does not compare the part [amount]')
        e.cause instanceof org.hibernate.query.SemanticException

        where:
        [pair, form, api] << [FAMILY_PAIRS.findAll { !it.compared }, ['eq', 'ne'], ['criteria', 'detached']].combinations()
        name = pair.name
    }

    def 'an association compared with the identifier of the holder is still compared by its identifier'() {
        given:
        SpcPlainLeft left = new SpcPlainLeft(name: 'l').save(flush: true)
        SpcHolder holder = new SpcHolder(name: 'plain', plainLeft: left).save(flush: true)
        manager.session.clear()
        boolean sameId = left.id == holder.id

        expect:
        SpcHolder.withCriteria { eqProperty('plainLeft', 'id') }*.name == (sameId ? ['plain'] : [])
    }
}

@Entity
class SpcLeft implements Serializable {

    String area
    String code

    static mapping = {
        id composite: ['area', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcLeft && other.area == area && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(area, code)
    }
}

@Entity
class SpcRight implements Serializable {

    String area
    String code

    static mapping = {
        id composite: ['area', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcRight && other.area == area && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(area, code)
    }
}

@Entity
class SpcPlainLeft {
    String name
}

@Entity
class SpcPlainRight {
    String name
}

@Entity
class SpcHolder {

    String name
    SpcLeft left
    SpcRight right
    SpcPlainLeft plainLeft
    SpcPlainRight plainRight

    static constraints = {
        left(nullable: true)
        right(nullable: true)
        plainLeft(nullable: true)
        plainRight(nullable: true)
    }
}

@Entity
class SpcOwnerA {

    Long id
    String name

    static mapping = {
        id generator: 'assigned'
        version false
    }
}

@Entity
class SpcOwnerB {

    Long id
    String name

    static mapping = {
        id generator: 'assigned'
        version false
    }
}

@Entity
class SpcRefLeft implements Serializable {

    SpcOwnerA owner
    String code

    static mapping = {
        id composite: ['owner', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcRefLeft && other.owner?.id == owner?.id && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(owner?.id, code)
    }
}

@Entity
class SpcRefRight implements Serializable {

    SpcOwnerB owner
    String code

    static mapping = {
        id composite: ['owner', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcRefRight && other.owner?.id == owner?.id && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(owner?.id, code)
    }
}

@Entity
class SpcRefHolder {

    String name
    SpcRefLeft leftRef
    SpcRefRight rightRef

    static constraints = {
        leftRef(nullable: true)
        rightRef(nullable: true)
    }

    static mapping = {
        leftRef {
            column name: 'left_code'
            column name: 'left_owner_id'
        }
        rightRef {
            column name: 'right_code'
            column name: 'right_owner_id'
        }
    }
}

@Entity
class SpcMixed implements Serializable {

    Long amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcMixed && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}

@Entity
class SpcTextNum implements Serializable {

    String code
    Long number

    static mapping = {
        id composite: ['code', 'number']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcTextNum && other.code == code && other.number == number
    }

    @Override
    int hashCode() {
        Objects.hash(code, number)
    }
}

@Entity
class SpcLongPair implements Serializable {

    Long amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcLongPair && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}

@Entity
class SpcIntPair implements Serializable {

    Integer amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcIntPair && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}

@Entity
class SpcTypeHolder {

    String name
    SpcLeft leftText
    SpcMixed mixed
    SpcTextNum textNum
    SpcLongPair longPair
    SpcIntPair intPair

    static constraints = {
        leftText(nullable: true)
        mixed(nullable: true)
        textNum(nullable: true)
        longPair(nullable: true)
        intPair(nullable: true)
    }
}

@Entity
class SpcDoublePair implements Serializable {

    Double amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcDoublePair && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}

@Entity
class SpcInexactHolder {

    String name
    SpcLongPair longPair
    SpcDoublePair doublePair
}

@Embeddable
class SpcPoint implements Serializable {

    Integer x
    Integer y
}

@Embeddable
class SpcSpot implements Serializable {

    Integer x
    Integer y
}

@Embeddable
class SpcEmbKeyLeft implements Serializable {

    @Embedded
    SpcPoint pos
    String code
}

@Embeddable
class SpcEmbKeyRight implements Serializable {

    @Embedded
    SpcSpot pos
    String code
}

@jakarta.persistence.Entity
class SpcEmbLeft {

    @EmbeddedId
    SpcEmbKeyLeft id
}

@jakarta.persistence.Entity
class SpcEmbRight {

    @EmbeddedId
    SpcEmbKeyRight id
}

@jakarta.persistence.Entity
class SpcEmbHolder {

    @Id
    @GeneratedValue
    Long id
    String name
    @ManyToOne
    SpcEmbLeft left
    @ManyToOne
    SpcEmbRight right
}

@Entity
class SpcCharPair implements Serializable {

    Character letter
    String code

    static mapping = {
        id composite: ['letter', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcCharPair && other.letter == letter && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(letter, code)
    }
}

@Entity
class SpcStrPair implements Serializable {

    String letter
    String code

    static mapping = {
        id composite: ['letter', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcStrPair && other.letter == letter && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(letter, code)
    }
}

@Entity
class SpcDatePair implements Serializable {

    java.time.LocalDate dated
    String code

    static mapping = {
        id composite: ['dated', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcDatePair && other.dated == dated && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(dated, code)
    }
}

@Entity
class SpcSqlDatePair implements Serializable {

    java.sql.Date dated
    String code

    static mapping = {
        id composite: ['dated', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcSqlDatePair && other.dated == dated && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(dated, code)
    }
}

@Entity
class SpcDecimalPair implements Serializable {

    BigDecimal amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcDecimalPair && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}

@Entity
class SpcBoolPair implements Serializable {

    Boolean flag
    String code

    static mapping = {
        id composite: ['flag', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcBoolPair && other.flag == flag && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(flag, code)
    }
}

@Entity
class SpcFamilyHolder {

    String label
    SpcCharPair charPair
    SpcStrPair strPair
    SpcDatePair datePair
    SpcSqlDatePair sqlDatePair
    SpcIntPair intPair
    SpcLongPair longPair
    SpcDoublePair doublePair
    SpcDecimalPair decimalPair
    SpcBoolPair boolPair
    SpcTextAmount textAmount
    SpcBoolAmount boolAmount

    static constraints = {
        charPair(nullable: true)
        strPair(nullable: true)
        datePair(nullable: true)
        sqlDatePair(nullable: true)
        intPair(nullable: true)
        longPair(nullable: true)
        doublePair(nullable: true)
        decimalPair(nullable: true)
        boolPair(nullable: true)
        textAmount(nullable: true)
        boolAmount(nullable: true)
    }
}

@Entity
class SpcTextAmount implements Serializable {

    String amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcTextAmount && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}

@Entity
class SpcBoolAmount implements Serializable {

    Boolean amount
    String code

    static mapping = {
        id composite: ['amount', 'code']
        version false
    }

    @Override
    boolean equals(Object other) {
        other instanceof SpcBoolAmount && other.amount == amount && other.code == code
    }

    @Override
    int hashCode() {
        Objects.hash(amount, code)
    }
}
