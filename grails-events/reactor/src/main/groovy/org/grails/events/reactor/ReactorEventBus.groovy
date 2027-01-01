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

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

import groovy.transform.AutoFinal
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import reactor.core.Disposable
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import reactor.util.retry.Retry

import grails.events.Event
import grails.events.subscriber.Subjects
import grails.events.subscriber.Subscriber
import grails.events.subscriber.Subscription
import org.grails.events.bus.AbstractEventBus
import org.grails.events.registry.ClosureSubscription
import org.grails.events.registry.EventSubscriberSubscription

/**
 * An EventBus implementation that uses Project Reactor
 *
 * <p>Every event id has a queue of its own. The events of an id are delivered one at a time, in the order they were
 * published, on the scheduler of the bus, and each is given to the subscribers of the id one after another, in the
 * order they subscribed, as the default event bus calls them. An event waits in the queue of its id, which has no
 * bound, while a subscriber is busy, so no event is dropped, and the events of other ids are delivered meanwhile.
 * A subscriber that throws stays subscribed, and the subscribers after it still receive the event.
 *
 * @since 9.0
 */
@Slf4j
@AutoFinal
@CompileStatic
class ReactorEventBus extends AbstractEventBus implements Closeable {

    private final Map<String, Channel> channels = new ConcurrentHashMap<>()
    private volatile boolean active = true

    /**
     * The scheduler the subscribers are called on
     */
    final Scheduler scheduler

    /**
     * Creates a bus whose subscribers are called on {@link Schedulers#boundedElastic()}, the scheduler Reactor
     * provides for work that may block.
     */
    ReactorEventBus() {
        this(Schedulers.boundedElastic())
    }

    /**
     * @param scheduler the scheduler the subscribers are called on
     */
    ReactorEventBus(Scheduler scheduler) {
        this.scheduler = scheduler
    }

    @Override
    boolean isActive() {
        active
    }

    @Override
    synchronized void close() {
        active = false
        channels.values().each { Channel channel -> channel.delivery.dispose() }
        subscriptions.values().each { Collection<Subscription> group ->
            group.each { Subscription subscription -> subscription.cancel() }
        }
        subscriptions.clear()
        channels.clear()
    }

    @Override
    synchronized Subjects unsubscribeAll(CharSequence event) {
        // The registry creates the group of an event on demand, and not atomically: a registration that runs at the
        // same time could add its subscription to a group that this call then replaces
        return super.unsubscribeAll(event)
    }

    @Override
    protected Callable buildNotificationCallable(Event event, Collection<Subscription> eventSubscriptions, Closure reply) {
        return {
            channels.get(event.id)?.emit(new Notification(event, reply, eventSubscriptions))
        }
    }

    @Override
    protected synchronized EventSubscriberSubscription buildSubscriberSubscription(CharSequence eventId, Subscriber subscriber) {
        return new EventSubscriberSubscription(open(eventId), subscriptions, subscriber)
    }

    @Override
    protected synchronized ClosureSubscription buildClosureSubscription(CharSequence eventId, Closure subscriber) {
        return new ClosureSubscription(open(eventId), subscriptions, subscriber)
    }

    /**
     * Makes sure the event has a channel before a subscription to it is registered.
     *
     * @return the id as a String, which the registry and the channels are keyed by, so that an interpolated id and a
     * plain one name the same event
     */
    private String open(CharSequence eventId) {
        if (!active) {
            throw new IllegalStateException('Event bus is closed')
        }
        String key = eventId.toString()
        channels.computeIfAbsent(key) { String id -> channelOf(id) }
        return key
    }

    private Channel channelOf(String key) {
        Channel channel = new Channel()
        // Retry only the rejected scheduling operation, keeping the queue of the event intact.
        Retry retry = Retry.backoff(Long.MAX_VALUE, Duration.ofMillis(10))
                .maxBackoff(Duration.ofSeconds(1))
                .filter { Throwable error -> error instanceof RejectedExecutionException && !scheduler.disposed }
                .doBeforeRetry { Retry.RetrySignal attempt ->
                    if (attempt.totalRetries() == 0L) {
                        log.warn('The scheduler rejected the delivery of an event [{}]; retrying until it is accepted', key)
                    }
                }
        channel.delivery = channel.sink.asFlux().onBackpressureBuffer().concatMap { Notification signal ->
            // Detached once it ends: the operator keeps the delivery it made last, and with it the event, its data
            // and its reply, until the next event of the id
            Mono.just(signal).publishOn(scheduler).retryWhen(retry).onTerminateDetach()
        }.subscribe({ Notification signal ->
            deliver(signal)
        } as Consumer<Notification>, { Throwable error ->
            log.error("Delivery stopped for event [$key]", error)
        } as Consumer<Throwable>)
        return channel
    }

    /**
     * Calls the subscribers of the event one after another, in the order they subscribed. They are read when the
     * event is delivered, as the default event bus reads them, so one that subscribed while the event waited
     * receives it and one that was cancelled does not. One that throws does not keep the event from the others.
     */
    private static void deliver(Notification signal) {
        for (Subscription subscriber : signal.subscribers) {
            try {
                subscriber.buildTrigger(signal.event, signal.reply).proceed()
            } catch (Throwable t) {
                log.error("Error occurred triggering event listener for event [$signal.event.id]: ${t.message}", t)
            }
        }
    }

    private static class Channel {
        final Sinks.Many<Notification> sink = Sinks.unsafe().many().multicast().directBestEffort()
        private final Queue<Notification> pending = new ConcurrentLinkedQueue<>()
        private final AtomicInteger publishers = new AtomicInteger()
        private volatile Thread emitter
        Disposable delivery

        /**
         * Emits the signals of concurrent publishers one at a time, as the sink requires, without holding a lock
         * while the subscribers are called: a publisher that arrives while another emits leaves its signal for
         * that one. A subscriber called on the emitting thread that publishes again has that event delivered at
         * once, before the event it is handling reaches the subscribers after it, as the synchronous bus does.
         */
        void emit(Notification signal) {
            Thread current = Thread.currentThread()
            if (emitter.is(current)) {
                deliver(signal)
                return
            }
            pending.add(signal)
            if (publishers.getAndIncrement() != 0) {
                return
            }
            int handled = 1
            try {
                while (handled != 0) {
                    emitter = current
                    Notification next
                    while ((next = pending.poll()) != null) {
                        sink.tryEmitNext(next)
                    }
                    emitter = null
                    handled = publishers.addAndGet(-handled)
                }
            }
            catch (Throwable failure) {
                // Leave the channel usable: the next publisher emits what is still pending
                emitter = null
                publishers.set(0)
                throw failure
            }
        }
    }

    private static class Notification {

        final Event event
        final Closure reply
        final Collection<Subscription> subscribers

        Notification(Event event, Closure reply, Collection<Subscription> subscribers) {
            this.event = event
            this.reply = reply
            this.subscribers = subscribers
        }
    }
}
