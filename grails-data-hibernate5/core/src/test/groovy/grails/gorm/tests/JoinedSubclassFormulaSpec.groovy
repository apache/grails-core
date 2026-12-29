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

import grails.validation.ValidationException
import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A property with a formula holds no value of its own, in a joined subclass as everywhere: its table has no column for
 * it, and its value is the value of the formula. That holds for an enum property as for any other.
 */
class JoinedSubclassFormulaSpec extends Specification {

    @Shared
    HibernateDatastore datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
            (Settings.SETTING_DB_CREATE): 'create-drop',
            'dataSource.url': 'jdbc:h2:mem:joinedSubclassFormula;LOCK_TIMEOUT=10000'),
            FormulaRoot, FormulaJoined)

    void cleanupSpec() {
        datastore?.close()
    }

    @Unroll
    void 'the joined subclass table has no column for the #kind property that has a formula'() {
        when:
        List<String> columns = []
        datastore.sessionFactory.openSession().withCloseable { session ->
            session.doWork { conn ->
                def rs = conn.createStatement().executeQuery(
                        "select column_name from information_schema.columns where table_name = 'FORMULA_JOINED'")
                while (rs.next()) {
                    columns << rs.getString(1).toLowerCase()
                }
            }
        }

        then:
        !columns.contains(column)
        columns.contains('own')

        where:
        kind     | column
        'text'   | 'label'
        'enum'   | 'state'
    }

    void 'the value of the properties with a formula is the value of the formula'() {
        given:
        FormulaJoined.withNewTransaction { new FormulaJoined(own: 'x').save(flush: true, failOnError: true) }

        expect:
        FormulaJoined.withNewSession { FormulaJoined.list()[0] }.with {
            assert label == 'fixed'
            assert state == FormulaState.ACTIVE
            true
        }
    }

    void 'the value of a formula property of a union subclass is the value of the formula'() {
        given:
        HibernateDatastore union = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': 'jdbc:h2:mem:unionSubclassFormula;LOCK_TIMEOUT=10000'),
                FormulaUnionRoot, FormulaUnionChild)

        when:
        List<Integer> doubled = FormulaUnionChild.withTransaction {
            new FormulaUnionChild(amount: 7).save(flush: true, failOnError: true)
            FormulaUnionChild.withSession { it.clear() }
            FormulaUnionChild.list()*.doubled
        }

        then:
        doubled == [14]

        cleanup:
        union?.close()
    }

    @Unroll
    void 'a collection of enums with a formula keeps its element column in #hierarchy'() {
        given:
        HibernateDatastore collections = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.hbm2ddl.halt_on_error': true,
                'dataSource.url': "jdbc:h2:mem:enumCollection${entity.simpleName};LOCK_TIMEOUT=10000"),
                *classes)

        when:
        Long id = entity.withNewTransaction {
            def saved = entity.newInstance()
            saved.addToStates(FormulaState.DONE)
            saved.save(flush: true, failOnError: true).id
        }

        then:
        entity.withNewSession { entity.get(id).states as List } == [FormulaState.DONE]

        cleanup:
        collections?.close()

        where:
        hierarchy      | entity              | classes
        'a root class' | FormulaStatesRoot   | [FormulaStatesRoot]
        'single-table' | FormulaStatesSingle | [FormulaStatesBase, FormulaStatesSingle]
        'joined'       | FormulaStatesJoined | [FormulaRoot, FormulaStatesJoined]
        'union'        | FormulaStatesUnion  | [FormulaUnionRoot, FormulaStatesUnion]
    }

    @Unroll
    void 'an enum with a formula keeps its column in an #presence embedded object of #hierarchy'() {
        given: 'the embedded class is also a domain class, bound before the class that embeds it'
        HibernateDatastore embedded = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.hbm2ddl.halt_on_error': true,
                'dataSource.url': "jdbc:h2:mem:${entity.simpleName};LOCK_TIMEOUT=10000"),
                classes as Class[])

        when:
        Long id = entity.withNewTransaction {
            entity.newInstance((field): value()).save(flush: true, failOnError: true).id
        }

        then:
        entity.withNewSession { read(entity.get(id)) } == FormulaState.DONE

        cleanup:
        embedded?.close()

        where:
        presence | hierarchy     | entity                        | classes                                                | field                                                                 | value                                                                           | read
        'optional'| 'a root class'| FormulaEmbeddedOptionalRoot   | [FormulaPart, FormulaEmbeddedOptionalRoot]             | 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'optional'| 'single-table'| FormulaEmbeddedOptionalSingle | [FormulaPart, FormulaStatesBase, FormulaEmbeddedOptionalSingle]| 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'optional'| 'joined'      | FormulaEmbeddedOptionalJoined | [FormulaPart, FormulaRoot, FormulaEmbeddedOptionalJoined]| 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'optional'| 'union'       | FormulaEmbeddedOptionalUnion  | [FormulaPart, FormulaUnionRoot, FormulaEmbeddedOptionalUnion]| 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'optional'| 'nested'      | FormulaEmbeddedOptionalNested | [FormulaPart, FormulaEmbeddedOptionalNested]           | 'holder'                                                              | { new FormulaPartHolderOptional(part: new FormulaPart(state: FormulaState.DONE)) }| { it.holder.part.state }
        'required'| 'a root class'| FormulaEmbeddedRequiredRoot   | [FormulaPart, FormulaEmbeddedRequiredRoot]             | 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'required'| 'single-table'| FormulaEmbeddedRequiredSingle | [FormulaPart, FormulaStatesBase, FormulaEmbeddedRequiredSingle]| 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'required'| 'joined'      | FormulaEmbeddedRequiredJoined | [FormulaPart, FormulaRoot, FormulaEmbeddedRequiredJoined]| 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'required'| 'union'       | FormulaEmbeddedRequiredUnion  | [FormulaPart, FormulaUnionRoot, FormulaEmbeddedRequiredUnion]| 'part'                                                                | { new FormulaPart(state: FormulaState.DONE) }                                   | { it.part.state }
        'required'| 'nested'      | FormulaEmbeddedRequiredNested | [FormulaPart, FormulaEmbeddedRequiredNested]           | 'holder'                                                              | { new FormulaPartHolderRequired(part: new FormulaPart(state: FormulaState.DONE)) }| { it.holder.part.state }
    }

    @Unroll
    void 'an embedded #part.simpleName keeps the column of its formula property, #presence'() {
        given: 'the embedded class is also a domain class, bound before the class that embeds it'
        HibernateDatastore embedded = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.hbm2ddl.halt_on_error': true,
                'dataSource.url': "jdbc:h2:mem:${entity.simpleName}Scalar;LOCK_TIMEOUT=10000"),
                [root, part, entity] as Class[])

        when:
        Long id = entity.withNewTransaction {
            entity.newInstance(part: part.newInstance(values)).save(flush: true, failOnError: true).id
        }

        then: 'the embedded object reads what was stored'
        entity.withNewSession { entity.get(id).part."$property" } == values[property]

        and: 'the class itself reads the formula'
        part.withNewTransaction {
            Long own = part.newInstance(values).save(flush: true, failOnError: true).id
            part.withSession { it.clear() }
            part.get(own)."$property"
        } == formulaValue

        cleanup:
        embedded?.close()

        where:
        presence   | root             | part              | entity                        | property  | values                          | formulaValue
        'optional' | FormulaRoot      | FormulaJoined     | FormulaHoldsJoinedOptional    | 'label'   | [own: 'x', label: 'stored']     | 'fixed'
        'required' | FormulaRoot      | FormulaJoined     | FormulaHoldsJoinedRequired    | 'label'   | [own: 'x', label: 'stored']     | 'fixed'
        'optional' | FormulaUnionRoot | FormulaUnionChild | FormulaHoldsUnionOptional     | 'doubled' | [amount: 2, doubled: 7]         | 4
        'required' | FormulaUnionRoot | FormulaUnionChild | FormulaHoldsUnionRequired     | 'doubled' | [amount: 2, doubled: 7]         | 4
    }

    void 'a formula property of an embedded subclass is still required'() {
        given:
        HibernateDatastore embedded = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': 'jdbc:h2:mem:requiredEmbeddedFormula;LOCK_TIMEOUT=10000'),
                FormulaUnionRoot, FormulaUnionChild, FormulaHoldsUnionRequired)

        when:
        FormulaHoldsUnionRequired.withNewTransaction {
            new FormulaHoldsUnionRequired(part: new FormulaUnionChild(amount: 2)).save(flush: true, failOnError: true)
        }

        then:
        ValidationException e = thrown()
        e.message.contains('part.doubled')

        cleanup:
        embedded?.close()
    }

    @Unroll
    void 'an enum with a formula in a #kind class is read from the formula'() {
        given:
        HibernateDatastore enums = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': "jdbc:h2:mem:${kind.replace('-', '')}EnumFormula;LOCK_TIMEOUT=10000"), types as Class[])
        Class type = types.last()

        expect:
        type.withTransaction {
            type.newInstance().save(flush: true, failOnError: true)
            type.withSession { it.clear() }
            type.list()*.state
        } == [FormulaState.ACTIVE]

        cleanup:
        enums?.close()

        where:
        kind           | types
        'root'         | [FormulaEnumRoot]
        'single-table' | [FormulaSingleRoot, FormulaSingleChild]
    }

    @Unroll
    void 'a formula on a property that #key keeps the column, as before: #types'() {
        when: 'a schema export that stops at its first error succeeds'
        HibernateDatastore keys = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'hibernate.hbm2ddl.halt_on_error': true,
                'dataSource.url': "jdbc:h2:mem:${types.last().simpleName};LOCK_TIMEOUT=10000"), types as Class[])
        Class type = types.last()

        then: 'the stored value is read'
        type.withTransaction {
            type.newInstance(code: 'x', state: FormulaState.DONE).save(flush: true, failOnError: true)
            type.withSession { it.clear() }
            type.list()*.state
        } == [FormulaState.DONE]

        cleanup:
        keys?.close()

        where:
        key                               | types
        'declares a unique group'         | [FormulaGroupRoot]
        'a unique group names'            | [FormulaGroupedRoot]
        'declares a unique group'         | [FormulaRoot, FormulaGroupJoined]
        'a unique group names'            | [FormulaRoot, FormulaGroupedJoined]
        'declares a unique group'         | [FormulaUnionRoot, FormulaGroupUnion]
        'a composite natural id names'    | [FormulaNaturalRoot]
        'a unique group of a subclass names' | [FormulaParent, FormulaGroupingChild]
    }

    @Unroll
    void 'a formula on an association of a #strategy subclass is ignored, as before'() {
        given:
        HibernateDatastore associations = new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                (Settings.SETTING_DB_CREATE): 'create-drop',
                'dataSource.url': "jdbc:h2:mem:${strategy}SubclassFormulaAssociation;LOCK_TIMEOUT=10000"),
                [FormulaTarget] + types as Class[])
        Class child = types.last()

        when: 'the associations are saved and read back'
        Map found = child.withTransaction {
            def one = new FormulaTarget(name: 'one').save(flush: true, failOnError: true)
            def instance = child.newInstance(single: one, owner: new FormulaTarget(name: 'owner').save(failOnError: true))
            instance.addToTags('a')
            instance.save(flush: true, failOnError: true)
            child.withSession { it.clear() }
            def read = child.list()[0]
            [single: read.single?.name, owner: read.owner?.name, tags: read.tags?.toList()]
        }

        then: 'they keep their columns and table, so the saved values are read'
        found == [single: 'one', owner: 'owner', tags: ['a']]

        cleanup:
        associations?.close()

        where:
        strategy | types
        'joined' | [FormulaRoot, FormulaAssociationJoined]
        'union'  | [FormulaUnionRoot, FormulaAssociationUnion]
    }
}

enum FormulaState { ACTIVE, DONE }

@Entity
class FormulaRoot {
    String name

    static constraints = {
        name nullable: true
    }

    static mapping = {
        tablePerHierarchy false
    }
}

@Entity
class FormulaJoined extends FormulaRoot {
    String own
    String label
    FormulaState state

    static constraints = {
        label nullable: true
        state nullable: true
    }

    static mapping = {
        label formula: "'fixed'"
        state formula: "'ACTIVE'"
    }
}

@Entity
abstract class FormulaUnionRoot {
    Long id

    static mapping = {
        tablePerConcreteClass true
    }
}

@Entity
class FormulaUnionChild extends FormulaUnionRoot {
    Integer amount
    Integer doubled

    static mapping = {
        doubled formula: 'amount * 2'
    }
}

@Entity
class FormulaHoldsJoinedOptional {
    FormulaJoined part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaHoldsJoinedRequired {
    FormulaJoined part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaHoldsUnionOptional {
    FormulaUnionChild part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaHoldsUnionRequired {
    FormulaUnionChild part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaTarget {
    String name
}

@Entity
class FormulaAssociationJoined extends FormulaRoot {
    FormulaTarget single
    Long ignored

    static belongsTo = [owner: FormulaTarget]
    static hasMany = [tags: String]

    static constraints = {
        single nullable: true
        ignored nullable: true
    }

    static mapping = {
        single formula: 'ignored'
        owner formula: 'ignored'
        tags formula: "'x'"
    }
}

@Entity
class FormulaAssociationUnion extends FormulaUnionRoot {
    FormulaTarget single
    Long ignored

    static belongsTo = [owner: FormulaTarget]
    static hasMany = [tags: String]

    static constraints = {
        single nullable: true
        ignored nullable: true
    }

    static mapping = {
        single formula: 'ignored'
        owner formula: 'ignored'
        tags formula: "'x'"
    }
}

@Entity
class FormulaEnumRoot {
    FormulaState state

    static constraints = {
        state nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaSingleRoot {
    String name

    static constraints = {
        name nullable: true
    }
}

@Entity
class FormulaSingleChild extends FormulaSingleRoot {
    FormulaState state

    static constraints = {
        state nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaGroupRoot {
    String code
    FormulaState state

    static constraints = {
        code nullable: true
        state nullable: true, unique: 'code'
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaGroupedRoot {
    String code
    FormulaState state

    static constraints = {
        code nullable: true, unique: 'state'
        state nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaGroupJoined extends FormulaRoot {
    String code
    FormulaState state

    static constraints = {
        code nullable: true
        state nullable: true, unique: 'code'
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaGroupedJoined extends FormulaRoot {
    String code
    FormulaState state

    static constraints = {
        code nullable: true, unique: 'state'
        state nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaGroupUnion extends FormulaUnionRoot {
    String code
    FormulaState state

    static constraints = {
        code nullable: true
        state nullable: true, unique: 'code'
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaNaturalRoot {
    String code
    FormulaState state

    static constraints = {
        code nullable: true
        state nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
        id natural: ['code', 'state']
    }
}

@Entity
class FormulaParent {
    FormulaState state

    static constraints = {
        state nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

@Entity
class FormulaGroupingChild extends FormulaParent {
    String code

    static constraints = {
        code nullable: true, unique: 'state'
    }
}

@Entity
class FormulaStatesBase {
    String own

    static constraints = {
        own nullable: true
    }
}

@Entity
class FormulaStatesRoot {
    static hasMany = [states: FormulaState]

    static mapping = {
        states formula: "'ACTIVE'", joinTable: [name: 'STATES_ROOT', key: 'OWNER_ID', column: 'STATE_NAME']
    }
}

@Entity
class FormulaStatesSingle extends FormulaStatesBase {
    static hasMany = [states: FormulaState]

    static mapping = {
        states formula: "'ACTIVE'", joinTable: [name: 'STATES_SINGLE', key: 'OWNER_ID', column: 'STATE_NAME']
    }
}

@Entity
class FormulaStatesJoined extends FormulaRoot {
    static hasMany = [states: FormulaState]

    static mapping = {
        states formula: "'ACTIVE'", joinTable: [name: 'STATES_JOINED', key: 'OWNER_ID', column: 'STATE_NAME']
    }
}

@Entity
class FormulaStatesUnion extends FormulaUnionRoot {
    static hasMany = [states: FormulaState]

    static mapping = {
        states formula: "'ACTIVE'", joinTable: [name: 'STATES_UNION', key: 'OWNER_ID', column: 'STATE_NAME']
    }
}

@Entity
class FormulaPart {
    FormulaState state
    String note

    static constraints = {
        state nullable: true
        note nullable: true
    }

    static mapping = {
        state formula: "'ACTIVE'"
    }
}

class FormulaPartHolderOptional {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaEmbeddedOptionalRoot {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaEmbeddedOptionalSingle extends FormulaStatesBase {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaEmbeddedOptionalJoined extends FormulaRoot {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaEmbeddedOptionalUnion extends FormulaUnionRoot {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: true
    }
}

@Entity
class FormulaEmbeddedOptionalNested {
    FormulaPartHolderOptional holder
    static embedded = ['holder']

    static constraints = {
        holder nullable: true
    }
}

class FormulaPartHolderRequired {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaEmbeddedRequiredRoot {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaEmbeddedRequiredSingle extends FormulaStatesBase {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaEmbeddedRequiredJoined extends FormulaRoot {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaEmbeddedRequiredUnion extends FormulaUnionRoot {
    FormulaPart part
    static embedded = ['part']

    static constraints = {
        part nullable: false
    }
}

@Entity
class FormulaEmbeddedRequiredNested {
    FormulaPartHolderRequired holder
    static embedded = ['holder']

    static constraints = {
        holder nullable: false
    }
}
