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
package org.grails.datastore.gorm.internal

import spock.lang.Specification

class ConnectionApisSpec extends Specification {

    void 'a class GORM does not know cannot be queried through a connection'() {
        expect:
        !ConnectionApis.queries(String, 'second')
    }

    void 'an instance of a class GORM does not know is refused as it is when no connection is stated'() {
        when:
        ConnectionApis.validationApiOf('not an entity')

        then:
        IllegalStateException e = thrown()
        e.message.contains('java.lang.String')
    }

    void 'an instance of a class GORM does not know is refused the same way inside a validation on a named connection'() {
        given:
        Object instance = 'not an entity'

        when:
        ValidationConnection.call('second', instance) { ConnectionApis.validationApiOf(instance) }

        then:
        IllegalStateException e = thrown()
        e.message.contains('java.lang.String')
    }
}
