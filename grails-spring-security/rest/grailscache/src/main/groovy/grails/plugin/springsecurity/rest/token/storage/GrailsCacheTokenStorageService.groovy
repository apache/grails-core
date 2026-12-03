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

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import jakarta.annotation.PostConstruct

import org.springframework.cache.Cache
import org.springframework.security.core.userdetails.UserDetails

import org.grails.plugin.cache.GrailsCacheManager

/**
 * Uses <a href="http://grails.org/plugin/cache">Grails Cache plugin</a> to store and retrieve tokens.
 */
@Slf4j
@CompileStatic
class GrailsCacheTokenStorageService implements TokenStorageService {

    GrailsCacheManager grailsCacheManager
    String cacheName

    Cache cache

    /**
     * Whether {@link Cache#evictIfPresent} of the cache reports that the cache held the key: {@code null} until a
     * removal of a stored token has shown it.
     */
    private volatile Boolean cacheReportsEviction

    private final Object lookUpAndEvictLock = new Object()

    /** Whether a removal has warned that the cache did not report it; read and written under the lock. */
    private boolean warnedOfUnreportedEviction

    /**
     * Sets the cache that holds the tokens. A token is looked up before it is removed, one removal at a time, until
     * {@link Cache#evictIfPresent} of the cache has reported the removal of a token that was looked up; from then on
     * a token is removed in one step. A cache that does not implement {@link Cache#evictIfPresent}, whose default
     * evicts the key and reports that the cache did not hold it, stays on the look-up, and a warning says so once. So
     * does a cache that does not report the removal of a token it held, such as a cache that wraps one of those, with
     * a warning at the first removal it does not report; a token that expires, or is removed elsewhere, between its
     * look-up and its eviction gives the same warning, and the cache is still removed from in one step once it
     * reports a removal.
     */
    void setCache(Cache cache) {
        this.cache = cache
        cacheReportsEviction = cache == null || implementsEvictIfPresent(cache) ? null : Boolean.FALSE
        if (cacheReportsEviction == Boolean.FALSE) {
            warnOfLookUp('does not implement Cache.evictIfPresent')
        }
    }

    @Override
    void storeToken(String tokenValue, UserDetails principal) {
        cache.put(tokenValue, principal)
        log.debug "Stored principal $principal for token ${tokenValue}"
    }

    @Override
    UserDetails loadUserByToken(String tokenValue) throws TokenNotFoundException {
        def principal = cache.get(tokenValue)?.get()
        if (principal) {
            log.debug "Got principal $principal for token ${tokenValue}"
            return principal as UserDetails
        }
        def tokenNotFoundMsg = "No principal found for token $tokenValue"
        log.debug tokenNotFoundMsg
        throw new TokenNotFoundException(tokenNotFoundMsg)
    }

    /**
     * Removes the token in one step with {@link Cache#evictIfPresent}, so of two removals of the same token only the
     * one that removed it returns, and the other throws {@link TokenNotFoundException}. Both caches of the Grails
     * cache plugin report the removal. Until the cache has reported one, and with a cache that does not, the token
     * is looked up and then evicted, one removal at a time, so the same holds for removals through this service, as
     * long as the cache evicts the token when it is asked to. Two instances of the application that share such a
     * cache do not wait for each other, so removals of the same token at the same time in each of them can both
     * return, and so can two removals in this application from a cache that evicts a key only later, such as when a
     * transaction commits.
     */
    @Override
    void removeToken(String tokenValue) throws TokenNotFoundException {
        boolean removed = cacheReportsEviction ? cache.evictIfPresent(tokenValue) : lookUpAndEvict(tokenValue)
        if (!removed) {
            def tokenNotFoundMsg = "No principal found for token $tokenValue"
            log.debug tokenNotFoundMsg
            throw new TokenNotFoundException(tokenNotFoundMsg)
        }
        log.debug "Removed principal for token ${tokenValue}"
    }

    private boolean lookUpAndEvict(String tokenValue) {
        synchronized (lookUpAndEvictLock) {
            if (cacheReportsEviction) {
                // another removal has shown, while this one waited, that the cache reports it
                return cache.evictIfPresent(tokenValue)
            }
            if (cache.get(tokenValue) == null) {
                return false
            }
            // evictIfPresent rather than evict: it evicts at once also where evict waits for a transaction to commit,
            // as in Spring's TransactionAwareCacheDecorator, and its default evicts with evict
            boolean reported = cache.evictIfPresent(tokenValue)
            if (reported) {
                cacheReportsEviction = Boolean.TRUE
            } else if (cacheReportsEviction == null && !warnedOfUnreportedEviction) {
                // not a reason to stay on the look-up for good: the token may have expired, or been removed by
                // another instance of the application, since it was looked up
                warnedOfUnreportedEviction = true
                warnOfLookUp('did not report from Cache.evictIfPresent the removal of a token it held when it was ' +
                        'looked up')
            }
            return true
        }
    }

    private void warnOfLookUp(String reason) {
        log.warn("The cache '${cache.name}' (${cache.getClass().name}) ${reason}, so a token is looked up before " +
                'it is removed, one removal at a time in this application. Two instances of the application that ' +
                'share the cache can both succeed in logging out the same token at the same time, and so can two ' +
                'logouts in this application if the cache evicts a key only later, such as when a transaction commits')
    }

    private static boolean implementsEvictIfPresent(Cache cache) {
        cache.getClass().getMethod('evictIfPresent', Object).declaringClass != Cache
    }

    @PostConstruct
    void init() {
        if (!grailsCacheManager) {
            throw new IllegalStateException('GrailsCacheManager was not injected. ' +
                    'Install cache plugin to use this implementation of TokenStorageService')
        }
        if (!cacheName) {
            throw new IllegalStateException('Cache name for TokenStorageService was not injected. ' +
                    'Use grails.plugin.springsecurity.rest.token.storage.grailsCacheName to specify a cache name')
        }
        setCache(grailsCacheManager.getCache(cacheName))
        if (!cache) {
            throw new IllegalStateException("Could not retrieve a cache for name $cacheName. " +
                    "Did you specify a cache '$cacheName' in the cache configuration?")
        }
        log.debug "${this.class.simpleName} initialized successfully"
    }
}
