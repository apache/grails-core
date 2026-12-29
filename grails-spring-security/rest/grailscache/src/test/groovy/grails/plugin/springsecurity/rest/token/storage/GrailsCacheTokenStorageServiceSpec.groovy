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
package grails.plugin.springsecurity.rest.token.storage

import spock.lang.Specification

import org.springframework.cache.transaction.TransactionAwareCacheDecorator
import org.springframework.security.core.userdetails.User
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionSynchronizationUtils

import grails.plugin.cache.GrailsConcurrentLinkedMapCache
import grails.plugin.cache.GrailsConcurrentMapCacheManager
import org.grails.plugin.cache.GrailsCacheManager

class GrailsCacheTokenStorageServiceSpec extends Specification {

    private service

    def setup() {
        service = new GrailsCacheTokenStorageService(grailsCacheManager: new GrailsConcurrentMapCacheManager(), cacheName: 'tokenStorage')
        service.init()
    }

    void "store a principal for a given token"() {
        given:
        def tokenValue = '12345'
        def principal = new User('foo', 'bar', [])

        when:
        service.storeToken(tokenValue, principal)

        then:
        service.cache.get(tokenValue).get() == principal
    }

    void "load a principal by a given token"() {
        given:
        def tokenValue = '12345'
        def givenPrincipal = new User('foo', 'bar', [])
        service.storeToken(tokenValue, givenPrincipal)

        when:
        def loadedPrincipal = service.loadUserByToken(tokenValue)

        then:
        loadedPrincipal == givenPrincipal
    }

    void "throw token not found exception if cannot load a principal for a given token"() {
        when:
        service.loadUserByToken('token-does-not-exists')

        then:
        thrown(TokenNotFoundException)
    }

    void "remove a principal for a given token"() {
        given:
        def tokenValue = '12345'
        def givenPrincipal = new User('foo', 'bar', [])
        service.storeToken(tokenValue, givenPrincipal)

        when:
        service.removeToken(tokenValue)

        then:
        !service.cache.get(tokenValue)
    }

    void "removing an unknown token throws TokenNotFoundException"() {
        when:
        service.removeToken('unknown')

        then:
        thrown(TokenNotFoundException)
    }

    void "removing a token a second time throws TokenNotFoundException"() {
        given:
        service.storeToken('12345', new User('foo', 'bar', []))
        service.removeToken('12345')

        when:
        service.removeToken('12345')

        then:
        thrown(TokenNotFoundException)
    }

    void "removing a token calls the cache's custom eviction hook"() {
        given:
        def evicted = []
        service.cache = new GrailsConcurrentLinkedMapCache('tokenStorage', 10, true) {
            @Override
            void evict(Object key) {
                evicted << key
                super.evict(key)
            }
        }
        service.storeToken('12345', new User('foo', 'bar', []))

        when:
        service.removeToken('12345')

        then:
        evicted == ['12345']
        !service.cache.get('12345')
    }

    void "commit evicts a stored token after its queued update"() {
        given:
        def original = new User('foo', 'bar', [])
        service.storeToken('12345', original)
        beginCacheTransaction()

        when:
        service.storeToken('12345', new User('updated', 'bar', []))
        service.removeToken('12345')

        then:
        service.loadUserByToken('12345') == original

        when:
        TransactionSynchronizationUtils.triggerAfterCommit()

        then:
        !service.cache.get('12345')

        cleanup:
        TransactionSynchronizationManager.clearSynchronization()
    }

    void "a new token awaiting commit is not found but its queued write is still evicted"() {
        given:
        beginCacheTransaction()
        service.storeToken('12345', new User('foo', 'bar', []))

        when:
        service.removeToken('12345')

        then:
        thrown(TokenNotFoundException)

        when:
        TransactionSynchronizationUtils.triggerAfterCommit()

        then:
        !service.cache.get('12345')

        cleanup:
        TransactionSynchronizationManager.clearSynchronization()
    }

    void "rolling back a removal keeps the stored token"() {
        given:
        def principal = new User('foo', 'bar', [])
        service.storeToken('12345', principal)
        beginCacheTransaction()

        when:
        service.removeToken('12345')
        TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK)

        then:
        service.loadUserByToken('12345') == principal

        cleanup:
        TransactionSynchronizationManager.clearSynchronization()
    }

    void "throw illegal state exeption if grails cache manager was not injected"() {
        given:
        service.grailsCacheManager = null

        when:
        service.init()

        then:
        thrown(IllegalStateException)
    }

    void "throw illegal state exeption if cache name was not injected"() {
        given:
        service.cacheName = null

        when:
        service.init()

        then:
        thrown(IllegalStateException)
    }

    void "throw illegal state exeption if cache was not retrieved"() {
        given:
        service.grailsCacheManager = Mock(GrailsCacheManager)
        1 * service.grailsCacheManager.getCache(service.cacheName) >> null

        when:
        service.init()

        then:
        thrown(IllegalStateException)
    }

    private void beginCacheTransaction() {
        service.cache = new TransactionAwareCacheDecorator(service.cache)
        TransactionSynchronizationManager.initSynchronization()
    }
}
