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
package org.grails.datastore.mapping.config

import org.grails.datastore.mapping.core.connections.ConnectionSource
import spock.lang.Specification

class EntityDatasourcesSpec extends Specification {

    void 'an entity uses the default data source when its mapping names none'() {
        expect:
        new Entity().datasources == [ConnectionSource.DEFAULT]
    }

    void 'the name DEFAULT means the default data source when set with #description'() {
        given:
        final entity = new Entity()

        when:
        configure(entity)

        then:
        entity.datasources == expected

        where:
        description            | configure                                        || expected
        'datasource'           | { it.datasource('DEFAULT') }                     || ['default']
        'connection'           | { it.connection('DEFAULT') }                     || ['default']
        'connections'          | { it.connections('lookup', 'DEFAULT') }          || ['lookup', 'default']
        'a list'               | { it.connections(['DEFAULT', 'lookup']) }        || ['default', 'lookup']
        'the property'         | { it.datasources = ['lookup', 'DEFAULT'] }       || ['lookup', 'default']
        'the builder method'   | { it.datasources(['lookup', 'DEFAULT']) }        || ['lookup', 'default']
        'both names'           | { it.datasources = ['default', 'DEFAULT'] }      || ['default']
    }

    void 'other data source names are kept as they are'() {
        expect:
        new Entity(datasources: names).datasources == names

        where:
        names << [['lookup', 'auditing'], ['ALL'], ['Default'], [], null]
    }
}
