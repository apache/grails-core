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

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import grails.async.Promise
import grails.async.PromiseList
import grails.async.Promises
import org.grails.async.factory.SynchronousPromise
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import io.reactivex.rxjava3.schedulers.Schedulers
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

class RxPromiseListSpec extends Specification {

    void cleanup() {
        RxJavaPlugins.setErrorHandler(null)
    }

    void 'Test promise list handling'() {

        when: 'a list of promises is created'
            def list = new PromiseList()
            list << { 1 }
            list << { 2 }
            list << { 3 }
            def result = null
            list.onComplete { result = it }

        then: 'then the result from onComplete is correct'
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert result == [1,2,3]
            }
    }

    void 'Test promise list handling with some async operations and some values'() {

        when: 'a list of promises is created'
            def list = new PromiseList()
            list << { 1 }
            list <<  2
            list << { 3 }
            def result = null
            list.onComplete { result = it }

        then: 'then the result from onComplete is correct'
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert result == [1,2,3]
            }
    }

    void 'Test promise list with then chaining'() {

        when: 'a promise list is used with then chaining'
            def list = new PromiseList()
            list << { 1 }
            def promise = list
                .then { it << 2; it }
                .then {
                    it << 3; it
                }
            def result = promise.get()

        then: 'An appropriately populated list is produced'
            result == [1,2,3]

    }

    void 'Test promise list with an exception'() {

        given: 'a promise list with a promise that throws an exception'
            def list = new PromiseList()
            list << { 1 }
            list << { throw new RuntimeException('bad') }
            list << { 3 }

        when: 'the list is completed'
            def result = null
            Throwable error = null
            list.onComplete { result = it }
            list.onError { error = it }.get()
            list.get()

        then: 'the onError handler is invoked with the exception, and the list stays failed'
            ExecutionException failure = thrown()
            failure.cause.is(error)
            !result
            error.message == 'bad'
    }

    void 'onComplete over a list runs each task once'() {
        given: 'a task that counts its runs'
            AtomicInteger runs = new AtomicInteger()
            Promise<Integer> task = Promises.createPromise { runs.incrementAndGet() }

        when: 'the list completes'
            List result = Promises.onComplete([task]) { it }.get(30, TimeUnit.SECONDS)

        then: 'the task ran once and the callback received its value'
            task.get() == 1
            result == [1]
            runs.get() == 1
    }

    void 'onError over a list runs each task once'() {
        given: 'a task that counts its runs'
            AtomicInteger runs = new AtomicInteger()
            Promise<Integer> task = Promises.createPromise { runs.incrementAndGet() }

        when: 'the list resolves without an error'
            List result = Promises.onError([task]) { }.get(30, TimeUnit.SECONDS)

        then: 'the task ran once and the list holds its value'
            task.get() == 1
            result == [1]
            runs.get() == 1
    }

    void 'onComplete over a list completes when a promise in it was chained with then'() {
        given: 'a promise chained from a task, with a callback that counts its runs'
            AtomicInteger callbacks = new AtomicInteger()
            Promise<Integer> chained = Promises.createPromise { 1 }.then { callbacks.incrementAndGet(); it + 1 }

        when: 'the list completes'
            List result = Promises.onComplete([chained]) { it }.get(30, TimeUnit.SECONDS)

        then: 'the callback received the chained value and the then callback ran once'
            result == [2]
            callbacks.get() == 1
    }

    void 'onError over a list reports the failure a bound promise holds'() {
        given: 'a bound promise whose then callback failed, after a task'
            def failure = new IllegalStateException('bad')
            Promise<Object> failed = Promises.createBoundPromise(null).then { throw failure }
            Throwable observed = null

        when: 'the list is read'
            Promises.onError([Promises.createPromise { 1 }, failed]) { observed = it }.get(30, TimeUnit.SECONDS)

        then: 'the aggregate throws the failure and the error callback received it'
            ExecutionException e = thrown()
            e.cause.is(failure)
            observed.is(failure)
    }

    void 'onComplete over a list skips its callback when a bound promise holds a failure'() {
        given: 'a bound promise whose then callback failed, after a task'
            def failure = new IllegalStateException('bad')
            Promise<Object> failed = Promises.createBoundPromise(null).then { throw failure }
            List completed = null

        when: 'the list is read'
            Promises.onComplete([Promises.createPromise { 1 }, failed]) { completed = it }.get(30, TimeUnit.SECONDS)

        then: 'the aggregate throws the failure and the completion callback never ran'
            ExecutionException e = thrown()
            e.cause.is(failure)
            completed == null
    }

    void 'bridging a promise of another factory preserves the original checked failure'() {
        given: 'a bound promise that holds a failure as another factory reports it'
            def original = new IOException('io')
            Promise<Object> bound = Promises.createBoundPromise(new ExecutionException(original))
            Throwable observed = null

        when:
            Promises.onError([bound]) { observed = it }.get(30, TimeUnit.SECONDS)

        then:
            def failure = thrown(ExecutionException)
            failure.cause.is(original)
            observed.is(original)
    }

    void 'onError over a list reports an error RxJava treats as fatal that #holder holds, #position'() {
        given: 'a promise that holds the error, alone or after a task that has not finished'
            def failure = new NoClassDefFoundError('missing')
            def release = new CountDownLatch(1)
            List<Promise<Object>> promises = [holding(failure)]
            if (afterTask) {
                promises.add(0, Promises.createPromise { release.await(); 1 })
            }
            List<Throwable> observed = []

        when: 'the error callback is registered'
            Promise<List<Object>> read = Promises.onError(promises) { observed << it }

        then: 'the failure stays in the promise'
            noExceptionThrown()

        when: 'the list is read'
            release.countDown()
            read.get(30, TimeUnit.SECONDS)

        then: 'the aggregate throws the failure and the error callback received it once'
            ExecutionException e = thrown()
            e.cause.is(failure)
            observed.size() == 1
            observed[0].is(failure)

        cleanup:
            release.countDown()

        where:
            holder                         | position               | afterTask | holding
            'a bound promise'              | 'alone'                | false     | { Throwable error -> Promises.createBoundPromise(null).then { throw error } }
            'a bound promise'              | 'after a pending task' | true      | { Throwable error -> Promises.createBoundPromise(null).then { throw error } }
            'a promise of another factory' | 'alone'                | false     | { Throwable error -> new SynchronousPromise({ throw error }) }
            'a promise of another factory' | 'after a pending task' | true      | { Throwable error -> new SynchronousPromise({ throw error }) }
    }

    void 'onComplete over a list skips its callback for an error RxJava treats as fatal that #holder holds, #position'() {
        given: 'a promise that holds the error, alone or after a task that has not finished'
            def failure = new NoClassDefFoundError('missing')
            def release = new CountDownLatch(1)
            List<Promise<Object>> promises = [holding(failure)]
            if (afterTask) {
                promises.add(0, Promises.createPromise { release.await(); 1 })
            }
            List completed = null

        when: 'the completion callback is registered'
            Promise<Object> read = Promises.onComplete(promises) { completed = it }

        then: 'the failure stays in the promise'
            noExceptionThrown()

        when: 'the list is read'
            release.countDown()
            read.get(30, TimeUnit.SECONDS)

        then: 'the aggregate throws the failure and the completion callback never ran'
            ExecutionException e = thrown()
            e.cause.is(failure)
            completed == null

        cleanup:
            release.countDown()

        where:
            holder                         | position               | afterTask | holding
            'a bound promise'              | 'alone'                | false     | { Throwable error -> Promises.createBoundPromise(null).then { throw error } }
            'a bound promise'              | 'after a pending task' | true      | { Throwable error -> Promises.createBoundPromise(null).then { throw error } }
            'a promise of another factory' | 'alone'                | false     | { Throwable error -> new SynchronousPromise({ throw error }) }
            'a promise of another factory' | 'after a pending task' | true      | { Throwable error -> new SynchronousPromise({ throw error }) }
    }

    void 'a list fails when the scheduler does not accept the read of a promise of another factory'() {
        given: 'a scheduler with one thread and room for one waiting task, and a task for each'
            RxJavaPlugins.setErrorHandler { }
            def executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1))
            def factory = new RxPromiseFactory(Schedulers.from(executor))
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            factory.createPromise { started.countDown(); release.await(60, TimeUnit.SECONDS) }
            assert started.await(30, TimeUnit.SECONDS)
            factory.createPromise { 'waiting' }
            def seen = new LinkedBlockingQueue()

        when: 'a list that holds the promise of another factory gets an error callback, and is read'
            Promise result = factory.onError([new SynchronousPromise({ 1 })]) { Throwable failure -> seen.add(failure) }
            result.get(30, TimeUnit.SECONDS)

        then: 'the list fails with what the scheduler reported'
            ExecutionException e = thrown()
            e.cause instanceof RejectedExecutionException

        and: 'the callback received it once'
            seen.poll(30, TimeUnit.SECONDS) instanceof RejectedExecutionException
            seen.poll(300, TimeUnit.MILLISECONDS) == null

        cleanup:
            release.countDown()
            executor?.shutdownNow()
    }
}
