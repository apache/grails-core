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

import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import org.springframework.cache.Cache
import org.springframework.cache.support.SimpleValueWrapper
import org.springframework.cache.transaction.TransactionAwareCacheDecorator
import org.springframework.security.core.userdetails.User
import org.springframework.transaction.support.TransactionSynchronizationManager

import grails.plugin.cache.GrailsConcurrentLinkedMapCacheManager
import grails.plugin.cache.GrailsConcurrentMapCacheManager
import org.grails.plugin.cache.GrailsCacheManager

class GrailsCacheTokenStorageServiceSpec extends Specification {

    private static final String NOT_IMPLEMENTED = 'does not implement Cache.evictIfPresent'

    private static final String NOT_REPORTED =
            'did not report from Cache.evictIfPresent the removal of a token it held when it was looked up'

    private service

    def setup() {
        service = newService(new GrailsConcurrentMapCacheManager())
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

    void "throw token not found exception if there is no principal to remove for a given token"() {
        when:
        service.removeToken('token-does-not-exists')

        then:
        thrown(TokenNotFoundException)
    }

    @Unroll
    void "a token is removed once from a cache of the #cacheManager.class.simpleName"() {
        given:
        def storage = newService(cacheManager)
        storage.storeToken('12345', new User('foo', 'bar', []))

        when:
        storage.removeToken('12345')

        then:
        !storage.cache.get('12345')

        when:
        storage.removeToken('12345')

        then:
        thrown(TokenNotFoundException)

        where:
        cacheManager << [new GrailsConcurrentMapCacheManager(), new GrailsConcurrentLinkedMapCacheManager()]
    }

    void "once a removal has shown that the cache reports it, a token is evicted without a look-up"() {
        given:
        Cache cache = Mock(Cache)
        def storage = newService(cacheManagerOf(cache))

        when: 'a stored token is removed'
        storage.removeToken('12345')

        then: 'it is looked up, and the cache reports that it held it'
        1 * cache.get('12345') >> new SimpleValueWrapper(new User('foo', 'bar', []))
        1 * cache.evictIfPresent('12345') >> true
        0 * cache._

        when: 'another token is removed'
        storage.removeToken('67890')

        then: 'the cache is asked once, and reports that it did not hold the token'
        1 * cache.evictIfPresent('67890') >> false
        0 * cache._
        thrown(TokenNotFoundException)
    }

    void "a token that is gone by the time it is evicted does not keep the token storage looking tokens up"() {
        given:
        Cache cache = Mock(Cache)
        def storage = newService(cacheManagerOf(cache))

        when: 'a stored token expires, or is removed elsewhere, between its look-up and its eviction'
        storage.removeToken('12345')

        then: 'the removal returns, as the cache held the token when it was looked up'
        1 * cache.get('12345') >> new SimpleValueWrapper(new User('foo', 'bar', []))
        1 * cache.evictIfPresent('12345') >> false
        _ * cache.getName() >> 'tokenStorage'
        0 * cache._

        when: 'another stored token is removed'
        storage.removeToken('67890')

        then: 'it is looked up, and the cache reports that it held it'
        1 * cache.get('67890') >> new SimpleValueWrapper(new User('foo', 'bar', []))
        1 * cache.evictIfPresent('67890') >> true
        0 * cache._

        when: 'a third token is removed'
        storage.removeToken('abcde')

        then: 'the cache is asked nothing but evictIfPresent'
        1 * cache.evictIfPresent('abcde') >> true
        0 * cache._
    }

    @Unroll
    void "a token is removed once from a cache that #description"() {
        given:
        def storage = newService(cacheManagerOf(cache))
        ['12345', '67890'].each { String token -> storage.storeToken(token, new User('foo', 'bar', [])) }

        when: 'a stored token is removed'
        storage.removeToken('12345')

        then:
        !storage.cache.get('12345')

        when: 'it is removed again'
        storage.removeToken('12345')

        then:
        thrown(TokenNotFoundException)

        when: 'another stored token is removed'
        storage.removeToken('67890')

        then:
        !storage.cache.get('67890')

        when:
        storage.removeToken('token-does-not-exist')

        then:
        thrown(TokenNotFoundException)

        where:
        description                                         | cache
        'implements evictIfPresent'                         | new EvictIfPresentMapCache()
        'does not implement evictIfPresent'                 | new MapCache()
        'implements evictIfPresent, in a decorator'         | decorated(new EvictIfPresentMapCache())
        'does not implement evictIfPresent, in a decorator' | decorated(new MapCache())
    }

    @Unroll
    void "inside a transaction, a token is removed at once from a cache that #description, in a TransactionAwareCacheDecorator"() {
        given:
        def storage = newService(cacheManagerOf(decorated(cache)))
        ['12345', '67890'].each { String token -> storage.storeToken(token, new User('foo', 'bar', [])) }
        TransactionSynchronizationManager.initSynchronization()

        when: 'two stored tokens are removed'
        storage.removeToken('12345')
        storage.removeToken('67890')

        then: 'the cache no longer holds them, before the transaction ends'
        !cache.get('12345')
        !cache.get('67890')

        when: 'one is removed again'
        storage.removeToken('67890')

        then:
        thrown(TokenNotFoundException)

        cleanup:
        TransactionSynchronizationManager.clearSynchronization()

        where:
        description                         | cache
        'implements evictIfPresent'         | new EvictIfPresentMapCache()
        'does not implement evictIfPresent' | new MapCache()
    }

    @Unroll
    void "a cache that #description is warned about #count time(s)"() {
        given:
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        Logger logger = (Logger) LoggerFactory.getLogger(GrailsCacheTokenStorageService)
        logger.addAppender(appender)
        logger.level = Level.WARN

        when: 'the token storage starts, and two tokens are stored and removed'
        def storage = newService(cacheManagerOf(cache))
        ['12345', '67890'].each { String token ->
            storage.storeToken(token, new User('foo', 'bar', []))
            storage.removeToken(token)
        }

        then:
        def warnings = appender.list.findAll { it.level == Level.WARN }*.formattedMessage
        warnings.size() == count
        warnings.every { String message ->
            message.startsWith("The cache 'tokenStorage' (${cache.getClass().name}) ${reason}, so a token is looked up")
        }

        cleanup:
        logger.detachAppender(appender)
        logger.level = null

        where:
        description                                         | cache                                   || count | reason
        'implements evictIfPresent'                         | new EvictIfPresentMapCache()            || 0     | null
        'does not implement evictIfPresent'                 | new MapCache()                          || 1     | NOT_IMPLEMENTED
        'implements evictIfPresent, in a decorator'         | decorated(new EvictIfPresentMapCache()) || 0     | null
        'does not implement evictIfPresent, in a decorator' | decorated(new MapCache())               || 1     | NOT_REPORTED
    }

    @Unroll
    void "of concurrent removals of one token from a cache of the #cacheManager.class.simpleName, one removes it"() {
        given:
        def storage = newService(cacheManager)
        int removals = 4
        ExecutorService executor = Executors.newFixedThreadPool(removals)

        when: 'each of several tokens is removed by concurrent removals'
        List<Integer> removedCounts = (1..20).collect { int round ->
            String token = "token-${round}"
            storage.storeToken(token, new User('foo', 'bar', []))
            CountDownLatch start = new CountDownLatch(1)
            List<Future<Boolean>> results = (1..removals).collect {
                executor.submit({
                    start.await()
                    removal(storage, token).call()
                } as Callable<Boolean>)
            }
            start.countDown()
            results.count { Future<Boolean> result -> result.get() } as Integer
        }

        then: 'exactly one removal of each token removed it, and the others did not find it'
        removedCounts.every { it == 1 }

        cleanup:
        executor?.shutdownNow()

        where:
        cacheManager << [new GrailsConcurrentMapCacheManager(), new GrailsConcurrentLinkedMapCacheManager()]
    }

    void "of two concurrent removals of one token from a cache that does not implement evictIfPresent, one removes it"() {
        given: 'a cache that holds each of its first two look-ups until it is released'
        def cache = new HoldingMapCache()
        def storage = newService(cacheManagerOf(cache))
        storage.storeToken('12345', new User('foo', 'bar', []))
        FutureTask<Boolean> first = new FutureTask<>(removal(storage, '12345'))
        FutureTask<Boolean> second = new FutureTask<>(removal(storage, '12345'))
        Thread secondThread = new Thread(second)

        when: 'the first removal starts'
        new Thread(first).start()

        then: 'it has looked the token up'
        cache.lookedUp[0].await(30, TimeUnit.SECONDS)

        when: 'the second removal starts'
        secondThread.start()

        then: 'it looks the token up as well, or waits to'
        new PollingConditions(timeout: 30).eventually {
            assert cache.lookUps.get() == 2 || secondThread.state in [Thread.State.BLOCKED, Thread.State.WAITING]
        }

        when: 'the look-ups are released'
        cache.releaseAll()

        then: 'the first removal removed the token, and the second did not find it'
        first.get(30, TimeUnit.SECONDS)
        !second.get(30, TimeUnit.SECONDS)

        cleanup:
        cache.releaseAll()
    }

    void "of two removals of one token at the moment a removal shows that the cache reports it, one removes it"() {
        given: 'a cache that implements evictIfPresent, and holds each of its first two look-ups until it is released'
        def cache = new HoldingEvictIfPresentMapCache()
        def storage = newService(cacheManagerOf(cache))
        ['12345', '67890'].each { String token -> storage.storeToken(token, new User('foo', 'bar', [])) }
        FutureTask<Boolean> first = new FutureTask<>(removal(storage, '12345'))
        FutureTask<Boolean> waiting = new FutureTask<>(removal(storage, '67890'))
        Thread waitingThread = new Thread(waiting)

        when: 'the first removal of a stored token starts'
        new Thread(first).start()

        then: 'it has looked the token up'
        cache.lookedUp[0].await(30, TimeUnit.SECONDS)

        when: 'a removal of another token starts'
        waitingThread.start()

        then: 'it waits for the first removal'
        new PollingConditions(timeout: 30).eventually {
            assert waitingThread.state == Thread.State.BLOCKED
        }

        when: 'the look-up of the first removal is released'
        cache.released[0].countDown()

        then: 'the first removal removed its token, so the cache has reported a removal'
        first.get(30, TimeUnit.SECONDS)

        and: 'the waiting removal has looked its token up, or has finished'
        new PollingConditions(timeout: 30).eventually {
            assert cache.lookUps.get() == 2 || waiting.done
        }

        when: 'the token of the waiting removal is removed in one step, and a look-up of it released'
        boolean removedInOneStep = removal(storage, '67890').call()
        cache.released[1].countDown()

        then: 'one of the two removals removed it'
        [removedInOneStep, waiting.get(30, TimeUnit.SECONDS)].count { it } == 1

        cleanup:
        cache.releaseAll()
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

    private static GrailsCacheTokenStorageService newService(GrailsCacheManager cacheManager) {
        def storage = new GrailsCacheTokenStorageService(grailsCacheManager: cacheManager, cacheName: 'tokenStorage')
        storage.init()
        storage
    }

    private static Callable<Boolean> removal(GrailsCacheTokenStorageService storage, String token) {
        { ->
            try {
                storage.removeToken(token)
                return true
            } catch (TokenNotFoundException ignored) {
                return false
            }
        } as Callable<Boolean>
    }

    private static Cache decorated(Cache cache) {
        new TransactionAwareCacheDecorator(cache)
    }

    private GrailsCacheManager cacheManagerOf(Cache cache) {
        Stub(GrailsCacheManager) {
            getCache('tokenStorage') >> cache
        }
    }

    /**
     * A cache that leaves {@link Cache#evictIfPresent} to its default, which evicts the key and reports that the
     * cache did not hold it.
     */
    private static class MapCache implements Cache {

        protected final Map<Object, Object> store = new ConcurrentHashMap<>()

        @Override
        String getName() {
            'tokenStorage'
        }

        @Override
        Object getNativeCache() {
            store
        }

        @Override
        Cache.ValueWrapper get(Object key) {
            Object value = store.get(key)
            value == null ? null : new SimpleValueWrapper(value)
        }

        @Override
        <T> T get(Object key, Class<T> type) {
            type.cast(store.get(key))
        }

        @Override
        <T> T get(Object key, Callable<T> valueLoader) {
            (T) store.computeIfAbsent(key) { valueLoader.call() }
        }

        @Override
        void put(Object key, Object value) {
            store.put(key, value)
        }

        @Override
        void evict(Object key) {
            store.remove(key)
        }

        @Override
        void clear() {
            store.clear()
        }
    }

    private static class EvictIfPresentMapCache extends MapCache {

        @Override
        boolean evictIfPresent(Object key) {
            store.remove(key) != null
        }
    }

    /**
     * A cache that leaves {@link Cache#evictIfPresent} to its default, and holds each of its first two look-ups, after
     * the key has been looked up, until that look-up is released.
     */
    private static class HoldingMapCache extends MapCache {

        final AtomicInteger lookUps = new AtomicInteger()
        final List<CountDownLatch> lookedUp = [new CountDownLatch(1), new CountDownLatch(1)]
        final List<CountDownLatch> released = [new CountDownLatch(1), new CountDownLatch(1)]

        @Override
        Cache.ValueWrapper get(Object key) {
            Cache.ValueWrapper value = super.get(key)
            int lookUp = lookUps.incrementAndGet()
            if (lookUp <= released.size()) {
                lookedUp[lookUp - 1].countDown()
                released[lookUp - 1].await(30, TimeUnit.SECONDS)
            }
            value
        }

        void releaseAll() {
            released*.countDown()
        }
    }

    private static class HoldingEvictIfPresentMapCache extends HoldingMapCache {

        @Override
        boolean evictIfPresent(Object key) {
            store.remove(key) != null
        }
    }
}
