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
package org.grails.events.groovy

import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

import grails.events.bus.EventBus
import grails.events.bus.EventBusBuilder
import grails.events.subscriber.Subscription
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

class ActorEventBusSpec extends Specification {

    private final PollingConditions conditions = new PollingConditions(timeout: 5, delay: 0.2)
    private final List<ActorEventBus> buses = []

    void cleanup() {
        buses*.close()
    }

    private ActorEventBus bus(ActorEventBus eventBus = new ActorEventBus()) {
        buses << eventBus
        return eventBus
    }

    void 'the event bus builder discovers the actor event bus'() {
        when:
        EventBus eventBus = new EventBusBuilder().build()

        then:
        eventBus instanceof ActorEventBus

        cleanup:
        ((ActorEventBus) eventBus).close()
    }

    void 'Test actor event bus with single arg'() {
        given: 'an actor event bus'
        def eventBus = bus()

        when: 'we subscribe to an event'
        def result = null
        eventBus.on('test') { result = "foo $it" }

        and: 'we notify the event'
        eventBus.notify('test', 'bar')

        then: 'the result is correct'
        conditions.eventually {
            assert result == 'foo bar'
        }
    }

    void 'Test actor event bus with multiple args'() {
        given: 'an actor event bus'
        def eventBus = bus()

        when: 'we subscribe to an event'
        def result = null
        eventBus.on('test') { result = "foo $it" }

        and: 'we notify the event'
        eventBus.notify('test', 'bar', 'baz')

        then: 'the result is correct'
        conditions.eventually {
            assert result == 'foo [bar, baz]'
        }
    }

    void 'Test actor event bus with multiple args listener'() {
        given: 'an actor event bus'
        def eventBus = bus()

        when: 'we subscribe to an event with a multiple args listener'
        def result = null
        eventBus.on('test') { String one, String two -> result = "foo $one $two" }

        and: 'we notify the event'
        eventBus.notify('test', 'bar', 'baz')

        then: 'the result is correct'
        conditions.eventually {
            assert result == 'foo bar baz'
        }
    }

    void 'Test actor event bus send and receive'() {
        given: 'an actor event bus'
        def eventBus = bus()

        when: 'we subscribe to an event'
        eventBus.on('test') { String data -> "foo $data" }

        and: 'we send and receive the event'
        def result = null
        eventBus.sendAndReceive('test', 'bar') { result = it }

        then: 'the result is correct'
        conditions.eventually {
            assert result == 'foo bar'
        }
    }

    void 'Test actor event bus error handling'() {
        given: 'an actor event bus'
        def eventBus = bus()

        when: 'we subscribe to an event'
        eventBus.on('test') { String data ->
            throw new RuntimeException('bad')
        }

        and: 'we send and receive the event'
        def result = null
        eventBus.sendAndReceive('test', 'bar') { result = it }

        then: 'the result is a throwable'
        conditions.eventually {
            assert result instanceof Throwable
            assert result.message == 'bad'
        }
    }

    void 'a failing subscriber does not stop later deliveries'() {
        given: 'a bus with a failing subscriber and a working one'
        def eventBus = bus()
        def delivered = new LinkedBlockingQueue<String>()
        eventBus.on('test') { String data -> throw new IllegalStateException('bad') }
        eventBus.on('test') { String data -> delivered.add(data) }

        when: 'two events are published'
        eventBus.notify('test', 'first')
        eventBus.notify('test', 'second')

        then: 'the working subscriber receives both, in order'
        delivered.poll(5, TimeUnit.SECONDS) == 'first'
        delivered.poll(5, TimeUnit.SECONDS) == 'second'
        eventBus.active
    }

    void 'events are delivered in publication order off the publishing thread'() {
        given:
        def eventBus = bus()
        def delivered = new LinkedBlockingQueue<Object>()
        eventBus.on('test') { Integer value -> delivered.add([value, Thread.currentThread()]) }

        when:
        (1..20).each { eventBus.notify('test', it) }
        def received = (1..20).collect { delivered.poll(5, TimeUnit.SECONDS) }

        then:
        received*.get(0) == (1..20).toList()
        received.every { it[1] != Thread.currentThread() }
    }

    void 'a supplied executor runs the actor'() {
        given:
        ExecutorService executor = Executors.newSingleThreadExecutor { Runnable task -> new Thread(task, 'event-bus-actor') }
        def eventBus = bus(new ActorEventBus(executor))
        def delivered = new LinkedBlockingQueue<String>()
        eventBus.on('test') { delivered.add(Thread.currentThread().name) }

        when:
        eventBus.notify('test', 'bar')

        then:
        delivered.poll(5, TimeUnit.SECONDS) == 'event-bus-actor'

        cleanup:
        eventBus.close()
        executor.shutdownNow()
    }

    void 'closing the bus stops the actor'() {
        given:
        def eventBus = new ActorEventBus()
        eventBus.on('test') { }

        expect:
        eventBus.active

        when:
        eventBus.close()
        eventBus.close()

        then:
        !eventBus.active

        when: 'an event is published to the closed bus'
        eventBus.notify('test', 'bar')

        then:
        thrown(IllegalStateException)
    }

    void 'the subscribers of an event are called one after another, in the order they subscribed'() {
        given: 'three subscribers'
        def eventBus = bus()
        def calls = new LinkedBlockingQueue<String>()
        ['first', 'second', 'third'].each { String name ->
            eventBus.on('test') { calls.add("$name $it".toString()) }
        }

        when: 'events are published faster than they are delivered'
        (1..200).each { eventBus.notify('test', it) }
        List<String> order = (1..600).collect { calls.poll(30, TimeUnit.SECONDS) }

        then: 'every event reaches the subscribers in turn before the next event does'
        order == (1..200).collectMany { ["first $it".toString(), "second $it".toString(), "third $it".toString()] }
    }

    void 'cancelling a subscription of the #type lets a call that is running finish'() {
        given: 'a subscriber that waits, and records how its wait ended'
        ExecutorService executor = Executors.newSingleThreadExecutor()
        ActorEventBus eventBus = busOn(executor)
        def entered = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def ended = new LinkedBlockingQueue<String>()
        Subscription subscription = eventBus.on('test') {
            entered.countDown()
            try {
                release.await(60, TimeUnit.SECONDS)
                ended.add('finished')
            }
            catch (InterruptedException ignored) {
                ended.add('interrupted')
            }
        }

        when: 'the subscription is cancelled while the subscriber handles an event'
        eventBus.notify('test', 1)
        boolean busy = entered.await(30, TimeUnit.SECONDS)
        subscription.cancel()
        String atOnce = ended.poll(1, TimeUnit.SECONDS)
        release.countDown()

        then: 'the call is not interrupted, and ends when the subscriber returns'
        busy
        subscription.cancelled
        atOnce == null
        ended.poll(30, TimeUnit.SECONDS) == 'finished'

        cleanup:
        release.countDown()
        eventBus.close()
        executor.shutdownNow()

        where:
        type                               | busOn
        'actor bus'                        | { ExecutorService pool -> new ActorEventBus() }
        'actor bus on a supplied executor' | { ExecutorService pool -> new ActorEventBus(pool) }
    }

    void 'an event that waits on the #type goes to the subscribers the event has when it is delivered'() {
        given: 'a subscriber that is busy with a first event'
        ExecutorService executor = Executors.newSingleThreadExecutor()
        ActorEventBus eventBus = busOn(executor)
        def entered = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def received = new LinkedBlockingQueue<String>()
        Subscription busySubscription = eventBus.on('test') { String data ->
            if (data == 'first') {
                entered.countDown()
                release.await(60, TimeUnit.SECONDS)
            }
            received.add("busy subscriber: $data".toString())
        }

        when: 'a second event is published, then the subscription is cancelled and another subscriber is added'
        eventBus.notify('test', 'first')
        boolean busy = entered.await(30, TimeUnit.SECONDS)
        eventBus.notify('test', 'second')
        busySubscription.cancel()
        eventBus.on('test') { String data -> received.add("added subscriber: $data".toString()) }
        release.countDown()

        then: 'the second event reaches the subscriber that was added, not the one that was cancelled'
        busy
        received.poll(30, TimeUnit.SECONDS) == 'busy subscriber: first'
        received.poll(30, TimeUnit.SECONDS) == 'added subscriber: second'
        received.poll(1, TimeUnit.SECONDS) == null

        cleanup:
        release.countDown()
        eventBus.close()
        executor.shutdownNow()

        where:
        type                               | busOn
        'actor bus'                        | { ExecutorService pool -> new ActorEventBus() }
        'actor bus on a supplied executor' | { ExecutorService pool -> new ActorEventBus(pool) }
    }

    /**
     * The actor bus delivers the events of all ids one at a time, where the RxJava 3 and Reactor buses deliver
     * the events of each id one at a time, and those of another id meanwhile.
     */
    void 'a subscriber of the #type that has not returned holds back the events of every id'() {
        given: 'a subscriber to one id that is busy, and a subscriber to another id'
        ExecutorService executor = Executors.newSingleThreadExecutor()
        ActorEventBus eventBus = busOn(executor)
        def entered = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def received = new LinkedBlockingQueue<String>()
        eventBus.on('slow') {
            entered.countDown()
            release.await(60, TimeUnit.SECONDS)
            received.add('slow')
        }
        eventBus.on('other') { received.add('other') }

        when: 'an event of the other id is published while the subscriber is busy'
        eventBus.notify('slow', 1)
        boolean busy = entered.await(30, TimeUnit.SECONDS)
        eventBus.notify('other', 1)
        String meanwhile = received.poll(1, TimeUnit.SECONDS)
        release.countDown()

        then: 'it is delivered once the subscriber has returned'
        busy
        meanwhile == null
        received.poll(30, TimeUnit.SECONDS) == 'slow'
        received.poll(30, TimeUnit.SECONDS) == 'other'

        cleanup:
        release.countDown()
        eventBus.close()
        executor.shutdownNow()

        where:
        type                               | busOn
        'actor bus'                        | { ExecutorService pool -> new ActorEventBus() }
        'actor bus on a supplied executor' | { ExecutorService pool -> new ActorEventBus(pool) }
    }

    void 'the #type holds nothing of an event it has delivered, #state'() {
        given: 'a bus with a subscriber to an event and one that replies to a request'
        ExecutorService executor = Executors.newSingleThreadExecutor()
        ActorEventBus eventBus = busOn(executor)
        def delivered = new LinkedBlockingQueue<String>()
        List<Subscription> subscriptions = [
                eventBus.on('event') { delivered.add('event') },
                eventBus.on('request') { delivered.add('request'); 'reply' }
        ]

        when: 'both are delivered, and nothing but the bus can still reach what they carried'
        Map<String, WeakReference<Object>> carried = publishUnreferenced(eventBus)
        Set<String> received = [delivered.poll(30, TimeUnit.SECONDS), delivered.poll(30, TimeUnit.SECONDS)] as Set
        afterwards.call(eventBus, subscriptions, delivered)

        then: 'the bus holds neither the data of either nor the reply'
        received == ['event', 'request'] as Set
        stillReachable(carried) == []

        cleanup:
        eventBus.close()
        executor.shutdownNow()

        where:
        [type, busOn, state, afterwards] << deliveredEvents()
    }

    /**
     * The bus, on its own executor and on a supplied one, with everything that can follow a delivery. The RxJava 3
     * and Reactor buses have the same rows in their specs.
     */
    private static List<List> deliveredEvents() {
        Map<String, Closure<ActorEventBus>> buses = [
                'actor bus'                       : { ExecutorService pool -> new ActorEventBus() },
                'actor bus on a supplied executor': { ExecutorService pool -> new ActorEventBus(pool) }
        ]
        Map<String, Closure> states = [
                'while the subscribers stay subscribed'     : { EventBus bus, List<Subscription> subscriptions, LinkedBlockingQueue<String> delivered -> },
                'once the subscribers are cancelled'        : { EventBus bus, List<Subscription> subscriptions, LinkedBlockingQueue<String> delivered ->
                    subscriptions*.cancel()
                },
                'once the ids have no subscriber'           : { EventBus bus, List<Subscription> subscriptions, LinkedBlockingQueue<String> delivered ->
                    bus.unsubscribeAll('event')
                    bus.unsubscribeAll('request')
                },
                'once each id has delivered another event'  : { EventBus bus, List<Subscription> subscriptions, LinkedBlockingQueue<String> delivered ->
                    bus.notify('event', 'next')
                    bus.notify('request', 'next')
                    assert delivered.poll(30, TimeUnit.SECONDS) && delivered.poll(30, TimeUnit.SECONDS)
                },
                'once another id has delivered an event'    : { EventBus bus, List<Subscription> subscriptions, LinkedBlockingQueue<String> delivered ->
                    bus.on('other') { delivered.add('other') }
                    bus.notify('other', 'next')
                    assert delivered.poll(30, TimeUnit.SECONDS) == 'other'
                },
                'once it is closed'                         : { EventBus bus, List<Subscription> subscriptions, LinkedBlockingQueue<String> delivered ->
                    ((Closeable) bus).close()
                }
        ]
        List<List> rows = []
        buses.each { String type, Closure<ActorEventBus> busOn ->
            states.each { String state, Closure afterwards ->
                rows << [type, busOn, state, afterwards]
            }
        }
        return rows
    }

    /**
     * Publishes an event and a request whose data and whose reply nothing but the bus can reach once this returns.
     */
    private static Map<String, WeakReference<Object>> publishUnreferenced(EventBus bus) {
        Object data = new Object()
        Object question = new Object()
        Closure reply = { Object answer -> }
        bus.notify('event', data)
        bus.sendAndReceive('request', question, reply)
        return [
                'the data of the event'   : new WeakReference<Object>(data),
                'the data of the request' : new WeakReference<Object>(question),
                'the reply of the request': new WeakReference<Object>(reply)
        ]
    }

    /**
     * @return the names of the references that a garbage collection still finds, after up to 30 seconds of them
     */
    private static List<String> stillReachable(Map<String, WeakReference<Object>> references) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (references.values().any { WeakReference<Object> reference -> reference.get() != null } && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(50)
        }
        return references.findAll { String name, WeakReference<Object> reference -> reference.get() != null }.keySet().toList()
    }
}
