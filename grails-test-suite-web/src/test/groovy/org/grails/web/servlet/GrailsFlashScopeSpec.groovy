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

import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import org.springframework.web.context.request.RequestContextHolder

import grails.util.GrailsWebMockUtil
import grails.web.mvc.FlashScope
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes
import spock.lang.Specification

class GrailsFlashScopeSpec extends Specification {

    void 'reading and advancing an unused flash leaves its maps unallocated'() {
        given:
        def flash = new GrailsFlashScope(false)
        int hash = flash.hashCode()

        when:
        flash.next()
        flash.clear()
        flash.put('absent', null)

        then:
        flash.isEmpty()
        flash.size() == 0
        flash.get(FlashScope.CHAIN_MODEL) == null
        !flash.containsKey('absent')
        !flash.containsValue('absent')
        flash.remove('absent') == null
        flash.keySet().isEmpty()
        flash.entrySet().isEmpty()
        flash.values().isEmpty()
        flash.equals(flash)
        flash.hashCode() == hash
        flash.@current == null
        flash.@next == null

        when:
        def restored = deserialize(serialize(flash))
        restored.now.local = 'current'
        restored.put(FlashScope.CHAIN_MODEL, [id: 1])
        def populated = deserialize(serialize(restored))

        then:
        populated.local == 'current'
        populated.chainModel == [id: 1]

        when:
        populated.next()

        then:
        populated.now == [chainModel: [id: 1]]
        populated.local == null

        when:
        populated.next()

        then:
        populated.isEmpty()
    }

    void 'views of an empty flash scope are mutable and leave backing maps unallocated'() {
        given:
        def flash = new GrailsFlashScope(false)
        def keys = flash.keySet()
        def values = flash.values()
        def entries = flash.entrySet()

        when:
        boolean keyAdded = keys.add('x')
        boolean valueAdded = values.add('x')
        boolean entryAdded = entries.add(new AbstractMap.SimpleEntry<>('x', 'y'))

        then:
        keyAdded
        valueAdded
        entryAdded
        keys == ['x'] as Set
        values == ['x']
        entries == [new AbstractMap.SimpleEntry<>('x', 'y')] as Set
        flash.isEmpty()
        flash.size() == 0
        flash.keySet().isEmpty()
        flash.values().isEmpty()
        flash.entrySet().isEmpty()
        flash.@current == null
        flash.@next == null
    }

    void 'an unused flash retains concurrent map null checks for #operation'() {
        given:
        def flash = new GrailsFlashScope(false)

        when:
        flash."${operation}"(null)

        then:
        thrown(NullPointerException)

        where:
        operation << ['get', 'containsKey', 'containsValue', 'remove']
    }

    void 'a pending entry named now takes precedence over the writable current map'() {
        given:
        def flash = new GrailsFlashScope(false)
        def current = flash.getNow()
        flash.put('now', 'pending')

        expect:
        flash.get('now') == 'pending'
        flash.remove('now') == 'pending'
        flash.get('now').is(current)

        when:
        flash.next()
        current.put('expired', true)

        then:
        flash.isEmpty()
    }

    void 'only writing through the flash scope registers it with the session'() {
        given:
        GrailsWebMockUtil.bindMockWebRequest()
        def webRequest = GrailsWebRequest.lookup()
        def request = webRequest.currentRequest
        def flash = webRequest.flashScope

        when:
        flash.next()
        flash.now.local = 'one'

        then:
        request.getSession(false) == null
        webRequest.flashScope.is(flash)

        when:
        flash.message = 'two'

        then:
        request.getSession(false).getAttribute(GrailsApplicationAttributes.FLASH_SCOPE).is(flash)
        webRequest.flashScope.is(flash)

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'concurrent first writes share the same current and next maps'() {
        given:
        def flash = new GrailsFlashScope(false)
        int workers = 8
        def pool = Executors.newFixedThreadPool(workers)
        def barrier = new CyclicBarrier(workers)

        when:
        def tasks = (0..<workers).collect { int index ->
            pool.submit({
                barrier.await(10, TimeUnit.SECONDS)
                flash.getNow().put('current' + index, index)
                flash.put('next' + index, index)
            } as Callable)
        }
        tasks.each { it.get(15, TimeUnit.SECONDS) }

        then:
        flash.size() == 2 * workers
        (0..<workers).every { flash.get('current' + it) == it && flash.get('next' + it) == it }

        when:
        def previous = flash.now
        flash.next()

        then:
        previous.isEmpty()
        flash.size() == workers
        (0..<workers).every { flash.get('next' + it) == it }

        cleanup:
        pool.shutdownNow()
    }

    void 'current and pending entries retain their lookup, removal and expiry rules'() {
        given:
        def flash = new GrailsFlashScope(false)
        flash.now.local = 1
        flash.putAll([message: 2, pending: 3])
        flash.now.message = 4

        expect:
        flash.message == 2
        flash.containsKey('local')
        flash.containsValue(3)
        flash.values() as Set == [1, 2, 3, 4] as Set
        flash.keySet() == ['local', 'message', 'pending'] as Set
        flash.entrySet()*.value as Set == [1, 2, 3, 4] as Set
        flash.remove('message') == 4
        flash.remove('message') == 2
        flash.put('pending', null) == 3
        flash.put('local', 5) == null
        flash.now.isEmpty()

        when:
        flash.next()

        then:
        flash.local == 5

        when:
        flash.clear()

        then:
        flash.isEmpty()
    }

    void 'advancing flash restores errors inside a chain model'() {
        given:
        def flash = new GrailsFlashScope(false)
        def item = new FlashItem(errors: ['invalid'])
        flash.chainModel = [items: [item]]
        item.errors = null

        when:
        flash.next()

        then:
        flash.chainModel.items.first().errors == ['invalid']
    }

    private static byte[] serialize(GrailsFlashScope flash) {
        def bytes = new ByteArrayOutputStream()
        bytes.withObjectOutputStream { it.writeObject(flash) }
        bytes.toByteArray()
    }

    private static GrailsFlashScope deserialize(byte[] bytes) {
        new ByteArrayInputStream(bytes).withObjectInputStream(GrailsFlashScope.classLoader) {
            it.readObject() as GrailsFlashScope
        }
    }

    private static class FlashItem {
        List<String> errors
    }

    void 'Test accessing flash.now as a property'() {
        given:
        def flash = new GrailsFlashScope()

        when:
        flash.now.title = 'Grails'

        then:
        'Grails' == flash.now.title
    }
}
