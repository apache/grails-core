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

import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.AutoFinal
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.CompletableEmitter
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.functions.Action
import io.reactivex.rxjava3.functions.Consumer
import io.reactivex.rxjava3.schedulers.Schedulers
import io.reactivex.rxjava3.subjects.PublishSubject

import grails.events.Event
import grails.events.subscriber.Subjects
import grails.events.subscriber.Subscriber
import grails.events.subscriber.Subscription
import org.grails.events.bus.AbstractEventBus
import org.grails.events.registry.ClosureSubscription
import org.grails.events.registry.EventSubscriberSubscription

/**
 * An EventBus implementation that uses RxJava
 *
 * <p>Every event id has a queue of its own. The events of an id are delivered one at a time, in the order they were
 * published, on the scheduler of the bus, and each is given to the subscribers of the id one after another, in the
 * order they subscribed, as the default event bus calls them. An event waits in the queue of its id, which has no
 * bound, while a subscriber is busy, so no event is dropped, and the events of other ids are delivered meanwhile.
 * A subscriber that throws stays subscribed, and the subscribers after it still receive the event.
 *
 * <p>An id takes a worker of the scheduler for each event and gives it back once the event is delivered, so an id
 * that has nothing to deliver holds none. When the scheduler does not accept the delivery of an event, the bus
 * tries again until it does, and the events after it wait.
 */
@Slf4j
@AutoFinal
@CompileStatic
class RxEventBus extends AbstractEventBus implements Closeable {

    private final Map<String, Channel> channels = new ConcurrentHashMap<>()
    private volatile boolean active = true

    /**
     * The scheduler the subscribers are called on
     */
    final Scheduler scheduler

    /**
     * @param scheduler the scheduler the subscribers are called on, by default {@link Schedulers#io()}, the scheduler
     * RxJava provides for work that may block
     */
    RxEventBus(Scheduler scheduler = Schedulers.io()) {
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
        channel.delivery = channel.sink.concatMapCompletable { Notification signal ->
            // Detached once it ends: the operator keeps the delivery it made last, and with it the event, its data
            // and its reply, until the next event of the id
            deliverOnScheduler(signal)
                    .retryWhen { Flowable<Throwable> failures -> retries(key, failures) }
                    .onTerminateDetach()
        }.subscribe({ } as Action, { Throwable error ->
            log.error("Delivery stopped for event [$key]", error)
        } as Consumer<Throwable>)
        return channel
    }

    /**
     * Delivers the signal on the scheduler, with a task of its own, so that no worker is held between events, and
     * completes once the subscribers have returned. RxJava reports a task its scheduler rejects to
     * {@code RxJavaPlugins} and signals nothing, which would leave the events of the id waiting for ever, so the
     * rejection is signalled here.
     */
    private Completable deliverOnScheduler(Notification signal) {
        return Completable.create { CompletableEmitter emitter ->
            AtomicBoolean ran = new AtomicBoolean()
            Disposable task = scheduler.scheduleDirect {
                ran.set(true)
                if (!emitter.disposed) {
                    deliver(signal)
                }
                emitter.onComplete()
            }
            emitter.setDisposable(task)
            if (task.disposed && !ran.get()) {
                emitter.tryOnError(new RejectedExecutionException('The scheduler did not accept the delivery'))
            }
        }
    }

    /**
     * Tries a rejected delivery again, after 10 milliseconds at first and up to a second later on, until the
     * scheduler accepts it or the bus is closed. Any other failure ends the delivery of the id.
     */
    private Flowable<Long> retries(String key, Flowable<Throwable> failures) {
        AtomicInteger attempts = new AtomicInteger()
        return failures.flatMap { Throwable failure ->
            if (!(failure instanceof RejectedExecutionException)) {
                return Flowable.<Long>error(failure)
            }
            int attempt = attempts.getAndIncrement()
            if (attempt == 0) {
                log.warn('The scheduler rejected the delivery of an event [{}]; retrying until it is accepted', key)
            }
            return Flowable.timer(Math.min(1000L, 10L << Math.min(attempt, 7)), TimeUnit.MILLISECONDS)
        }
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
        final PublishSubject<Notification> sink = PublishSubject.create()
        private final Queue<Notification> pending = new ConcurrentLinkedQueue<>()
        private final AtomicInteger publishers = new AtomicInteger()
        private volatile Thread emitter
        Disposable delivery

        /**
         * Emits the signals of concurrent publishers one at a time, as the subject requires, without holding a
         * lock while the subscribers are called: a publisher that arrives while another emits leaves its signal
         * for that one. A subscriber called on the emitting thread that publishes again has that event delivered
         * at once, before the event it is handling reaches the subscribers after it, as the synchronous bus does.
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
                        sink.onNext(next)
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

    private static class Notification extends EventWithReply {

        final Collection<Subscription> subscribers

        Notification(Event event, Closure reply, Collection<Subscription> subscribers) {
            super(event, reply)
            this.subscribers = subscribers
        }
    }
}
