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

import spock.lang.Specification

import org.springframework.validation.MapBindingResult

import org.grails.web.servlet.older.GrailsFlashScope as OlderGrailsFlashScope

class GrailsFlashScopeSerializationSpec extends Specification {

    void 'a retained now map cannot write into the redirected request after passivation with queued=#queued'() {
        given:
        def flash = new GrailsFlashScope(false)
        Map original = flash.now
        original.failure = new IllegalArgumentException('local')
        def errors = new MapBindingResult([title: ''], 'book')
        errors.rejectValue('title', 'required')
        original.errors = errors
        if (queued) {
            flash.notice = 'saved'
        }

        when:
        def bytes = new ByteArrayOutputStream()
        bytes.withObjectOutputStream { it.writeObject([flash, original]) }
        def state = new ByteArrayInputStream(bytes.toByteArray()).withObjectInputStream(GrailsFlashScope.classLoader) {
            it.readObject()
        }
        GrailsFlashScope restored = state[0]
        Map earlier = state[1]
        restored.next()
        restored.now.status = 'current'
        earlier.status = 'late'

        then:
        restored.status == 'current'
        restored.failure == null
        restored.errors == null
        restored.notice == (queued ? 'saved' : null)

        when:
        restored.next()

        then:
        restored.isEmpty()

        where:
        queued << [false, true]
    }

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
        def olderNode = readOnOlderNode(bytes.toByteArray())

        then: 'the live scope is unchanged'
        flash.local == local
        flash.message == message

        and:
        restored.local == local
        restored.message == message

        and:
        olderNode.registeredWithSession == registerWithSession
        olderNode.now == (local != null ? [local: local] : [:])

        when: 'the older node advances the flash, which clears both maps unconditionally'
        olderNode.next()

        then:
        olderNode.now == (message != null ? [message: message] : [:])

        when:
        olderNode.next()

        then:
        olderNode.now == [:]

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

    /** Reads the flash as an older node does, with the class of an earlier release. */
    private static OlderGrailsFlashScope readOnOlderNode(byte[] bytes) {
        new OlderNodeInputStream(new ByteArrayInputStream(bytes)).withCloseable { it.readObject() as OlderGrailsFlashScope }
    }

    private static class OlderNodeInputStream extends ObjectInputStream {

        OlderNodeInputStream(InputStream input) {
            super(input)
        }

        @Override
        protected Class<?> resolveClass(ObjectStreamClass description) {
            description.name == GrailsFlashScope.name ? OlderGrailsFlashScope : super.resolveClass(description)
        }
    }
}
