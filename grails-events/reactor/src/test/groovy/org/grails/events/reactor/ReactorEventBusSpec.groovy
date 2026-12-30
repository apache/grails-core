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
package org.grails.events.reactor

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

import reactor.core.scheduler.Schedulers
import spock.lang.Specification

import grails.events.Event
import grails.events.bus.EventBus
import grails.events.bus.EventBusBuilder
import grails.events.subscriber.EventSubscriber
import grails.events.subscriber.Subscriber
import grails.events.subscriber.Subscription
import org.grails.events.bus.spring.EventBusFactoryBean

class ReactorEventBusSpec extends Specification {

    void 'Test reactor event bus with single arg'() {

        given: 'a reactor event bus'
            def eventBus = new ReactorEventBus(Schedulers.immediate())

        when: 'we subscribe to an event'
            def result = null
            eventBus.on('test') { result = "foo $it" }

        and: 'we notify the event'
            eventBus.notify('test', 'bar')

        then: 'the result is correct'
            result == 'foo bar'
    }

    void 'Test reactor event bus with multiple args'() {

        given: 'a reactor event bus'
            def eventBus = new ReactorEventBus(Schedulers.immediate())

        when: 'we subscribe to an event'
            def result = null
            eventBus.on('test') { result = "foo $it" }

        and: 'we notify the event'
            eventBus.notify('test', 'bar', 'baz')

        then: 'the result is correct'
            result == 'foo [bar, baz]'
    }

    void 'Test reactor event bus with a multiple args listener'() {

        given: 'a reactor event bus'
            def eventBus = new ReactorEventBus(Schedulers.immediate())

        when: 'we subscribe to an event'
            def result = null
            eventBus.on('test') { String one, String two -> result = "foo $one $two" }

        and: 'we notify the event'
            eventBus.notify('test', 'bar', 'baz')

        then: 'the result is correct'
            result == 'foo bar baz'
    }

    void 'Test reactor event bus send and receive'() {

        given: 'a reactor event bus'
            def eventBus = new ReactorEventBus(Schedulers.immediate())

        when: 'we subscribe to an event'
            eventBus.on('test') { String data -> "foo $data" }

        and: 'we send and receive'
            def result = null
            eventBus.sendAndReceive('test', 'bar') { result = it }

        then: 'the result is correct'
            result == 'foo bar'
    }

    void 'Test reactor event bus error handling'() {

        given: 'a reactor event bus'
            def eventBus = new ReactorEventBus(Schedulers.immediate())

        when: 'we subscribe to an event with a closure that throws an exception'
            eventBus.on('test') { String data -> throw new RuntimeException('bad') }

        and: 'we send and receive'
            def result = null
            eventBus.sendAndReceive('test', 'bar') { result = it }

        then: 'the result is correct'
            result instanceof Throwable
            result.message == 'bad'
    }

    void 'the event bus builder discovers the reactor event bus'() {
        when:
            EventBus eventBus = new EventBusBuilder().build()

        then: 'the bus calls its subscribers on the scheduler Reactor provides for work that may block'
            eventBus instanceof ReactorEventBus
            ((ReactorEventBus) eventBus).scheduler.is(Schedulers.boundedElastic())
    }

    void 'events are delivered in publication order off the publishing thread'() {
        given: 'a bus with the default scheduler'
            def eventBus = new ReactorEventBus()
            def delivered = new LinkedBlockingQueue<List>()
            eventBus.on('test') { Integer value -> delivered.add([value, Thread.currentThread()]) }

        when:
            (1..20).each { eventBus.notify('test', it) }
            List<List> received = (1..20).collect { delivered.poll(30, TimeUnit.SECONDS) }

        then:
            received*.getAt(0) == (1..20).toList()
            received.every { !it[1].is(Thread.currentThread()) }
    }

    void 'a failing subscriber does not stop later deliveries, to it or to the others'() {
        given: 'a bus with a subscriber that fails on the first event and one that never fails'
            def eventBus = new ReactorEventBus()
            def failing = new LinkedBlockingQueue<String>()
            def working = new LinkedBlockingQueue<String>()
            eventBus.on('test') { String data ->
                if (data == 'first') {
                    throw new IllegalStateException('bad')
                }
                failing.add(data)
            }
            eventBus.on('test') { String data -> working.add(data) }

        when: 'two events are published'
            eventBus.notify('test', 'first')
            eventBus.notify('test', 'second')

        then: 'the working subscriber receives both, in order, and the failing one the second'
            working.poll(30, TimeUnit.SECONDS) == 'first'
            working.poll(30, TimeUnit.SECONDS) == 'second'
            failing.poll(30, TimeUnit.SECONDS) == 'second'
    }

    void 'a subscriber receives the data of the event, and an event subscriber the event'() {
        given:
            def eventBus = new ReactorEventBus(Schedulers.immediate())
            Object data = null
            Event received = null

        when:
            eventBus.subscribe('test', { data = it } as Subscriber)
            eventBus.subscribe('test', { Event event -> received = event } as EventSubscriber)
            eventBus.notify('test', 'bar')

        then:
            data == 'bar'
            received.id == 'test'
            received.data == 'bar'
    }

    void 'a cancelled subscription receives no more events'() {
        given: 'two subscriptions to one event'
            def eventBus = new ReactorEventBus(Schedulers.immediate())
            List<String> first = []
            List<String> second = []
            Subscription subscription = eventBus.on('test') { String data -> first << data }
            eventBus.on('test') { String data -> second << data }

        when: 'one is cancelled between two events'
            eventBus.notify('test', 'one')
            boolean cancelledBefore = subscription.cancelled
            subscription.cancel()
            eventBus.notify('test', 'two')

        then: 'only the other receives the second event'
            !cancelledBefore
            subscription.cancelled
            first == ['one']
            second == ['one', 'two']
    }

    void 'unsubscribeAll cancels every subscription to the event'() {
        given:
            def eventBus = new ReactorEventBus(Schedulers.immediate())
            List<String> received = []
            Subscription subscription = eventBus.on('test') { String data -> received << data }

        when:
            eventBus.unsubscribeAll('test')
            eventBus.notify('test', 'one')

        then:
            subscription.cancelled
            received.empty
    }

    void 'an event published before anything subscribed is not replayed'() {
        given:
            def eventBus = new ReactorEventBus(Schedulers.immediate())
            List<String> received = []

        when:
            eventBus.notify('test', 'early')
            eventBus.on('test') { String data -> received << data }
            eventBus.notify('test', 'late')

        then:
            received == ['late']
    }

    void 'no event is lost when several threads publish at once to a slow subscriber'() {
        given: 'a subscriber that is slower than the publishers'
            int publishers = 8
            int eventsEach = 500
            def eventBus = new ReactorEventBus()
            def remaining = new CountDownLatch(publishers * eventsEach)
            Map<Integer, List<Integer>> received = [:].withDefault { [] }
            eventBus.on('test') { Integer publisher, Integer sequence ->
                if (sequence % 100 == 0) {
                    Thread.sleep(1)
                }
                received[publisher] << sequence
                remaining.countDown()
            }

        when: 'every publisher sends its events, all starting together'
            def start = new CountDownLatch(1)
            List<Thread> threads = (0..<publishers).collect { int publisher ->
                Thread.start {
                    start.await()
                    (0..<eventsEach).each { int sequence -> eventBus.notify('test', publisher, sequence) }
                }
            }
            start.countDown()
            threads*.join()

        then: 'every event arrives, and those of one publisher in the order it sent them'
            remaining.await(60, TimeUnit.SECONDS)
            (0..<publishers).every { received[it] == (0..<eventsEach).toList() }
    }

    void 'nested publication reaches both subscribers in order across interpolated and plain ids'() {
        given:
            def bus = new ReactorEventBus(Schedulers.immediate())
            String id = 'test'
            def first = []
            def second = []
            def subscription = bus.on("${id}") { value ->
                first << value
                if (value == 1) {
                    bus.notify(id, 2)
                }
            }

        when:
            bus.notify(id, 0)
            bus.on(id) { second << it }
            bus.notify(id, 1)
            bus.unsubscribeAll(id)

        then:
            first == [0, 1, 2]
            second == [1, 2]
            subscription.cancelled
    }

    void 'functional subscribers reply once on success and failure and keep listening'() {
        given:
            def bus = new ReactorEventBus(Schedulers.immediate())
            def replies = []
            def failure = new IllegalArgumentException()
            bus.subscribe('test', { String value ->
                if (value == 'bad') {
                    throw failure
                }
                value.toUpperCase()
            } as Subscriber)

        when:
            bus.sendAndReceive('test', 'bad') { Throwable error -> replies << error }
            bus.sendAndReceive('test', 'ok') { replies << it }

        then:
            replies == [failure, 'OK']
    }

    void 'a failing reply is called only once and does not disconnect the event subscriber'() {
        given:
            def bus = new ReactorEventBus(Schedulers.immediate())
            def replies = []
            bus.subscribe('test', { Event event -> event.data } as EventSubscriber)

        when:
            bus.sendAndReceive('test', 'one') {
                replies << it
                throw new IllegalStateException()
            }
            bus.sendAndReceive('test', 'two') { replies << it }

        then:
            replies == ['one', 'two']
    }

    void 'a full scheduler retries the rejected event and keeps the subscription'() {
        given:
            def scheduler = Schedulers.newBoundedElastic(1, 1, 'saturated')
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            scheduler.schedule { started.countDown(); release.await() }
            assert started.await(10, TimeUnit.SECONDS)
            scheduler.schedule { }
            def bus = new ReactorEventBus(scheduler)
            def received = new LinkedBlockingQueue()
            def subscription = bus.on('test') { received.add(it) }

        when:
            bus.notify('test', 1)
            release.countDown()
            bus.notify('test', 2)

        then:
            received.poll(10, TimeUnit.SECONDS) == 1
            received.poll(10, TimeUnit.SECONDS) == 2
            !subscription.cancelled

        cleanup:
            release.countDown()
            bus?.close()
            scheduler.dispose()
    }

    void 'Spring destroys the bus and cancels both kinds of subscriber'() {
        given:
            def factory = new EventBusFactoryBean()
            factory.afterPropertiesSet()
            def bus = factory.object
            def first = bus.on('test') { }
            def second = bus.subscribe('test', { } as Subscriber)

        when:
            factory.destroy()

        then:
            !bus.active
            first.cancelled
            second.cancelled
    }

    void 'close cancels queued delivery and leaves the supplied scheduler usable'() {
        given:
            def scheduler = Schedulers.newSingle('queued')
            def release = new CountDownLatch(1)
            scheduler.schedule { release.await() }
            def bus = new ReactorEventBus(scheduler)
            def received = []
            bus.on('test') { received << it }
            def drained = new CountDownLatch(1)

        when:
            bus.notify('test', 1)
            bus.close()
            release.countDown()
            scheduler.schedule { drained.countDown() }

        then:
            drained.await(10, TimeUnit.SECONDS)
            received.empty

        cleanup:
            release.countDown()
            scheduler.dispose()
    }
}
