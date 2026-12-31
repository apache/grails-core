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
import reactor.core.publisher.Flux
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
 * <p>Every event id has a sink the events are emitted to, and every subscriber receives them on the scheduler of
 * the bus, in the order they were emitted. A subscriber that is slower than the publishers keeps the events it has
 * not handled yet in a queue without a bound, so no event is dropped. A subscriber that throws stays subscribed.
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
        subscriptions.values().each { Collection<Subscription> group ->
            group.each { Subscription subscription -> subscription.cancel() }
        }
        subscriptions.clear()
        channels.clear()
    }

    @Override
    synchronized Subjects unsubscribeAll(CharSequence event) {
        // A subscription is in the registry before its Reactor subscription exists, so keep out of its construction
        return super.unsubscribeAll(event)
    }

    @Override
    protected Callable buildNotificationCallable(Event event, Collection<Subscription> eventSubscriptions, Closure reply) {
        return {
            channels.get(event.id)?.emit(new Notification(event, reply))
        }
    }

    @Override
    protected synchronized EventSubscriberSubscription buildSubscriberSubscription(CharSequence eventId, Subscriber subscriber) {
        String key = eventId.toString()
        return new ReactorEventSubscriberSubscription(key, subscriptions, subscriber, eventsFor(key))
    }

    @Override
    protected synchronized ClosureSubscription buildClosureSubscription(CharSequence eventId, Closure subscriber) {
        String key = eventId.toString()
        return new ReactorClosureSubscription(key, subscriptions, subscriber, eventsFor(key))
    }

    private static class Channel {
        final Sinks.Many<Notification> sink = Sinks.unsafe().many().multicast().directBestEffort()
        private final Queue<Notification> pending = new ConcurrentLinkedQueue<>()
        private final AtomicInteger publishers = new AtomicInteger()
        private volatile Thread emitter

        /**
         * Emits the signals of concurrent publishers one at a time, as the sink requires, without holding a lock
         * while the subscribers are called: a publisher that arrives while another emits leaves its signal for
         * that one. A subscriber called on the emitting thread that publishes again emits at once, so that
         * signal reaches the subscribers of that moment; the subscriber that published receives it once it
         * returns, since a subscriber is called with one event at a time.
         */
        void emit(Notification signal) {
            Thread current = Thread.currentThread()
            if (emitter.is(current)) {
                sink.tryEmitNext(signal)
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

    private Flux<Notification> eventsFor(String key) {
        if (!active) {
            throw new IllegalStateException('Event bus is closed')
        }
        Channel channel = channels.computeIfAbsent(key) { new Channel() }
        // Retry only the rejected scheduling operation, keeping this subscriber and its queue intact.
        Retry retry = Retry.backoff(Long.MAX_VALUE, Duration.ofMillis(10))
                .maxBackoff(Duration.ofSeconds(1))
                .filter { Throwable error -> error instanceof RejectedExecutionException && !scheduler.disposed }
                .doBeforeRetry { Retry.RetrySignal attempt ->
                    if (attempt.totalRetries() == 0L) {
                        log.warn('The scheduler rejected the delivery of an event [{}]; retrying until it is accepted', key)
                    }
                }
        channel.sink.asFlux().onBackpressureBuffer().concatMap { Notification signal ->
            Mono.just(signal).publishOn(scheduler).retryWhen(retry)
        }
    }

    private static Disposable deliver(Flux<Notification> events, CharSequence eventId, Subscription listener) {
        return events.subscribe({ Notification signal ->
            try {
                signal.deliverTo(listener)
            } catch (Throwable t) {
                log.error("Error occurred triggering event listener for event [$eventId]: ${t.message}", t)
            }
        } as Consumer<Notification>, { Throwable error ->
            log.error("Delivery stopped for event [$eventId]", error)
        } as Consumer<Throwable>)
    }

    private static class Notification {

        final Event event
        final Closure reply

        Notification(Event event, Closure reply) {
            this.event = event
            this.reply = reply
        }

        void deliverTo(Subscription listener) {
            listener.buildTrigger(event, reply).proceed()
        }
    }

    private static class ReactorClosureSubscription extends ClosureSubscription {

        final Disposable subscription

        ReactorClosureSubscription(CharSequence eventId, Map<CharSequence, Collection<Subscription>> subscriptions, Closure subscriber, Flux<Notification> events) {
            super(eventId, subscriptions, subscriber)
            this.subscription = deliver(events, eventId, this)
        }

        @Override
        Subscription cancel() {
            subscription.dispose()
            return super.cancel()
        }

        @Override
        boolean isCancelled() {
            return subscription.disposed
        }
    }

    private static class ReactorEventSubscriberSubscription extends EventSubscriberSubscription {

        final Disposable subscription

        ReactorEventSubscriberSubscription(CharSequence eventId, Map<CharSequence, Collection<Subscription>> subscriptions, Subscriber subscriber, Flux<Notification> events) {
            super(eventId, subscriptions, subscriber)
            this.subscription = deliver(events, eventId, this)
        }

        @Override
        Subscription cancel() {
            subscription.dispose()
            return super.cancel()
        }

        @Override
        boolean isCancelled() {
            return subscription.disposed
        }
    }
}
