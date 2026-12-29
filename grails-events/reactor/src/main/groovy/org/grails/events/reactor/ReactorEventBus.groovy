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

import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer

import groovy.transform.AutoFinal
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers

import grails.events.Event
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
class ReactorEventBus extends AbstractEventBus {

    protected final Map<String, Sinks.Many<Object>> sinks = new ConcurrentHashMap<String, Sinks.Many<Object>>()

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
    protected Callable buildNotificationCallable(Event event, Collection<Subscription> eventSubscriptions, Closure reply) {
        return {
            Sinks.Many<Object> sink = sinkFor(event.id)
            Object signal = reply != null ? new EventWithReply(event, reply) : event
            // the sink does not serialize its callers, and Reactive Streams forbids concurrent signals
            synchronized (sink) {
                sink.tryEmitNext(signal)
            }
        }
    }

    @Override
    protected EventSubscriberSubscription buildSubscriberSubscription(CharSequence eventId, Subscriber subscriber) {
        return new ReactorEventSubscriberSubscription(eventId, subscriptions, subscriber, eventsFor(eventId))
    }

    @Override
    protected ClosureSubscription buildClosureSubscription(CharSequence eventId, Closure subscriber) {
        return new ReactorClosureSubscription(eventId, subscriptions, subscriber, eventsFor(eventId))
    }

    private Sinks.Many<Object> sinkFor(CharSequence eventId) {
        return sinks.computeIfAbsent(eventId.toString()) { String key ->
            Sinks.unsafe().many().multicast().<Object>directBestEffort()
        }
    }

    /**
     * @return the events with the given id, as one subscriber receives them: buffered without a bound, so the sink
     * never finds the subscriber without demand, and delivered on the scheduler of the bus
     */
    private Flux<Object> eventsFor(CharSequence eventId) {
        return sinkFor(eventId).asFlux().onBackpressureBuffer().publishOn(scheduler)
    }

    private static Disposable deliver(Flux<Object> events, CharSequence eventId, Consumer<Object> listener) {
        return events.subscribe({ Object signal ->
            try {
                listener.accept(signal)
            } catch (Throwable t) {
                log.error("Error occurred triggering event listener for event [$eventId]: ${t.message}", t)
            }
        } as Consumer<Object>)
    }

    private static class EventWithReply {

        final Event event
        final Closure reply

        EventWithReply(Event event, Closure reply) {
            this.event = event
            this.reply = reply
        }
    }

    private static class ReactorClosureSubscription extends ClosureSubscription {

        final Disposable subscription

        ReactorClosureSubscription(CharSequence eventId, Map<CharSequence, Collection<Subscription>> subscriptions, Closure subscriber, Flux<Object> events) {
            super(eventId, subscriptions, subscriber)
            this.subscription = deliver(events, eventId) { Object signal ->
                if (signal instanceof EventWithReply) {
                    EventWithReply eventWithReply = (EventWithReply) signal
                    buildTrigger(eventWithReply.event, eventWithReply.reply).proceed()
                }
                else {
                    buildTrigger((Event) signal).proceed()
                }
            }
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

        ReactorEventSubscriberSubscription(CharSequence eventId, Map<CharSequence, Collection<Subscription>> subscriptions, Subscriber subscriber, Flux<Object> events) {
            super(eventId, subscriptions, subscriber)
            this.subscription = deliver(events, eventId) { Object signal ->
                Event event = signal instanceof EventWithReply ? ((EventWithReply) signal).event : (Event) signal
                buildTrigger(event).proceed()
            }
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
