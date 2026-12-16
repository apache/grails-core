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

package grails.gorm.hibernate.mapping

import org.grails.orm.hibernate.cfg.HibernateMappingBuilder
import org.grails.orm.hibernate.cfg.Mapping
import org.grails.orm.hibernate.cfg.PropertyConfig
import spock.lang.Issue
import spock.lang.Specification

import static grails.gorm.hibernate.mapping.MappingBuilder.define

/**
 * A length given to the identifier, a call that names the identifier, a property of that name that is declared already or
 * declared later, whichever call comes first and in the form of the call: the identifier keeps one column, the column that
 * the application declared takes the settings it gives, and the length reaches it unless the declaration sets its own.
 */
@Issue('https://github.com/apache/grails-core/issues/14497')
class IdentityLengthMappingSpec extends Specification {

    private static final Closure LENGTH = { id generator: 'assigned', length: 20 }
    private static final Closure NAME_IN_MAP = { id name: 'code' }
    private static final Closure NAME_IN_BLOCK = { id { name 'code' } }
    private static final Closure DECLARED_NO_COLUMN = { property('code') { insertable true } }
    private static final Closure DECLARED_NAMED_COLUMN = { property('code') { column { name 'custom_code' } } }
    private static final Closure DECLARED_OWN_LENGTH = { property('code') { column { name 'custom_code'; length 30 } } }
    private static final Closure DECLARE_LATER = { property('code') { column { name 'custom_code' } } }

    private static Mapping build(List<Closure> steps) {
        define {
            for (Closure step : steps) {
                step.rehydrate(delegate, owner, thisObject).call()
            }
        }.build()
    }

    private static List<Map> combinations() {
        Map<String, List<Closure>> naming = [
            'the name in a map after the length' : [LENGTH, NAME_IN_MAP],
            'the name in a block after the length': [LENGTH, NAME_IN_BLOCK],
            'the name in a map before the length' : [NAME_IN_MAP, LENGTH],
            'the name in a block before the length': [NAME_IN_BLOCK, LENGTH],
        ]
        Map<String, Map> declared = [
            'no declaration'                          : [before: [], later: [], column: null, length: 20],
            'a property declared with no column'      : [before: [DECLARED_NO_COLUMN], later: [], column: null, length: 20],
            'a property declared with no column and a later column': [before: [DECLARED_NO_COLUMN], later: [DECLARE_LATER], column: 'custom_code', length: 20],
            'a property declared with a named column' : [before: [DECLARED_NAMED_COLUMN], later: [], column: 'custom_code', length: 20],
            'a property declared with its own length' : [before: [DECLARED_OWN_LENGTH], later: [], column: 'custom_code', length: 30],
            'a later column on the named identifier'  : [before: [], later: [DECLARE_LATER], column: 'custom_code', length: 20],
        ]
        List<Map> rows = []
        naming.each { String namingText, List<Closure> pair ->
            declared.each { String declaredText, Map layout ->
                // the declaration that comes first goes before both calls, and the one that comes later goes after them
                rows << [text: namingText + ' with ' + declaredText, steps: layout.before + pair + layout.later, column: layout.column, length: layout.length]
                // the declaration between the two calls
                rows << [text: namingText + ' with ' + declaredText + ' between the calls', steps: [pair[0]] + layout.before + [pair[1]] + layout.later, column: layout.column, length: layout.length]
            }
        }
        rows
    }

    void 'the identifier of a mapping keeps one column named as declared and sized as given, for #text'() {
        when:
        Mapping mapping = build(steps)
        PropertyConfig code = mapping.columns['code']

        then: 'the identifier is code and its property has one column'
        mapping.identity.name == 'code'
        code != null
        code.columns.size() == 1

        and: 'the column has the declared name, and the length that was given unless the declaration sets its own'
        code.columns[0].name == column
        code.columns[0].length == length
        !mapping.columns.containsKey('id')

        where:
        row << combinations()
        text = row.text
        steps = row.steps
        column = row.column
        length = row.length
    }

    private static final Closure LENGTH_30 = { id length: 30 }
    private static final Closure DECLARES_ID = { property('id') { column { name 'ident'; length 40 } } }

    private static Mapping buildOn(Closure base, Closure child) {
        Mapping mapping = define(base).build()
        define(child).configure(mapping)
    }

    private static List<Map> inheritedRows() {
        [
            [text: 'a length in the base, the name in a map in the child', base: LENGTH, child: NAME_IN_MAP, name: 'code', length: 20, column: null],
            [text: 'a length in the base, the name in a block in the child', base: LENGTH, child: NAME_IN_BLOCK, name: 'code', length: 20, column: null],
            [text: 'a length in the base, a named column in the child', base: LENGTH, child: { id name: 'code'; property('code') { column { name 'custom_code' } } }, name: 'code', length: 20, column: 'custom_code'],
            [text: 'a length in the base, a column of the id declared in the child', base: LENGTH, child: DECLARES_ID, name: 'id', length: 40, column: 'ident'],
            [text: 'a length in the base, another length in the child', base: LENGTH, child: LENGTH_30, name: 'id', length: 30, column: null],
            [text: 'a length in the base, another length and the name in the child', base: LENGTH, child: { id name: 'code', length: 30 }, name: 'code', length: 30, column: null],
            [text: 'a name in the base, the length in the child', base: NAME_IN_MAP, child: LENGTH, name: 'code', length: 20, column: null],
            [text: 'a length and a name in the base, nothing in the child', base: { id name: 'code', length: 20 }, child: { }, name: 'code', length: 20, column: null],
        ]
    }

    void 'a mapping built on another keeps one identifier column, for #text'() {
        when:
        Mapping mapping = buildOn(base, child)
        PropertyConfig id = mapping.columns[name]

        then: 'the identifier has one column of its final name, and no column is left under another name'
        mapping.identity.name == name || (name == 'id' && mapping.identity.name == null)
        id != null
        id.columns.size() == 1
        mapping.columns.keySet().findAll { it != '*' } == [name] as Set

        and: 'the column is sized by the last length given, unless the declaration of the column sets its own'
        id.columns[0].length == length
        id.columns[0].name == column

        where:
        row << inheritedRows()
        text = row.text
        base = row.base
        child = row.child
        name = row.name
        length = row.length
        column = row.column
    }

    void 'a length given in a later mapping replaces the length that an earlier one added to the declared column of the identifier'() {
        when:
        Mapping mapping = buildOn({ property('id') { column 'ident' }; id generator: 'assigned', length: 20 }, { id length: 40 })
        PropertyConfig id = mapping.columns['id']

        then: 'the identifier keeps its one column, named as declared, and sized by the last length'
        id.columns.size() == 1
        id.columns[0].name == 'ident'
        id.columns[0].length == 40
        mapping.columns.keySet().findAll { it != '*' } == ['id'] as Set
    }

    void 'a wildcard SQL type stays on the identifier column, with its length, when a later declaration names that column'() {
        when:
        Mapping mapping = define {
            '*'(property { column { sqlType 'char(30)' } })
            id generator: 'assigned', length: 20
            property('id') { column { name 'ident' } }
        }.build()
        PropertyConfig id = mapping.columns['id']

        then: 'one column keeps the SQL type of the wildcard and the length that was given; a declaration written after a wildcard is dropped on 7.0.x as well, so its name is not asserted'
        id.columns.size() == 1
        id.columns[0].length == 20
        id.columns[0].sqlType == 'char(30)'
    }

    void 'the last length given to the identifier stands through three mappings, over the column of the identifier that was declared'() {
        when:
        Mapping mapping = buildOn({ property('id') { column { name 'ident' } }; id generator: 'assigned', length: 20 }, { id length: 40 })
        mapping = define({ id length: 60 }).configure(mapping)
        PropertyConfig id = mapping.columns['id']

        then:
        id.columns.size() == 1
        id.columns[0].name == 'ident'
        id.columns[0].length == 60
    }

    void 'a length given to the identifier twice in one mapping, with its column declared between, ends with the second length'() {
        when:
        Mapping mapping = define {
            id generator: 'assigned', length: 20
            property('id') { column { name 'ident' } }
            id length: 50
        }.build()
        PropertyConfig id = mapping.columns['id']

        then:
        id.columns.size() == 1
        id.columns[0].name == 'ident'
        id.columns[0].length == 50
    }

    void 'a wildcard SQL type stays on the identifier column when a mapping built on another names that column'() {
        when:
        Mapping mapping = buildOn({ '*'(property { column { sqlType 'char(30)' } }); id generator: 'assigned', length: 20 },
                { property('id') { column { name 'ident' } } })
        PropertyConfig id = mapping.columns['id']

        then: 'the one column has the length that was given and the SQL type of the wildcard; the name of a declaration that follows a wildcard is dropped by MappingBuilder.define on 7.0.x as well (#17392), so it is not asserted'
        id.columns.size() == 1
        id.columns[0].length == 20
        id.columns[0].sqlType == 'char(30)'
    }

    void 'a length that is not positive is no length for the identifier, as before'() {
        when:
        Mapping mapping = define { id generator: 'assigned', length: value }.build()

        then: 'the identifier keeps the default column: no column is made for it'
        mapping.columns['id'] == null

        where:
        value << [0, -5]
    }

    private static Map<String, List> columnsOf(Mapping mapping) {
        mapping.columns.findAll { String k, PropertyConfig v -> k != '*' }.collectEntries { String k, PropertyConfig v ->
            [(k): v.columns.collect { [it.name, it.length, it.sqlType] }]
        }
    }

    void 'a column added later to a property declared with no column replaces the column that held the length'() {
        when:
        Mapping mapping = buildOn({ property('id') { insertable true }; id generator: 'assigned', length: 20 }, { property('id') { column 'custom_id' } })

        then: 'one column, with the declared name and the length'
        columnsOf(mapping) == [id: [['custom_id', 20, null]]]
    }

    void 'a rename of the identifier takes the length back from the column of the property it left'() {
        when:
        Mapping mapping = buildOn({ property('oldCode') { column 'legacy_code' }; id name: 'oldCode', generator: 'assigned', length: 20 }, { id name: 'code' })

        then: 'the property that was declared keeps its column as it was declared, and the new identifier has the length'
        columnsOf(mapping) == [oldCode: [['legacy_code', -1, null]], code: [[null, 20, null]]]
    }

    void 'a rename of the identifier keeps a property that an ordinary mapping closure declared under the old name'() {
        when:
        Mapping base = define({ id name: 'oldCode', generator: 'assigned', length: 20 }).build()
        Mapping mapping = new HibernateMappingBuilder(base, 'Sample').evaluate({ oldCode column: 'legacy_code', length: 80; id name: 'code' })

        then:
        columnsOf(mapping) == [oldCode: [['legacy_code', 80, null]], code: [[null, 20, null]]]
    }

    void 'a length given in an ordinary mapping closure stands over the length of an earlier id length'() {
        when:
        Mapping base = define({ id generator: 'assigned', length: 20 }).build()
        Mapping mapping = new HibernateMappingBuilder(base, 'Sample').evaluate({ id column: 'ident', length: 40 })

        then:
        columnsOf(mapping) == [id: [['ident', 40, null]]]
    }

    void 'a composite identifier leaves no column of the simple identifier it replaced'() {
        when:
        Mapping mapping = buildOn({ id name: 'oldCode', generator: 'assigned', length: 20 }, { id composite('a', 'b') })

        then:
        columnsOf(mapping) == [:]
    }

    void 'a wildcard declared in a later mapping reaches the identifier'() {
        when:
        Mapping mapping = buildOn({ id generator: 'assigned', length: 20 }, { '*'(property { column { sqlType 'char(30)' } }) })

        then:
        columnsOf(mapping) == [id: [[null, 20, 'char(30)']]]
    }

    void 'a length that the application set on the column stays, whether or not it is the length id length gave before'() {
        when:
        Mapping mapping = buildOn({ property('id') { column 'ident' }; id generator: 'assigned', length: 20 },
                { property('id', [length: explicit]); id length: 40 })

        then:
        columnsOf(mapping) == [id: [['ident', explicit, null]]]

        where:
        explicit << [20, 21]
    }

    void 'the property of the identifier that is shared with another property is not changed for the other'() {
        when:
        Mapping mapping = define {
            PropertyConfig common = property { column { index 'idx' } }
            code(common)
            other(common)
            id name: 'code', generator: 'assigned', length: 20
        }.build()

        then:
        columnsOf(mapping) == [code: [[null, 20, null]], other: [[null, -1, null]]]
    }

    void 'a column that held only the length through two mappings is removed when the identifier moves'() {
        when:
        Mapping mapping = buildOn({ property('code') { insertable true }; id name: 'code', generator: 'assigned', length: 20 }, { id length: 30 })
        mapping = define({ id name: 'other' }).configure(mapping)

        then: 'the property the application declared keeps no column that only held the length'
        columnsOf(mapping).code == []
        columnsOf(mapping).other == [[null, 30, null]]
    }

    void 'a column that held only the length through two mappings does not give its length to a column declared later'() {
        when:
        Mapping mapping = buildOn({ property('code') { insertable true }; id name: 'code', generator: 'assigned', length: 20 }, { id length: 30 })
        mapping = define({ code(column: 'c') }).configure(mapping)

        then: 'the column the application declared is sized by the identifier length, as any declared column is'
        columnsOf(mapping).code == [['c', 30, null]]
    }

    void 'a property redeclared with a column of its own takes the length back when the identifier moves'() {
        when:
        Mapping mapping = buildOn({ code(column: 'c'); id name: 'code', generator: 'assigned', length: 20 }, { code(column: 'd'); id name: 'other' })

        then: 'the application never set a length on the column, so it keeps none'
        columnsOf(mapping).code == [['d', -1, null]]
        columnsOf(mapping).other == [[null, 20, null]]
    }

    void 'a length the wildcard gives is not a length of the declaration of the identifier, so the identifier length goes ahead of it'() {
        when:
        Mapping mapping = buildOn({ '*'(property { column { length 80 } }); id generator: 'assigned', length: 20 }, { property('id') { nullable false } })

        then: 'the identifier has the length that was given, not the 80 of the wildcard'
        columnsOf(mapping).id*.getAt(1) == [20]
    }

    void 'a length that the declaration of the identifier column sets is kept over the wildcard and the identifier length'() {
        when:
        Mapping mapping = define { property('id') { column { length 40 } }; '*'(property { column { length 80 } }); id generator: 'assigned', length: 20 }.build()

        then:
        columnsOf(mapping).id*.getAt(1) == [40]
    }

    void 'sizing an identifier whose declaration has parameters for its generator keeps them'() {
        given:
        Properties params = new Properties()
        params.setProperty('sequence', 'orders_seq')

        when:
        Mapping mapping = define { id generator: 'sequence', length: 20; property('id') { generator = 'sequence'; typeParams = params } }.build()
        PropertyConfig id = mapping.columns['id']
        Properties copied = new Properties()
        copied.putAll(id.typeParams)

        then:
        copied.getProperty('sequence') == 'orders_seq'
    }

    void 'sizing an identifier whose declaration has no join table does not fail'() {
        when:
        Mapping mapping = define { property('id') { joinTable = null; column { name 'custom_id' } }; id generator: 'assigned', length: 20 }.build()

        then:
        columnsOf(mapping).id == [['custom_id', 20, null]]
    }

    void 'a copy of a property keeps the parameters of its type, those it inherits as defaults too, and does not share them'() {
        given:
        Properties base = new Properties()
        base.setProperty('inherited', 'a')
        Properties params = new Properties(base)
        params.setProperty('own', 'b')
        PropertyConfig original = new PropertyConfig(typeParams: params)

        when:
        PropertyConfig copy = (PropertyConfig) original.clone()
        copy.typeParams.setProperty('extra', 'c')
        Properties flat = new Properties()
        flat.putAll(copy.typeParams)

        then: 'the copy answers every lookup and lists every name'
        copy.typeParams.getProperty('inherited') == 'a'
        copy.typeParams.stringPropertyNames() == ['inherited', 'own', 'extra'] as Set
        original.typeParams.getProperty('extra') == null
        flat.getProperty('own') == 'b'

        when: 'there are no parameters'
        PropertyConfig plain = (PropertyConfig) new PropertyConfig().clone()

        then:
        plain.typeParams == null
    }
}
