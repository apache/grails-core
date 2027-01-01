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

package org.grails.async.factory.reactor

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

import groovy.transform.AutoFinal
import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import reactor.core.Disposable
import reactor.core.Disposables
import reactor.core.publisher.Mono
import reactor.core.scheduler.Scheduler

import grails.async.Promise
import org.grails.async.factory.future.CompletableFuturePromise

/**
 * Promise based on Project Reactor
 *
 * <p>The promise subscribes to its source when it is created, so a task starts at once and runs once however many
 * callbacks are chained to it.
 *
 * <p>A failure is reported as the default promise factory reports it: {@link #get()} throws an
 * {@link ExecutionException} whose cause is the failure, and {@link #onError(Closure)} gives the returned promise the
 * result of its callback.
 *
 * <p>Reactor does not allow {@code null} to travel through a stream, so a {@code null} value is carried through the
 * stream as {@link #NULL_VALUE} and turned back into {@code null} wherever a value leaves it: in {@link #get()} and in
 * the value an {@link #onComplete(Closure)} callback receives. A promise of {@code null} therefore behaves as it does
 * with every other promise factory.
 *
 * @since 9.0
 */
@AutoFinal
@CompileStatic
@PackageScope
class ReactorPromise<T> implements Promise<T> {

    /**
     * Stands in for {@code null} inside the Reactor stream, which cannot carry {@code null} itself.
     */
    static final Object NULL_VALUE = new Object()

    protected final ReactorPromiseFactory promiseFactory
    private volatile boolean started
    private final boolean withoutTask
    private final Disposable subscription
    protected final CompletableFuture<Object> future = new CompletableFuture<>()
    protected final Mono<Object> result

    ReactorPromise(ReactorPromiseFactory promiseFactory, Closure callable, Scheduler scheduler) {
        this.promiseFactory = promiseFactory
        this.withoutTask = false
        this.result = Mono.fromFuture(future, true)
        this.subscription = subscribe(Mono.fromCallable {
            started = true
            future.isCancelled() ? NULL_VALUE : outcome { callable.call() }
        }.subscribeOn(scheduler))
    }

    ReactorPromise(ReactorPromiseFactory promiseFactory, Mono<?> source) {
        this.promiseFactory = promiseFactory
        this.withoutTask = false
        this.subscription = subscribe(source)
        this.result = Mono.fromFuture(future, true)
    }

    /**
     * Creates a promise without a task, which has no value until {@link #accept(Object)} gives it one.
     */
    ReactorPromise(ReactorPromiseFactory promiseFactory) {
        this.promiseFactory = promiseFactory
        this.withoutTask = true
        this.subscription = Disposables.disposed()
        this.result = Mono.fromFuture(future, true)
    }

    private Disposable subscribe(Mono<?> source) {
        source.subscribe({ Object value ->
            value instanceof Failure ? fail(((Failure) value).cause) : future.complete(value)
        }, { Throwable failure -> fail(failure) })
    }

    /**
     * Fails this promise with the failure a task or a callback ended with. Code that waits for another future
     * throws the failure of that future inside a {@code CompletionException} or an {@link ExecutionException},
     * and the promise fails with the failure itself, as with the default and Groovy promise factories.
     */
    private boolean fail(Throwable failure) {
        return future.completeExceptionally(CompletableFuturePromise.unwrap(failure))
    }

    /**
     * Runs the code of the application and returns what it produced, a failure as a {@link Failure}. Reactor
     * rethrows an error it considers fatal to the JVM, such as a {@link LinkageError}, on the thread that runs
     * the operator instead of signalling it, which would leave the promise without a result for ever.
     */
    private static Object outcome(Closure<?> code) {
        try {
            return wrap(code.call())
        }
        catch (Throwable failure) {
            return new Failure(failure)
        }
    }

    private static final class Failure {

        final Throwable cause

        Failure(Throwable cause) {
            this.cause = cause
        }
    }

    /**
     * @return the result of this promise, which replays the value once it is known, rather than its source, which
     * would run a task again for every subscriber. The value is as it travels through the stream, so {@code null}
     * is {@link #NULL_VALUE}. A subscriber that cancels leaves the promise running.
     */
    Mono<Object> toMono() {
        return result
    }

    /**
     * Gives this promise the value when it has no result yet. A promise created without a task takes its one value
     * this way, so giving it another fails, as with the Groovy promise factory. A task that is still running
     * finishes without its result being used, and a task that has finished keeps its result.
     */
    @Override
    Promise<T> accept(T value) {
        if (!future.complete(wrap(value)) && withoutTask) {
            throw new IllegalStateException('The promise already has a value')
        }
        return this
    }

    @Override
    Promise<T> onComplete(Closure<T> callable) {
        Closure<T> decoratedCallable = promiseFactory.applyDecorators(callable, null)
        return new ReactorPromise<T>(promiseFactory, result.map { Object value ->
            outcome { decoratedCallable.call(unwrap(value)) }
        })
    }

    /**
     * Calls the given closure with the failure of this promise, and gives the returned promise what the closure
     * returns, so the closure recovers from the failure, as with the default promise factory. A closure that
     * throws fails the returned promise with what it threw.
     */
    @Override
    Promise<T> onError(Closure<T> callable) {
        Closure<T> decoratedCallable = promiseFactory.applyDecorators(callable, null)
        return new ReactorPromise<T>(promiseFactory, result.onErrorResume { Throwable failure ->
            Mono.just(outcome { decoratedCallable.call(failure) })
        })
    }

    /**
     * Calls the given closure with the failure of this promise and leaves the returned promise failed, which is
     * what the error callback of a list of promises does with the default promise factory. A closure that throws
     * fails the returned promise with what it threw.
     */
    Promise<T> observeError(Closure<?> callable) {
        Closure<?> decoratedCallable = promiseFactory.applyDecorators(callable, null)
        return new ReactorPromise<T>(promiseFactory, result.onErrorResume { Throwable failure ->
            try {
                decoratedCallable.call(failure)
            }
            catch (Throwable callbackFailure) {
                return Mono.<Object>just(new Failure(callbackFailure))
            }
            return Mono.<Object>error(failure)
        })
    }

    @Override
    Promise<T> then(Closure<T> callable) {
        return onComplete(callable)
    }

    Promise<T> leftShift(Closure<T> callable) {
        return then(callable)
    }

    @Override
    synchronized boolean cancel(boolean mayInterruptIfRunning) {
        if (future.isDone() || !future.cancel(false)) {
            return false
        }
        if (mayInterruptIfRunning || !started) {
            subscription.dispose()
        }
        return true
    }

    @Override
    boolean isCancelled() {
        return future.isCancelled()
    }

    @Override
    boolean isDone() {
        return future.isDone()
    }

    @Override
    T get() throws InterruptedException, ExecutionException {
        return (T) unwrap(future.get())
    }

    @Override
    T get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
        return (T) unwrap(future.get(timeout, unit))
    }

    /**
     * @return the value as it travels through the stream: {@link #NULL_VALUE} for {@code null}, the value itself otherwise
     */
    static Object wrap(Object value) {
        return value == null ? NULL_VALUE : value
    }

    /**
     * @return the value as the promise hands it out: {@code null} for {@link #NULL_VALUE}, the value itself otherwise
     */
    static Object unwrap(Object value) {
        return value === NULL_VALUE ? null : value
    }
}
