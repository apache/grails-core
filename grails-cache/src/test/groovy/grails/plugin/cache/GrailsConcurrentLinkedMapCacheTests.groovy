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
package grails.plugin.cache

import com.googlecode.concurrentlinkedhashmap.ConcurrentLinkedHashMap
import spock.lang.Specification

/**
 * @author Jakob Drangmeister
 */
class GrailsConcurrentLinkedMapCacheTests extends Specification {

    void 'cache exposes its name, native store, capacity and null policy'() {
        given:
        def small = new GrailsConcurrentLinkedMapCache('small', 1000)
        def big = new GrailsConcurrentLinkedMapCache('big', 5000000, false)

        expect:
        small.name == 'small'
        small.nativeCache instanceof ConcurrentLinkedHashMap
        small.capacity == 1000
        small.allowNullValues
        big.name == 'big'
        big.nativeCache instanceof ConcurrentLinkedHashMap
        big.capacity == 5000000
        !big.allowNullValues
    }

    void 'putIfAbsent stores a null and keeps the existing null on subsequent writes'() {
        given:
        def cache = new GrailsConcurrentLinkedMapCache('cache', 10, true)

        expect:
        cache.get('empty') == null
        cache.putIfAbsent('empty', null) == null
        cache.get('empty').get() == null
        cache.get('empty', String) == null
        cache.putIfAbsent('empty', 'replacement').get() == null
        cache.putIfAbsent('empty', null).get() == null
        cache.get('empty').get() == null
        cache.size == 1
    }

    void 'putIfAbsent preserves an existing value when offered a null'() {
        given:
        def cache = new GrailsConcurrentLinkedMapCache('cache', 10)
        cache.put('key', 'value')

        expect:
        cache.putIfAbsent('key', null).get() == 'value'
        cache.get('key') instanceof GrailsValueWrapper
        cache.get('key').get() == 'value'
        cache.get('key', String) == 'value'
        cache.size == 1
    }

    void 'a cache with null values disabled rejects null insertions'() {
        given:
        def cache = new GrailsConcurrentLinkedMapCache('cache', 10, false)

        when:
        cache.putIfAbsent('key', null)

        then:
        thrown(NullPointerException)
        cache.size == 0
    }

    void 'typed reads still reject incompatible values'() {
        given:
        def cache = new GrailsConcurrentLinkedMapCache('cache', 10)
        cache.put('key', 1)

        when:
        cache.get('key', String)

        then:
        thrown(IllegalStateException)
    }

    void 'eviction removes one entry and clear removes the rest'() {
        given:
        def cache = new GrailsConcurrentLinkedMapCache('cache', 10)
        cache.put('one', 'first')
        cache.put('two', 'second')

        when:
        cache.evict('one')

        then:
        cache.get('one') == null
        cache.get('two').get() == 'second'
        cache.size == 1

        when:
        cache.clear()

        then:
        cache.size == 0
    }

    void 'hottest keys follow access order and capacity evicts the least recently used entries'() {
        given:
        def cache = new GrailsConcurrentLinkedMapCache('cache', 10)
        10.times { cache.put(it, it) }

        when:
        cache.get(1)
        cache.get(2)

        then:
        cache.hottestKeys.toList() == [2, 1, 9, 8, 7, 6, 5, 4, 3, 0]

        when:
        (10..18).each { cache.put(it, it) }

        then:
        cache.size == 10
        cache.hottestKeys.toList() == [18, 17, 16, 15, 14, 13, 12, 11, 10, 2]
    }
}
