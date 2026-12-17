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
 * A length given to the identifier in {@code MappingBuilder.orm} reaches the id column, as it does in the closure form of a mapping.
 */
@Issue('https://github.com/apache/grails-core/issues/14497')
class IdentityLengthMappingSpec extends Specification {

    void 'the length given to the id sizes the id column in the builder, as in the closure form'() {
        when:
        Mapping builder = define { id generator: 'assigned', length: 20 }.build()
        Mapping closure = new HibernateMappingBuilder('Foo').evaluate({ id generator: 'assigned', length: 20 })

        then:
        builder.columns['id'].columns*.length == [20]
        builder.columns['id'].columns*.length == closure.columns['id'].columns*.length
        builder.identity.generator == 'assigned'
    }

    void 'the length goes to the column of the identifier that is named'() {
        when:
        Mapping mapping = define { id name: 'code', length: 20 }.build()

        then:
        mapping.columns['code'].columns*.length == [20]
        !mapping.columns.containsKey('id')
    }

    void 'a wildcard column is the start of the id column, so its sql type stays'() {
        when:
        Mapping mapping = define {
            '*'(property { column { sqlType 'char(30)' } })
            id generator: 'assigned', length: 20
        }.build()
        PropertyConfig id = mapping.columns['id']

        then:
        id.columns.size() == 1
        id.columns[0].length == 20
        id.columns[0].sqlType == 'char(30)'
    }

    void 'a later column declaration of the id fills in the same column, and its own length wins'() {
        when:
        Mapping named = define {
            id generator: 'assigned', length: 20
            property('id') { column { name 'custom_id' } }
        }.build()
        Mapping sized = define {
            id generator: 'assigned', length: 20
            property('id') { column { name 'custom_id'; length 30 } }
        }.build()

        then:
        named.columns['id'].columns*.name == ['custom_id']
        named.columns['id'].columns*.length == [20]
        sized.columns['id'].columns*.name == ['custom_id']
        sized.columns['id'].columns*.length == [30]
    }

    void 'a length that is not a positive number gives the id no column'() {
        when:
        Mapping mapping = define { id generator: 'assigned', length: value }.build()

        then:
        !mapping.columns.containsKey('id')

        where:
        value << [0, -1, '20', null]
    }

    void 'an id with no length is unchanged, and a null map does not throw'() {
        when:
        Mapping mapping = define { id generator: 'assigned' }.build()
        Mapping nothing = define { id((Map) null) }.build()

        then:
        !mapping.columns.containsKey('id')
        mapping.identity.generator == 'assigned'
        !nothing.columns.containsKey('id')
    }
}
