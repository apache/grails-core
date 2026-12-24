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
 * A length given to the identifier in {@code MappingBuilder.orm} is kept for the binder and changes no column of the mapping, so it
 * cannot narrow a column the application declared, shared or renamed. The sizes the database gets are in {@code IdentityLengthSpec}.
 */
@Issue('https://github.com/apache/grails-core/issues/14497')
class IdentityLengthMappingSpec extends Specification {

    void 'the length given to the id changes no column of the mapping'() {
        when:
        Mapping mapping = define { id generator: 'assigned', length: 20 }.build()

        then:
        !mapping.columns.containsKey('id')
        mapping.identity.generator == 'assigned'
    }

    void 'a column declared for the id keeps its own length in either order'() {
        when:
        Mapping before = define {
            property('id') { column { name 'ident'; length 40 } }
            id generator: 'assigned', length: 20
        }.build()
        Mapping after = define {
            id generator: 'assigned', length: 20
            property('id') { column { name 'ident'; length 40 } }
        }.build()

        then:
        before.columns['id'].columns*.length == [40]
        after.columns['id'].columns*.length == [40]
    }

    void 'a property config shared by two properties is not narrowed by the id length'() {
        when:
        Mapping mapping = define {
            PropertyConfig common = property { column { index 'idx' } }
            code(common)
            other(common)
            id name: 'code', generator: 'assigned', length: 20
        }.build()

        then:
        mapping.columns['code'].columns*.length == mapping.columns['other'].columns*.length
        mapping.columns['code'].columns.every { it.length == -1 }
    }

    void 'renaming the id leaves the property it was first named after unchanged'() {
        when:
        Mapping mapping = define {
            id name: 'oldCode', generator: 'assigned', length: 20
            id name: 'code'
        }.build()

        then:
        !mapping.columns.containsKey('oldCode')
        !mapping.columns.containsKey('code')
        mapping.identity.name == 'code'
    }

    void 'a wildcard declared before or after the id length is the same wildcard'() {
        when:
        Mapping before = define {
            '*'(property { column { sqlType 'char(30)' } })
            id generator: 'assigned', length: 20
        }.build()
        Mapping after = define {
            id generator: 'assigned', length: 20
            '*'(property { column { sqlType 'char(30)' } })
        }.build()

        then:
        !before.columns.containsKey('id')
        !after.columns.containsKey('id')
        before.columns['*'].columns*.sqlType == ['char(30)']
        after.columns['*'].columns*.sqlType == ['char(30)']
    }

    void 'a null map does not throw'() {
        when:
        Mapping nothing = define { id((Map) null) }.build()

        then:
        !nothing.columns.containsKey('id')
    }
}
