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
}
