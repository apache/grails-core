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
package org.grails.events.rxjava3

import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import io.reactivex.rxjava3.schedulers.Schedulers
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import grails.events.Event
import grails.events.bus.EventBus
import grails.events.bus.EventBusBuilder
import grails.events.subscriber.EventSubscriber
import grails.events.subscriber.MethodSubscriber
import grails.events.subscriber.Subscriber
import grails.events.subscriber.Subscription
import org.grails.async.factory.rxjava3.RxPromiseFactory
import org.grails.events.bus.ExecutorEventBus
import org.grails.events.bus.SynchronousEventBus
import org.grails.events.bus.spring.EventBusFactoryBean

class RxEventBusSpec extends Specification {

    void cleanup() {
        RxJavaPlugins.setErrorHandler(null)
    }

    void 'Test rx event bus with single arg'() {

        given: 'an rx event bus'
            def eventBus = new RxEventBus(Schedulers.trampoline())

        when: 'we subscribe to an event'
            def result = null
            eventBus.on('test') { result = "foo $it" }

        and: 'we notify the event'
            eventBus.notify('test', 'bar')

        then: 'the result is correct'
            result == 'foo bar'
    }

    void 'Test rx event bus with multiple args'() {

        given: 'an rx event bus'
            def eventBus = new RxEventBus(Schedulers.trampoline())

        when: 'we subscribe to an event'
            def result = null
            eventBus.on('test') { result = "foo $it" }

        and: 'we notify the event'
            eventBus.notify('test', 'bar', 'baz')

        then: 'the result is correct'
            result == 'foo [bar, baz]'
    }

    void 'Test rx event bus with a multiple args listener'() {

        given: 'an rx event bus'
            def eventBus = new RxEventBus(Schedulers.trampoline())

        when: 'we subscribe to an event'
            def result = null
            eventBus.on('test') { String one, String two -> result = "foo $one $two" }

        and: 'we notify the event'
            eventBus.notify('test', 'bar', 'baz')

        then: 'the result is correct'
            result == 'foo bar baz'
    }

    void 'Test rx event bus send and receive'() {

        given: 'an rx event bus'
            def eventBus = new RxEventBus(Schedulers.trampoline())

        when: 'we subscribe to an event'
            eventBus.on('test') { String data -> "foo $data" }

        and: 'we send and receive'
            def result = null
            eventBus.sendAndReceive('test', 'bar') { result = it }

        then: 'the result is correct'
            result == 'foo bar'
    }

    void 'Test rx event bus error handling'() {

        given: 'an rx event bus'
            def eventBus = new RxEventBus(Schedulers.trampoline())

        when: 'we subscribe to an event with a closure that throws an exception'
            eventBus.on('test') { String data -> throw new RuntimeException('bad') }

        and: 'we send and receive'
            def result = null
            eventBus.sendAndReceive('test', 'bar') { result = it }

        then: 'the result is correct'
            result instanceof Throwable
            result.message == 'bad'
    }

    void 'the event bus builder discovers the rx event bus'() {
        when:
            EventBus eventBus = new EventBusBuilder().build()

        then: 'the bus calls its subscribers on the scheduler RxJava provides for work that may block'
            eventBus instanceof RxEventBus
            ((RxEventBus) eventBus).scheduler.is(Schedulers.io())
    }

    void 'events are delivered in publication order off the publishing thread'() {
        given: 'a bus with the default scheduler'
            def eventBus = new RxEventBus()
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
            def eventBus = new RxEventBus()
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
            def eventBus = new RxEventBus(Schedulers.trampoline())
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
            def eventBus = new RxEventBus(Schedulers.trampoline())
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
            def eventBus = new RxEventBus(Schedulers.trampoline())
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
            def eventBus = new RxEventBus(Schedulers.trampoline())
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
            def eventBus = new RxEventBus()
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

    void 'interpolated and plain ids name the same event'() {
        given:
            def bus = new RxEventBus(Schedulers.trampoline())
            String id = 'test'
            def first = []
            def second = []
            def subscription = bus.on("${id}") { first << it }

        when:
            bus.notify(id, 0)
            bus.on(id) { second << it }
            bus.notify("${id}", 1)
            bus.unsubscribeAll(id)

        then:
            first == [0, 1]
            second == [1]
            subscription.cancelled
    }

    void 'a subscriber of the #type that publishes again on the publishing thread delivers at once'() {
        given:
            def first = []
            def second = []
            bus.on('test') { value ->
                first << value
                if (value == 1) {
                    bus.notify('test', 2)
                }
            }
            bus.on('test') { second << it }

        when:
            bus.notify('test', 1)

        then:
            first == [1, 2]
            second == [2, 1]

        where:
            type              | bus
            'synchronous bus' | new SynchronousEventBus()
            'Rx bus'          | new RxEventBus(Schedulers.trampoline())
    }

    void 'a request published from a subscriber does not reach a subscriber registered after it'() {
        given:
            def bus = new RxEventBus(Schedulers.trampoline())
            def replies = []
            def replacement = []
            bus.on('test') { value ->
                if (value == 1) {
                    bus.sendAndReceive('test', 2) { replies << it }
                    bus.unsubscribeAll('test')
                    bus.on('test') { replacement << it; 'replacement' }
                }
                "original $value"
            }

        when:
            bus.sendAndReceive('test', 1) { replies << it }
            bus.notify('test', 3)

        then:
            !replies.contains('replacement')
            replacement == [3]
    }

    void 'only closure subscribers of the #type reply to a request'() {
        given:
            def replies = []
            def called = []
            def listeners = new TypedListeners()
            bus.subscribe('test', { called << 'subscriber'; 'subscriber' } as Subscriber)
            bus.subscribe('test', { Event event -> called << 'event'; 'event' } as EventSubscriber)
            bus.subscribe('test', new MethodSubscriber(listeners, TypedListeners.getMethod('onInteger', Integer)))
            bus.subscribe('test', new MethodSubscriber(listeners, TypedListeners.getMethod('onThrowable', Throwable)))
            bus.on('test') { "closure $it" }

        when:
            bus.sendAndReceive('test', 42) { replies << it }

        then:
            replies == ['closure 42']
            called == ['subscriber', 'event']
            listeners.called == ['integer']

        where:
            type              | bus
            'synchronous bus' | new SynchronousEventBus()
            'Rx bus'          | new RxEventBus(Schedulers.trampoline())
    }

    void 'a functional subscriber that throws keeps listening'() {
        given:
            def bus = new RxEventBus(Schedulers.trampoline())
            def received = []
            bus.subscribe('test', { String value ->
                if (value == 'bad') {
                    throw new IllegalArgumentException()
                }
                received << value
            } as Subscriber)

        when:
            bus.notify('test', 'bad')
            bus.notify('test', 'ok')

        then:
            received == ['ok']
    }

    void 'a failing reply is called only once and does not disconnect the subscriber'() {
        given:
            def bus = new RxEventBus(Schedulers.trampoline())
            def replies = []
            bus.on('test') { it }

        when:
            bus.sendAndReceive('test', 'one') { String value ->
                replies << value
                throw new IllegalStateException()
            }
            bus.sendAndReceive('test', 'two') { replies << it }

        then:
            replies == ['one', 'two']
    }

    void 'subscribers called on the publishing thread can publish to the event of each other at once'() {
        given: 'two events whose subscribers publish to the other event while both are being delivered'
            def bus = new RxEventBus(Schedulers.trampoline())
            def both = new CyclicBarrier(2)
            def received = new LinkedBlockingQueue<String>()
            ['one': 'two', 'two': 'one'].each { String id, String other ->
                bus.on(id) { String value ->
                    if (value == 'root') {
                        both.await(30, TimeUnit.SECONDS)
                        bus.notify(other, "from $id".toString())
                    }
                    else {
                        received.add(value)
                    }
                }
            }

        when:
            List<Thread> threads = ['one', 'two'].collect { String id -> Thread.start { bus.notify(id, 'root') } }
            List<String> followUps = [received.poll(30, TimeUnit.SECONDS), received.poll(30, TimeUnit.SECONDS)]
            threads*.join(30000)

        then:
            followUps.toSet() == ['from one', 'from two'].toSet()
            threads.every { !it.alive }

        cleanup:
            threads*.interrupt()
    }

    void 'subscribing while every subscription of the event is cancelled fails neither side'() {
        given:
            def bus = new RxEventBus(Schedulers.trampoline())
            def failures = new ConcurrentLinkedQueue<Throwable>()
            int rounds = 5000
            def start = new CountDownLatch(1)
            Closure<Thread> repeat = { Closure action ->
                Thread.start {
                    start.await()
                    try {
                        rounds.times { action() }
                    }
                    catch (Throwable failure) {
                        failures.add(failure)
                    }
                }
            }

        when:
            List<Thread> threads = [
                    repeat { bus.on('test') { it } },
                    repeat { bus.subscribe('test', { it } as Subscriber) },
                    repeat { bus.unsubscribeAll('test') }
            ]
            start.countDown()
            threads*.join(60000)
            def received = []
            bus.unsubscribeAll('test')
            bus.on('test') { received << it }
            bus.notify('test', 1)

        then:
            failures.empty
            received == [1]
    }

    void 'a full scheduler retries the rejected event and keeps the subscription'() {
        given: 'a scheduler with one thread, which is busy, and room for one waiting task, which is taken'
            def reported = new ConcurrentLinkedQueue<Throwable>()
            RxJavaPlugins.setErrorHandler { Throwable error -> reported.add(error) }
            def executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1))
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            executor.execute { started.countDown(); release.await() }
            assert started.await(30, TimeUnit.SECONDS)
            executor.execute { }
            def bus = new RxEventBus(Schedulers.from(executor))
            def received = new LinkedBlockingQueue()
            def subscription = bus.on('test') { received.add(it) }

        when:
            bus.notify('test', 1)
            release.countDown()
            bus.notify('test', 2)

        then:
            received.poll(30, TimeUnit.SECONDS) == 1
            received.poll(30, TimeUnit.SECONDS) == 2
            !subscription.cancelled

        and: 'the scheduler did reject the first delivery'
            reported.any { it instanceof RejectedExecutionException || it.cause instanceof RejectedExecutionException }

        cleanup:
            release.countDown()
            bus?.close()
            executor?.shutdownNow()
    }

    void 'an event the scheduler rejected goes to the subscriber that replaced a cancelled one, and later events follow it'() {
        given: 'a full scheduler, and a subscriber whose event it rejects'
            RxJavaPlugins.setErrorHandler { }
            def executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1))
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            executor.execute { started.countDown(); release.await() }
            assert started.await(30, TimeUnit.SECONDS)
            executor.execute { }
            def bus = new RxEventBus(Schedulers.from(executor))
            def first = new LinkedBlockingQueue()
            def second = new LinkedBlockingQueue()
            def cancelled = bus.on('test') { first.add(it) }
            bus.notify('test', 1)

        when: 'the subscriber is cancelled and another takes its place before the scheduler has room'
            cancelled.cancel()
            bus.on('test') { second.add(it) }
            release.countDown()
            bus.notify('test', 2)

        then: 'the new subscriber receives the event that waited, and the one after it'
            second.poll(30, TimeUnit.SECONDS) == 1
            second.poll(30, TimeUnit.SECONDS) == 2
            first.empty

        cleanup:
            release.countDown()
            bus?.close()
            executor?.shutdownNow()
    }

    void 'closing the bus ends the retries of a rejected delivery'() {
        given: 'a full scheduler, and an event whose delivery it keeps rejecting'
            def reported = new ConcurrentLinkedQueue<Throwable>()
            RxJavaPlugins.setErrorHandler { Throwable error -> reported.add(error) }
            def executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1))
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            executor.execute { started.countDown(); release.await() }
            assert started.await(30, TimeUnit.SECONDS)
            executor.execute { }
            def bus = new RxEventBus(Schedulers.from(executor))
            def received = new LinkedBlockingQueue()
            bus.on('test') { received.add(it) }
            bus.notify('test', 1)
            new PollingConditions(timeout: 30).eventually { assert reported.size() >= 3 }

        when: 'the bus is closed, and the scheduler then has room'
            bus.close()
            int attempts = reported.size()
            release.countDown()

        then: 'the delivery is not tried again, and the event is not delivered'
            received.poll(1500, TimeUnit.MILLISECONDS) == null
            reported.size() == attempts

        cleanup:
            release.countDown()
            executor?.shutdownNow()
    }

    void 'an id whose events are delivered holds no worker of the scheduler'() {
        given:
            def scheduler = new CountingScheduler()
            def bus = new RxEventBus(scheduler)

        when: 'ten ids are subscribed to, published to and cancelled, one after another'
            (1..10).each { int i ->
                String id = "id$i".toString()
                def delivered = new CountDownLatch(1)
                def subscription = bus.on(id) { delivered.countDown() }
                bus.notify(id, i)
                assert delivered.await(30, TimeUnit.SECONDS)
                subscription.cancel()
            }

        then:
            scheduler.created.get() > 0
            new PollingConditions(timeout: 30).eventually { assert scheduler.live.get() == 0 }

        cleanup:
            bus?.close()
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

    void 'a closed bus is inactive, takes no subscriber and ignores what is published'() {
        given:
            def bus = new RxEventBus(Schedulers.trampoline())
            def received = []
            def subscription = bus.on('test') { received << it }
            boolean activeBefore = bus.active

        when:
            bus.close()
            bus.close()
            bus.notify('test', 1)
            bus.unsubscribeAll('test')

        then:
            activeBefore
            !bus.active
            subscription.cancelled
            received.empty

        when:
            bus.on('test') { }

        then:
            thrown(IllegalStateException)
    }

    void 'close cancels queued delivery and leaves the supplied scheduler usable'() {
        given:
            def executor = Executors.newSingleThreadExecutor()
            def scheduler = Schedulers.from(executor)
            def release = new CountDownLatch(1)
            scheduler.scheduleDirect { release.await() }
            def bus = new RxEventBus(scheduler)
            def received = []
            bus.on('test') { received << it }
            def drained = new CountDownLatch(1)

        when:
            bus.notify('test', 1)
            bus.close()
            release.countDown()
            scheduler.scheduleDirect { drained.countDown() }

        then:
            drained.await(30, TimeUnit.SECONDS)
            received.empty

        cleanup:
            release.countDown()
            executor.shutdownNow()
    }

    void 'a subscriber added after unsubscribeAll does not bring back the cancelled ones'() {
        given: 'subscribers registered with an interpolated and a plain id'
            def bus = new RxEventBus(Schedulers.trampoline())
            String id = 'test'
            def cancelled = []
            def current = []
            bus.on("${id}") { cancelled << it }
            bus.on(id) { cancelled << it }

        when: 'all of them are cancelled and another one subscribes'
            bus.unsubscribeAll("${id}")
            bus.on(id) { current << it }
            bus.notify(id, 1)

        then: 'only the new one receives the event'
            cancelled.empty
            current == [1]
    }

    void 'a subscription made while the bus closes is cancelled or refused'() {
        given:
            def unexpected = new ConcurrentLinkedQueue<Throwable>()
            def live = new ConcurrentLinkedQueue<Subscription>()
            def delivered = new ConcurrentLinkedQueue()

        when: 'subscribers of both kinds are added while the bus is closed, on many buses'
            200.times {
                def bus = new RxEventBus(Schedulers.trampoline())
                def start = new CountDownLatch(1)
                def made = new ConcurrentLinkedQueue<Subscription>()
                Closure<Thread> subscribing = { Closure<Subscription> subscribe ->
                    Thread.start {
                        start.await()
                        try {
                            20.times { made.add(subscribe()) }
                        }
                        catch (IllegalStateException refused) {
                            if (refused.message != 'Event bus is closed') {
                                unexpected.add(refused)
                            }
                        }
                        catch (Throwable failure) {
                            unexpected.add(failure)
                        }
                    }
                }
                List<Thread> threads = [
                        subscribing { bus.on('test') { delivered.add(it) } },
                        subscribing { bus.subscribe('test', { delivered.add(it) } as Subscriber) },
                        Thread.start { start.await(); bus.close() }
                ]
                start.countDown()
                threads*.join(30000)
                bus.notify('test', 1)
                live.addAll(made.findAll { !it.cancelled })
            }

        then: 'no subscription outlives its bus, and none receives an event'
            unexpected.empty
            live.empty
            delivered.empty
    }

    void 'events wait for a scheduler that promise tasks fill and are delivered once it has room'() {
        given: 'a scheduler with one thread and room for one waiting task, shared by a promise factory and a bus'
            RxJavaPlugins.setErrorHandler { }
            def executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1))
            def scheduler = Schedulers.from(executor)
            def promises = new RxPromiseFactory(scheduler)
            def bus = new RxEventBus(scheduler)
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            def received = new LinkedBlockingQueue()
            def subscription = bus.on('test') { received.add(it) }

        and: 'a task that holds the thread and a task that waits for it'
            def running = promises.createPromise { started.countDown(); release.await(60, TimeUnit.SECONDS); 'running' }
            assert started.await(30, TimeUnit.SECONDS)
            def waiting = promises.createPromise { 'waiting' }

        when: 'an event is published before the thread is free, and one after'
            bus.notify('test', 1)
            release.countDown()
            bus.notify('test', 2)

        then: 'both tasks resolve, and both events arrive in order'
            running.get(30, TimeUnit.SECONDS) == 'running'
            waiting.get(30, TimeUnit.SECONDS) == 'waiting'
            received.poll(30, TimeUnit.SECONDS) == 1
            received.poll(30, TimeUnit.SECONDS) == 2
            !subscription.cancelled

        cleanup:
            release.countDown()
            bus?.close()
            executor?.shutdownNow()
    }

    void 'the subscribers of an event are called one after another, in the order they subscribed'() {
        given: 'three subscribers on the default scheduler'
            def bus = new RxEventBus()
            def calls = new LinkedBlockingQueue<String>()
            ['first', 'second', 'third'].each { String name ->
                bus.on('test') { calls.add("$name $it".toString()) }
            }

        when: 'events are published faster than they are delivered'
            (1..200).each { bus.notify('test', it) }
            List<String> order = (1..600).collect { calls.poll(30, TimeUnit.SECONDS) }

        then: 'every event reaches the subscribers in turn before the next event does'
            order == (1..200).collectMany { ["first $it".toString(), "second $it".toString(), "third $it".toString()] }

        cleanup:
            bus.close()
    }

    void 'closure subscribers reply to a request in the order they subscribed'() {
        given:
            def bus = new RxEventBus()
            def replies = new LinkedBlockingQueue<String>()
            ['first', 'second', 'third'].each { String name ->
                bus.on('test') { "$name $it".toString() }
            }

        when:
            (1..50).each { bus.sendAndReceive('test', it) { replies.add(it) } }
            List<String> received = (1..150).collect { replies.poll(30, TimeUnit.SECONDS) }

        then:
            received == (1..50).collectMany { ["first $it".toString(), "second $it".toString(), "third $it".toString()] }

        cleanup:
            bus.close()
    }

    void 'a subscriber that has not returned holds back the subscribers after it and the next event of the id'() {
        given: 'a subscriber that waits while it handles the first event, registered before another one'
            def bus = new RxEventBus()
            def release = new CountDownLatch(1)
            def entered = new CountDownLatch(1)
            def calls = new LinkedBlockingQueue<String>()
            bus.on('test') { value ->
                if (value == 1) {
                    entered.countDown()
                    release.await(60, TimeUnit.SECONDS)
                }
                calls.add("first $value".toString())
            }
            bus.on('test') { calls.add("second $it".toString()) }

        when: 'two events are published, and the first subscriber is let go once it has the first'
            bus.notify('test', 1)
            bus.notify('test', 2)
            boolean busy = entered.await(30, TimeUnit.SECONDS)
            release.countDown()
            List<String> order = (1..4).collect { calls.poll(30, TimeUnit.SECONDS) }

        then: 'nothing was delivered past it while it was busy'
            busy
            order == ['first 1', 'second 1', 'first 2', 'second 2']

        cleanup:
            release.countDown()
            bus.close()
    }

    void 'a subscriber that has not returned does not hold back the events of other ids'() {
        given:
            def bus = new RxEventBus()
            def release = new CountDownLatch(1)
            def entered = new CountDownLatch(1)
            def received = new LinkedBlockingQueue<String>()
            bus.on('slow') {
                entered.countDown()
                release.await(60, TimeUnit.SECONDS)
                received.add('slow')
            }
            bus.on('other') { received.add('other') }

        when: 'an event of another id is published while the subscriber is busy'
            bus.notify('slow', 1)
            boolean busy = entered.await(30, TimeUnit.SECONDS)
            bus.notify('other', 1)

        then: 'it is delivered'
            busy
            received.poll(30, TimeUnit.SECONDS) == 'other'

        when:
            release.countDown()

        then:
            received.poll(30, TimeUnit.SECONDS) == 'slow'

        cleanup:
            release.countDown()
            bus.close()
    }

    void 'an event that waits on the #type goes to the subscribers the event has when it is delivered'() {
        given: 'a bus whose only thread is busy, and two subscribers'
            def executor = Executors.newSingleThreadExecutor()
            def release = new CountDownLatch(1)
            executor.submit { release.await(60, TimeUnit.SECONDS) }
            def bus = busOn(executor)
            def stayed = new LinkedBlockingQueue()
            def cancelled = new ConcurrentLinkedQueue()
            def added = new LinkedBlockingQueue()
            bus.on('test') { stayed.add(it) }
            Subscription subscription = bus.on('test') { cancelled.add(it) }

        when: 'an event is published, then one subscription is cancelled and another subscriber is added'
            bus.notify('test', 1)
            subscription.cancel()
            bus.on('test') { added.add(it) }
            release.countDown()

        then: 'it reaches the subscriber that stayed and the one that was added, not the one that was cancelled'
            stayed.poll(30, TimeUnit.SECONDS) == 1
            added.poll(30, TimeUnit.SECONDS) == 1
            cancelled.empty

        cleanup:
            release.countDown()
            executor.shutdownNow()

        where:
            type          | busOn
            'default bus' | { ExecutorService pool -> new ExecutorEventBus(pool) }
            'Rx bus'      | { ExecutorService pool -> new RxEventBus(Schedulers.from(pool)) }
    }

    void 'cancelling a subscription of the #type lets a call that is running finish'() {
        given: 'a subscriber that waits, and records how its wait ended'
            ExecutorService executor = Executors.newSingleThreadExecutor()
            EventBus bus = busOn(executor)
            def entered = new CountDownLatch(1)
            def release = new CountDownLatch(1)
            def ended = new LinkedBlockingQueue<String>()
            Subscription subscription = bus.on('test') {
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
            bus.notify('test', 1)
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
            if (bus instanceof Closeable) {
                ((Closeable) bus).close()
            }
            executor.shutdownNow()

        where:
            type                                         | busOn
            'RxJava bus'                                 | { ExecutorService pool -> new RxEventBus() }
            'RxJava bus on an executor'                  | { ExecutorService pool -> new RxEventBus(Schedulers.from(pool)) }
            'RxJava bus on an executor it may interrupt' | { ExecutorService pool -> new RxEventBus(Schedulers.from(pool, true)) }
            'default bus on an executor'                 | { ExecutorService pool -> new ExecutorEventBus(pool) }
    }

    void 'the scheduler RxJava provides calls the subscribers on platform threads'() {
        given:
            def bus = new RxEventBus()
            def virtual = new LinkedBlockingQueue<Boolean>()
            bus.on('test') { virtual.add(Thread.currentThread().virtual) }

        when:
            bus.notify('test', 1)

        then:
            virtual.poll(30, TimeUnit.SECONDS) == false

        cleanup:
            bus.close()
    }

    void 'the #type holds nothing of an event it has delivered, #state'() {
        given: 'a bus with a subscriber to an event and one that replies to a request'
            def executor = Executors.newSingleThreadExecutor()
            EventBus bus = busOn(executor)
            def delivered = new LinkedBlockingQueue<String>()
            List<Subscription> subscriptions = [
                    bus.on('event') { delivered.add('event') },
                    bus.on('request') { delivered.add('request'); 'reply' }
            ]

        when: 'both are delivered, and nothing but the bus can still reach what they carried'
            Map<String, WeakReference<Object>> carried = publishUnreferenced(bus)
            Set<String> received = [delivered.poll(30, TimeUnit.SECONDS), delivered.poll(30, TimeUnit.SECONDS)] as Set
            afterwards.call(bus, subscriptions, delivered)

        then: 'the bus holds neither the data of either nor the reply, as the default bus does not'
            received == ['event', 'request'] as Set
            stillReachable(carried) == []

        cleanup:
            if (bus instanceof Closeable) {
                ((Closeable) bus).close()
            }
            executor.shutdownNow()

        where:
            [type, busOn, state, afterwards] << deliveredEvents()
    }

    /**
     * Every bus with everything that can follow a delivery. A bus that is closed is a row of its own kind, since
     * the default bus cannot be closed. The Groovy bus has the same rows in its own spec: the event bus builder
     * refuses a classpath with two buses on it, so that module cannot be a dependency of these tests.
     */
    private static List<List> deliveredEvents() {
        Map<String, Closure<EventBus>> buses = [
                'RxJava bus'                       : { ExecutorService pool -> new RxEventBus() },
                'RxJava bus on the calling thread' : { ExecutorService pool -> new RxEventBus(Schedulers.trampoline()) },
                'RxJava bus on an executor'        : { ExecutorService pool -> new RxEventBus(Schedulers.from(pool)) },
                'default bus'                      : { ExecutorService pool -> new ExecutorEventBus() },
                'default bus on an executor'       : { ExecutorService pool -> new ExecutorEventBus(pool) }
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
        buses.each { String type, Closure<EventBus> busOn ->
            states.each { String state, Closure afterwards ->
                if (state != 'once it is closed' || !type.startsWith('default')) {
                    rows << [type, busOn, state, afterwards]
                }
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

    /**
     * A scheduler on the IO scheduler that counts the workers it has handed out and not got back.
     */
    private static class CountingScheduler extends Scheduler {

        final AtomicInteger created = new AtomicInteger()
        final AtomicInteger live = new AtomicInteger()

        @Override
        Scheduler.Worker createWorker() {
            Scheduler.Worker worker = Schedulers.io().createWorker()
            AtomicBoolean returned = new AtomicBoolean()
            created.incrementAndGet()
            live.incrementAndGet()
            return new Scheduler.Worker() {

                @Override
                Disposable schedule(Runnable run, long delay, TimeUnit unit) {
                    worker.schedule(run, delay, unit)
                }

                @Override
                void dispose() {
                    if (returned.compareAndSet(false, true)) {
                        live.decrementAndGet()
                    }
                    worker.dispose()
                }

                @Override
                boolean isDisposed() {
                    worker.isDisposed()
                }
            }
        }
    }

    static class TypedListeners {

        final List<String> called = []

        String onInteger(Integer value) {
            called << 'integer'
            'integer'
        }

        String onThrowable(Throwable failure) {
            called << 'throwable'
            'throwable'
        }
    }
}
