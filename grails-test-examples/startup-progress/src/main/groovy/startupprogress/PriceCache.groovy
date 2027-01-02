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
package startupprogress

import java.time.Duration
import java.util.concurrent.CompletableFuture

import groovy.transform.CompileStatic

import org.springframework.beans.factory.InitializingBean
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.core.env.Environment

import grails.boot.StartupTask
import grails.boot.StartupWait

/**
 * Warms a cache of prices on a thread of its own, named {@code price-cache-warmer}, from the moment it is created,
 * so the application goes on starting while it does. It takes {@code startup.demo.delay.priceCache}, spread over the
 * price lists it loads, and reports the warming as a {@link StartupTask} of that thread, one item to each price list.
 * {@link #awaitWarm()} waits for it, and reports the wait with {@link StartupWait} when there is one, which is what
 * tells whether warming the cache in parallel made the start any quicker.
 */
@CompileStatic
class PriceCache implements ApplicationContextAware, InitializingBean {

    static final String WARMING = 'Warming the price cache'

    private static final List<String> PRICE_LISTS = ['retail', 'wholesale', 'staff']

    ApplicationContext applicationContext

    private final CompletableFuture<Integer> warmed = new CompletableFuture<>()

    @Override
    void afterPropertiesSet() {
        Environment environment = applicationContext.environment
        long delayEach = environment.getProperty('startup.demo.delay.priceCache', Duration, Duration.ZERO).toMillis().intdiv(PRICE_LISTS.size())
        Thread warmer = new Thread({ warm(delayEach) } as Runnable, 'price-cache-warmer')
        warmer.daemon = true
        warmer.start()
    }

    private void warm(long delayEach) {
        try (StartupTask task = StartupTask.start(applicationContext, WARMING, PRICE_LISTS.size())) {
            try {
                for (String priceList in PRICE_LISTS) {
                    task.startItem(priceList)
                    Thread.sleep(delayEach)
                    task.endItem()
                }
                warmed.complete(PRICE_LISTS.size())
            }
            catch (Throwable failure) {
                task.failed(failure)
                warmed.completeExceptionally(failure)
            }
        }
    }

    /** Waits for the cache to be warm, and returns how many price lists it holds. */
    int awaitWarm() {
        if (warmed.done) {
            return warmed.join()
        }
        try (StartupWait wait = StartupWait.start(applicationContext, WARMING)) {
            return warmed.join()
        }
    }
}
