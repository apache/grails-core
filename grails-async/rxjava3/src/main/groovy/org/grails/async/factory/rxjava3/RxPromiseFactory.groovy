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

package org.grails.async.factory.rxjava3

import java.util.concurrent.TimeUnit

import groovy.transform.AutoFinal
import groovy.transform.CompileStatic

import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers

import grails.async.Promise
import grails.async.PromiseList
import grails.async.PromiseMap
import grails.async.decorator.PromiseDecorator
import grails.async.factory.AbstractPromiseFactory
import org.grails.async.factory.BoundPromise
import org.grails.async.factory.future.CompletableFuturePromise

/**
 * An RxJava {@link grails.async.PromiseFactory} implementation
 */
@AutoFinal
@CompileStatic
class RxPromiseFactory extends AbstractPromiseFactory {

    /**
     * The scheduler the tasks of the promises run on
     */
    final Scheduler scheduler

    /**
     * Creates a factory whose tasks run on {@link Schedulers#io()}, the scheduler RxJava provides for work that
     * may block.
     */
    RxPromiseFactory() {
        this(Schedulers.io())
    }

    /**
     * @param scheduler the scheduler the tasks of the promises run on. For {@code cancel(true)} to interrupt a
     * running task on a scheduler that wraps an executor, create the scheduler with
     * {@code Schedulers.from(executor, true)}: RxJava does not interrupt the tasks of
     * {@code Schedulers.from(executor)}, which run to their end
     * @since 9.0
     */
    RxPromiseFactory(Scheduler scheduler) {
        this.scheduler = scheduler
    }

    /**
     * @return a promise without a task, which has no value until {@code accept} gives it one
     */
    @Override
    <T> Promise<T> createPromise(Class<T> returnType) {
        new RxPromise<T>(this)
    }

    /**
     * @return a promise without a task, which has no value until {@code accept} gives it one
     */
    @Override
    Promise<Object> createPromise() {
        new RxPromise<Object>(this)
    }

    @Override
    <T> Promise<T> createPromise(Closure<T>[] closures) {
        if (closures.length == 1) {
            return createPromise(closures[0], null)
        }
        return (Promise<T>) createPromise(Arrays.asList(closures), null)
    }

    @Override
    protected <T> Promise<T> createPromiseInternal(Closure<T> closure) {
        new RxPromise<T>(this, closure, scheduler)
    }

    @Override
    <T> Promise<List<T>> createPromise(List<Closure<T>> closures, List<PromiseDecorator> decorators) {
        if (closures == null) {
            return new BoundPromise<List<T>>(Collections.<T>emptyList())
        }
        PromiseList<T> tasks = new PromiseList<>()
        for (Closure<T> task : closures) {
            tasks.add(createPromise(task, decorators))
        }
        tasks
    }

    @Override
    <K, V> Promise<Map<K, V>> createPromise(Map<K, V> map, List<PromiseDecorator> decorators) {
        PromiseMap<K, V> result = new PromiseMap<>()
        map.each { K key, V value ->
            if (value instanceof Closure) {
                result.put(key, createPromise((Closure<V>) value, decorators))
            }
            else if (value instanceof Promise) {
                result.put(key, (Promise<V>) value)
            }
            else {
                result.put(key, createBoundPromise(value))
            }
        }
        result
    }

    @Override
    <T> List<T> waitAll(List<Promise<T>> promises) {
        return promises.collect { Promise<T> p -> p.get() }
    }

    @Override
    <T> List<T> waitAll(List<Promise<T>> promises, long timeout, TimeUnit units) {
        long budget = units.toNanos(timeout)
        long start = System.nanoTime()
        promises.collect { Promise<T> p ->
            long elapsed = System.nanoTime() - start
            p.get(budget > elapsed ? budget - elapsed : 0L, TimeUnit.NANOSECONDS)
        }
    }

    @Override
    <T> Promise<T> onComplete(List<Promise<T>> promises, Closure<T> callable) {
        new RxPromise<T>(this, values(promises)).onComplete(callable)
    }

    @Override
    <T> Promise<List<T>> onError(List<Promise<T>> promises, Closure<?> callable) {
        new RxPromise(this, values(promises)).observeError(callable) as Promise<List<T>>
    }

    /**
     * Concatenates the results of the given promises into one list, in order, with a {@code null} value restored
     * from the sentinel it travels through the stream as. A promise this factory did not create contributes its
     * result through {@code get()}, so a bound promise that holds a failure fails the list, as it does with the
     * default and synchronous factories. What {@code get()} throws is caught here and signalled as the failure of
     * the list, without the {@link java.util.concurrent.ExecutionException} another factory wraps it in: RxJava
     * rethrows an error it considers fatal to the JVM, such as a {@link LinkageError}, on the thread that reads the
     * promise instead of signalling it, which would leave the list without a result for ever. Only a bound promise
     * is read on the subscribing thread, since it never blocks; any other is read on the scheduler, and fails the
     * list when the scheduler does not accept the read.
     */
    private <T> Single<List<T>> values(List<Promise<T>> promises) {
        List<Single<Object>> sources = promises.collect { Promise<T> p ->
            if (p instanceof RxPromise) {
                return ((RxPromise<T>) p).toSingle()
            }
            Single<Object> value = Single.defer {
                try {
                    return Single.just(RxPromise.wrap(p.get()))
                }
                catch (Throwable failure) {
                    return Single.<Object>error(CompletableFuturePromise.unwrap(failure))
                }
            }
            return p instanceof BoundPromise ? value : RxPromise.onScheduler(scheduler, value)
        }
        return Single.concat(sources).toList().map { List<Object> values ->
            values.collect { Object value -> (T) RxPromise.unwrap(value) } as List<T>
        }
    }
}
