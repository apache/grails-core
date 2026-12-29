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
package org.grails.web.servlet

import java.util.concurrent.ConcurrentHashMap

import spock.lang.Specification

class GrailsFlashScopeSerializationSpec extends Specification {

    void 'serialized flash supplies both maps to older nodes with current #local and pending #message'() {
        given:
        def flash = new GrailsFlashScope(registerWithSession)
        if (local != null) {
            flash.now.local = local
        }
        if (message != null) {
            flash.message = message
        }

        when:
        def bytes = new ByteArrayOutputStream()
        bytes.withObjectOutputStream { it.writeObject(flash) }
        def restored = new ByteArrayInputStream(bytes.toByteArray()).withObjectInputStream(GrailsFlashScope.classLoader) {
            it.readObject() as GrailsFlashScope
        }

        then: 'serialization leaves unused maps unallocated on the live scope'
        (flash.@current == null) == (local == null)
        (flash.@next == null) == (message == null)

        and: 'default deserialization provides the fields older nodes rely on'
        restored.@registerWithSession == registerWithSession
        restored.@current instanceof ConcurrentHashMap
        restored.@next instanceof ConcurrentHashMap
        !restored.@current.is(restored.@next)
        restored.local == local
        restored.message == message

        when:
        restored.next()

        then:
        restored.local == null
        restored.message == message

        when:
        restored.next()

        then:
        restored.isEmpty()

        where:
        local  | message | registerWithSession
        null   | null    | true
        null   | 'saved' | false
        'here' | null    | true
        'here' | 'saved' | false
    }
}
