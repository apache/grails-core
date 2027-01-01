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

import grails.async.Promise
import grails.async.PromiseFactory
import grails.async.PromiseList
import grails.async.PromiseMap
import grails.async.Promises
import grails.async.decorator.PromiseDecorator
import grails.async.decorator.PromiseDecoratorLookupStrategy
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import io.reactivex.rxjava3.schedulers.Schedulers

import org.grails.async.factory.SynchronousPromise
import org.grails.async.factory.future.CompletableFuturePromiseFactory

class RxPromiseSpec extends Specification {

    private final List<ExecutorService> executors = []

    /**
     * @return a scheduler with one thread, which carries the given name
     */
    private Scheduler single(String name) {
        ExecutorService executor = Executors.newSingleThreadExecutor { Runnable task -> new Thread(task, "$name-1") }
        executors << executor
        return Schedulers.from(executor)
    }

    void cleanup() {
        executors*.shutdownNow()
        RxJavaPlugins.setErrorHandler(null)
    }

    void 'Test that the promise factory is of the correct type'() {
        expect: 'the promise factory to be a RxPromiseFactory'
            Promises.promiseFactory instanceof RxPromiseFactory
    }

    void 'Test add promise decorator'() {

        when: 'a decorator is added'
            def decorator = { Closure c -> return { "*${c.call(*it)}*" } } as PromiseDecorator
            def p = Promises.createPromise( { 10 }, [decorator])
            def result = p.get()

        then: 'the result is decorate'
        result == '*10*'

    }

    void 'Test promise timeout handling'() {

        given: 'a task that does not finish by itself'
            def release = new CountDownLatch(1)

        when: 'its promise is read with a timeout'
            def p = Promises.createPromise { release.await(60, TimeUnit.SECONDS) }
            p.get(100, TimeUnit.MILLISECONDS)

        then: 'a timeout error occurs'
            thrown TimeoutException

        cleanup:
            release.countDown()
    }

    void 'Test promise null handling'() {

        when: 'a null promise result is created'
        def promise = Promises.createPromise {
            return null
        }
        def result = promise.get()

        then: 'the result is null, as with every other promise factory'
        result == null
    }

    void 'Test promise map handling'() {

        when: 'a promise map is created'
            def map = Promises.createPromise(one: { 1 }, two: { 1 + 1 }, four: { 2 * 2 })
            def result = map.get()

        then: 'the map is valid'
            result == [one: 1, two: 2, four: 4]
    }

    void 'Test promise list handling'() {

        when: 'a promise list is created from two promises'
            def p1 = Promises.createPromise { 1 + 1 }
            def p2 = Promises.createPromise { 2 + 2 }
            def list = Promises.createPromise(p1, p2)
            def result =  null
            list.onComplete { result = it }

        then: 'the result is correct'
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert result == [2,4]
            }

        when: 'a promise list is created from two closures'
            list = Promises.createPromise({ 2 + 2 }, { 4 + 4 })
            list.onComplete { result = it }

        then: 'the result is correct'
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert result == [4,8]
            }
    }

    void 'Test promise onComplete handling'() {

        when: 'a promise is executed with an onComplete handler'
            def promise = Promises.createPromise { 1 + 1 }
            def result = null
            def hasError = false
            promise.onComplete { result = it }
            promise.onError { hasError = true }

        then: 'the onComplete handler is invoked and the onError handler is ignored'
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert result == 2
                assert hasError == false
            }
    }

    void 'Test promise onError handling'() {

        when: 'a promise is executed with an onComplete handler'
            def promise = Promises.createPromise { throw new RuntimeException('bad') }
            def result = null
            Throwable error = null
            promise.onComplete { result = it }
            promise.onError { error = it }

        then: 'the onComplete handler is ignored and the onError handler is invoked'
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert !result
                assert error
                assert error.message == 'bad'
            }
    }

    void 'Test promise chaining'() {

        when: 'a promise is chained'
            def promise = Promises.createPromise { 1 + 1 }
            promise = promise
                .then { it * 2 }
                .then { it + 6 }
            def value = promise.get()

        then: 'the chain is executed'
            value == 10
    }

    void 'Test promise chaining with exception'() {

        when: 'a promise is chained'
            def promise = Promises.createPromise { 1 + 1 }
            promise = promise.then { it * 2 } then { throw new RuntimeException('bad')} then { it + 6 }
            def value = promise.get()

        then: 'the chain is executed'
            def failure = thrown(ExecutionException)
            failure.cause.message == 'bad'
            !value
    }

    void 'a promise chained with then is done once it resolves'() {
        when: 'a task is chained with then'
            Promise<Integer> chained = Promises.createPromise { 1 }.then { it + 1 }

        then: 'it resolves and reports done'
            chained.get(30, TimeUnit.SECONDS) == 2
            new PollingConditions(timeout: 30, delay: 0.2).eventually {
                assert chained.done
            }
    }

    void 'the factory runs its tasks on the scheduler RxJava provides for work that may block'() {
        when:
            String threadName = Promises.createPromise { Thread.currentThread().name }.get(30, TimeUnit.SECONDS)

        then:
            ((RxPromiseFactory) Promises.promiseFactory).scheduler.is(Schedulers.io())
            threadName.startsWith('RxCachedThreadScheduler')
    }

    void 'a factory runs its tasks on the scheduler it is given'() {
        given:
            def scheduler = single('rx-promise-spec')
            def factory = new RxPromiseFactory(scheduler)

        expect:
            factory.createPromise { Thread.currentThread().name }.get(30, TimeUnit.SECONDS).startsWith('rx-promise-spec')

    }

    void 'a task starts when its promise is created and runs once for every callback chained to it'() {
        given: 'a task that counts its runs'
            def runs = new AtomicInteger()
            def started = new CountDownLatch(1)

        when: 'the promise is created and nothing reads it'
            Promise<Integer> promise = Promises.createPromise {
                started.countDown()
                runs.incrementAndGet()
            }

        then: 'the task runs'
            started.await(30, TimeUnit.SECONDS)

        when: 'callbacks are chained and every promise is read'
            List<Integer> results = [promise.then { it + 1 }, promise.then { it + 2 }, promise]*.get(30, TimeUnit.SECONDS)

        then: 'the task ran once'
            results == [2, 3, 1]
            runs.get() == 1
    }

    void 'direct and chained get preserve the original failure with its cause'() {
        given:
            def original = checked ? new IOException('outer', new IOException('inner')) : new IllegalStateException('outer', new IOException('inner'))
            def promise = Promises.createPromise { throw original }
            if (chained) {
                promise = promise.then { it }
            }

        when:
            if (timed) {
                promise.get(30, TimeUnit.SECONDS)
            }
            else {
                promise.get()
            }

        then:
            def failure = thrown(ExecutionException)
            failure.cause.is(original)
            promise.done
            !promise.cancelled

        where:
            [chained, timed, checked] << [[false, true], [false, true], [false, true]].combinations()
    }

    void 'a single onError recovers with the callback result'() {
        given:
            Throwable observed = null

        when:
            def result = Promises.createPromise { throw new IllegalStateException('bad') }
                    .onError { Throwable failure ->
                        observed = failure
                        return 42
                    }.get(30, TimeUnit.SECONDS)

        then:
            result == 42
            observed instanceof IllegalStateException
    }

    void 'onError passes on the value of a promise that did not fail'() {
        expect:
            Promises.createPromise { 1 }.onError { 42 }.get(30, TimeUnit.SECONDS) == 1
    }

    void 'single and aggregate error callbacks receive the same original failure'() {
        given:
            def original = checked ? new IOException('outer', new IOException('inner')) : new IllegalStateException('outer', new IOException('inner'))
            def promise = Promises.createPromise { throw original }
            def single = new LinkedBlockingQueue<Throwable>()
            def aggregate = new LinkedBlockingQueue<Throwable>()

        when:
            promise.onError { single.add(it) }
            Promises.onError([promise]) { aggregate.add(it) }

        then:
            single.poll(30, TimeUnit.SECONDS).is(original)
            aggregate.poll(30, TimeUnit.SECONDS).is(original)

        where:
            checked << [false, true]
    }

    void 'a callback is chained with the left shift operator'() {
        expect:
            (Promises.createPromise { 1 } << { it + 1 }).get(30, TimeUnit.SECONDS) == 2
    }

    void 'a cancelled promise is done, and reading it fails'() {
        given: 'a task that does not finish by itself'
            def release = new CountDownLatch(1)
            Promise<Object> promise = Promises.createPromise { release.await(60, TimeUnit.SECONDS) }
            boolean doneBefore = promise.done

        when: 'the promise is cancelled and then read'
            boolean cancelled = promise.cancel(true)
            promise.get(30, TimeUnit.SECONDS)

        then:
            thrown(CancellationException)
            !doneBefore
            cancelled
            promise.cancelled
            promise.done

        cleanup:
            release.countDown()
    }

    void 'onComplete over a list takes the value of a promise another factory created'() {
        given: 'a promise of this factory next to one that is not'
            Promise<Integer> foreign = new SynchronousPromise<Integer>({ 2 })

        expect:
            Promises.onComplete([Promises.createPromise { 1 }, foreign]) { it }.get(30, TimeUnit.SECONDS) == [1, 2]
    }

    void 'single, batch and named tasks use their own scheduler and apply each decorator once'() {
        given:
            def scheduler = single('private')
            def factory = new RxPromiseFactory(scheduler)
            def lookup = { Closure original -> return { 'lookup-' + original() } } as PromiseDecorator
            def explicit = { Closure original -> return { 'explicit-' + original() } } as PromiseDecorator
            factory.addPromiseDecoratorLookupStrategy({ [lookup] } as PromiseDecoratorLookupStrategy)
            def task = { Thread.currentThread().name }

        expect:
            factory.createPromise(task).get().startsWith('lookup-private-')
            factory.createPromise(task, [explicit]).get().startsWith('lookup-explicit-private-')
            factory.createPromise(task, task).get()*.startsWith('lookup-private-') == [true, true]
            factory.createPromise([task, task]).get()*.startsWith('lookup-private-') == [true, true]
            factory.createPromise([task], [explicit]).get().first().startsWith('lookup-explicit-private-')
            factory.createPromise([a: task], [explicit]).get().a.startsWith('lookup-explicit-private-')

    }

    void 'a batch of closures given as #form is a promise list that takes more tasks and is not cancelled as a whole'() {
        given:
            def batch = batchOf({ 1 }, { 2 })

        when:
            batch << { 3 }
            boolean cancelled = batch.cancel(false)

        then:
            batch instanceof PromiseList
            !cancelled
            batch.get(30, TimeUnit.SECONDS) == [1, 2, 3]

        where:
            form        | batchOf
            'a list'    | { Closure first, Closure second -> Promises.tasks([first, second]) }
            'arguments' | { Closure first, Closure second -> Promises.createPromise(first, second) }
    }

    void 'an error RxJava treats as fatal, thrown by #source, fails the promise instead of leaving it unresolved'() {
        given:
            def failure = new NoClassDefFoundError('missing')

        when:
            promise(failure).get(30, TimeUnit.SECONDS)

        then:
            ExecutionException e = thrown()
            e.cause.is(failure)

        where:
            source              | promise
            'a task'            | { Throwable error -> Promises.createPromise { throw error } }
            'a then callback'   | { Throwable error -> Promises.createPromise { 1 }.then { throw error } }
            'an error callback' | { Throwable error -> Promises.createPromise { throw new IllegalStateException() }.onError { throw error } }
    }

    void 'a failing recovery callback preserves its own failure'() {
        given:
            def original = checked ? new IOException('callback', new IOException('inner')) : new IllegalStateException('callback', new IOException('inner'))

        when:
            Promises.createPromise { throw new IOException('task') }.onError { throw original }.get(30, TimeUnit.SECONDS)

        then:
            def failure = thrown(ExecutionException)
            failure.cause.is(original)

        where:
            checked << [false, true]
    }

    void 'waitAll fails when the list takes longer than the timeout, although each promise takes less'() {
        given:
            def release = new CountDownLatch(1)
            List<Promise<Integer>> tasks = [Promises.createPromise { 1 }, Promises.createPromise { release.await(); 2 }]

        when:
            Promises.waitAll(tasks, 200, TimeUnit.MILLISECONDS)

        then:
            thrown(TimeoutException)

        cleanup:
            release.countDown()
    }

    void 'a promise that has completed cannot be cancelled'() {
        given:
            Promise<Integer> promise = Promises.createPromise { 1 }
            promise.get(30, TimeUnit.SECONDS)

        expect:
            !promise.cancel(true)
            !promise.cancelled
            promise.get() == 1
    }

    void 'waitAll passes only the remaining timeout to subsequent promises'() {
        given:
            def factory = new RxPromiseFactory()
            def budgets = []
            Promise task = Stub() {
                get(_, _) >> { long timeout, TimeUnit unit ->
                    budgets << unit.toNanos(timeout)
                    1
                }
            }

        expect:
            factory.waitAll([task, task], 1, TimeUnit.MINUTES) == [1, 1]
            budgets[1] < budgets[0]
    }

    void 'cancel(false) leaves a running task uninterrupted and skips queued work'() {
        given:
            def scheduler = single('cancel')
            def factory = new RxPromiseFactory(scheduler)
            def started = new CountDownLatch(1)
            def release = new CountDownLatch(1)
            def completed = []
            def running = factory.createPromise {
                started.countDown()
                release.await()
                completed << 'running'
            }
            assert started.await(30, TimeUnit.SECONDS)
            def queued = factory.createPromise { completed << 'queued' }

        when:
            queued.cancel(false)
            running.cancel(false)
            release.countDown()
            factory.createPromise { true }.get(30, TimeUnit.SECONDS)

        then:
            running.cancelled
            queued.cancelled
            completed == ['running']

        cleanup:
            release.countDown()
    }

    void 'cancelling a chained promise leaves the task and its other callbacks running'() {
        given: 'a task that has not finished, with two callbacks chained to it'
            def scheduler = single('chained')
            def factory = new RxPromiseFactory(scheduler)
            def release = new CountDownLatch(1)
            List<String> called = new CopyOnWriteArrayList<String>()
            Promise<String> task = factory.createPromise { release.await(60, TimeUnit.SECONDS); 'task' }
            Promise<String> cancelled = task.then { called << 'cancelled'; it }
            Promise<String> other = task.then { called << 'other'; "$it other".toString() }

        when: 'one chained promise is cancelled, the task finishes and its thread has run every callback'
            boolean cancelResult = cancelled.cancel(true)
            release.countDown()
            factory.createPromise { true }.get(30, TimeUnit.SECONDS)

        then: 'the task was not interrupted and only the other callback ran'
            cancelResult
            cancelled.cancelled
            cancelled.done
            !task.cancelled
            task.get(30, TimeUnit.SECONDS) == 'task'
            other.get(30, TimeUnit.SECONDS) == 'task other'
            called == ['other']

        cleanup:
            release.countDown()
    }

    void 'the timeout of #container is one budget for all of its promises'() {
        given: 'two promises that record the timeout they are read with'
            List<Long> budgets = []
            Promise first = Stub() {
                get(_, _) >> { long timeout, TimeUnit unit ->
                    budgets << unit.toNanos(timeout)
                    1
                }
            }
            Promise second = Stub() {
                get(_, _) >> { long timeout, TimeUnit unit ->
                    budgets << unit.toNanos(timeout)
                    2
                }
            }

        when:
            containerOf(first, second).get(1, TimeUnit.MINUTES)

        then: 'the second is given what the first left'
            budgets.size() == 2
            budgets[1] < budgets[0]

        where:
            container        | containerOf
            'a promise list' | { Promise one, Promise two -> new PromiseList() << one << two }
            'a promise map'  | { Promise one, Promise two -> new PromiseMap().tap { put('one', one); put('two', two) } }
    }

    void 'a decorator found by a lookup strategy wraps a task and each callback once'() {
        given: 'a factory whose lookup strategy finds a decorator that records what it runs'
            def factory = new RxPromiseFactory()
            List<Closure> ran = new CopyOnWriteArrayList<Closure>()
            def recording = { Closure original ->
                return { Object... args -> ran << original; original.call(*args) }
            } as PromiseDecorator
            factory.addPromiseDecoratorLookupStrategy({ [recording] } as PromiseDecoratorLookupStrategy)
            Closure task = { 1 }
            Closure next = { it + 1 }
            Closure all = { List values -> values.size() }
            Closure failing = { throw new IllegalStateException('bad') }
            Closure observer = { it.message }
            Closure listObserver = { it.message }

        when: 'a task is chained, a list is completed, a failed task is recovered and a failed list is observed'
            def chained = factory.createPromise(task).then(next).get(30, TimeUnit.SECONDS)
            def completed = factory.onComplete([factory.createBoundPromise(1)], all).get(30, TimeUnit.SECONDS)
            def failed = factory.createPromise(failing)
            def recovered = failed.onError(observer).get(30, TimeUnit.SECONDS)
            factory.onError([failed], listObserver).get(30, TimeUnit.SECONDS)

        then: 'the decorator ran each of them once'
            thrown(ExecutionException)
            chained == 2
            completed == 1
            recovered == 'bad'
            [task, next, all, failing, observer, listObserver].collect { Closure expected -> ran.count { it.is(expected) } } == [1, 1, 1, 1, 1, 1]
            ran.size() == 6
    }

    void 'a map of a task, a value and a promise decorates only the task'() {
        given:
            def factory = new RxPromiseFactory()
            def lookup = { Closure original -> return { 'lookup-' + original() } } as PromiseDecorator
            def explicit = { Closure original -> return { 'explicit-' + original() } } as PromiseDecorator
            factory.addPromiseDecoratorLookupStrategy({ [lookup] } as PromiseDecoratorLookupStrategy)
            Promise<String> existing = factory.createBoundPromise('promise')

        expect:
            factory.createPromise([task: { 'task' }, value: 'value', promise: existing], [explicit]).get() ==
                    [task: 'lookup-explicit-task', value: 'value', promise: 'promise']
    }

    void 'a task the scheduler does not accept fails its promise, and its error callback receives the failure'() {
        given: 'a scheduler with one thread and room for one waiting task, and a task for each'
            RxJavaPlugins.setErrorHandler { }
            def executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1))
            def factory = new RxPromiseFactory(Schedulers.from(executor))
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            Promise<String> running = factory.createPromise { started.countDown(); release.await(60, TimeUnit.SECONDS); 'running' }
            assert started.await(30, TimeUnit.SECONDS)
            Promise<String> waiting = factory.createPromise { 'waiting' }

        when: 'a third task is created, with an error callback'
            Promise<String> rejected = factory.createPromise { 'rejected' }
            Promise recovered = rejected.onError { Throwable failure -> failure }
            def received = recovered.get(30, TimeUnit.SECONDS)

        then: 'the promise is done, and the callback received what the scheduler reported'
            rejected.done
            received instanceof RejectedExecutionException

        when: 'the promise is read'
            rejected.get(30, TimeUnit.SECONDS)

        then:
            ExecutionException e = thrown()
            e.cause instanceof RejectedExecutionException

        when: 'the scheduler has room again'
            release.countDown()

        then: 'the tasks it accepted finish'
            running.get(30, TimeUnit.SECONDS) == 'running'
            waiting.get(30, TimeUnit.SECONDS) == 'waiting'

        cleanup:
            release.countDown()
            executor?.shutdownNow()
    }

    void 'a promise created without a task is completed by accept, and its callback receives the value'() {
        given:
            Promise<String> promise = Promises.createPromise(String)
            def observed = new LinkedBlockingQueue<String>()
            promise.onComplete { observed.add(it) }
            boolean doneBefore = promise.done

        when:
            Promise<String> accepted = promise.accept('accepted')

        then: 'the same promise now holds the value'
            !doneBefore
            accepted.is(promise)
            promise.done
            promise.get(30, TimeUnit.SECONDS) == 'accepted'
            observed.poll(30, TimeUnit.SECONDS) == 'accepted'
    }

    void 'a promise created without a task accepts one value'() {
        given:
            Promise<String> promise = Promises.createPromise(String)
            promise.accept('first')

        when:
            promise.accept('second')

        then:
            thrown(IllegalStateException)
            promise.get(30, TimeUnit.SECONDS) == 'first'
    }

    void 'accept gives a task that has not finished its value, which its callbacks receive'() {
        given: 'a task that has not finished, with a callback chained to it'
            def scheduler = single('accept')
            def factory = new RxPromiseFactory(scheduler)
            def release = new CountDownLatch(1)
            def started = new CountDownLatch(1)
            Promise<String> promise = factory.createPromise {
                started.countDown()
                release.await(60, TimeUnit.SECONDS)
                'task'
            }
            Promise<String> chained = promise.then { "$it callback".toString() }
            assert started.await(30, TimeUnit.SECONDS)

        when: 'the promise is given a value, and the task then finishes'
            Promise<String> accepted = promise.accept('accepted')
            boolean doneAtOnce = promise.done
            release.countDown()
            factory.createPromise { true }.get(30, TimeUnit.SECONDS)

        then: 'the same promise holds the value it was given, not what the task returned'
            accepted.is(promise)
            doneAtOnce
            !promise.cancelled
            promise.get(30, TimeUnit.SECONDS) == 'accepted'
            chained.get(30, TimeUnit.SECONDS) == 'accepted callback'

        cleanup:
            release.countDown()
    }

    void 'accept leaves a promise that has finished as it is'() {
        given:
            Promise<String> promise = Promises.createPromise { 'task' }
            promise.get(30, TimeUnit.SECONDS)

        when:
            Promise<String> accepted = promise.accept('accepted')

        then:
            accepted.is(promise)
            promise.get(30, TimeUnit.SECONDS) == 'task'
    }

    /**
     * Code that waits for another future throws the failure of that future inside a wrapper: {@code join()} throws
     * a {@code CompletionException} and {@code get()} an {@code ExecutionException}. Whether a task, a
     * {@code then} callback or an {@code onError} callback throws it, the promise fails with the failure itself,
     * as with the Groovy factory, whose spec has the same rows. The default factory does the same, except that the
     * promise its {@code onError} returns keeps an {@code ExecutionException} that the callback threw.
     */
    void '#observation when the #site of the #type throws what #waiting throws for a failed future'() {
        expect:
            observedFailure(newFactory(), waiting, site, observation) == expected

        where:
            [type, newFactory, waiting, site, observation, expected] << wrappedFailures()
    }

    void 'cancel(true) #effect a running task of the #type'() {
        given: 'a task that waits, and records how its wait ended'
            ExecutorService executor = Executors.newSingleThreadExecutor()
            PromiseFactory factory = factoryOn(executor)
            def started = new CountDownLatch(1)
            def release = new CountDownLatch(1)
            def ended = new LinkedBlockingQueue<String>()
            Promise<Object> promise = factory.createPromise {
                started.countDown()
                try {
                    release.await(60, TimeUnit.SECONDS)
                    ended.add('finished')
                }
                catch (InterruptedException ignored) {
                    ended.add('interrupted')
                }
            }
            boolean running = started.await(30, TimeUnit.SECONDS)

        when: 'the promise is cancelled while the task runs'
            boolean cancelled = promise.cancel(true)
            String atOnce = ended.poll(interrupts ? 30 : 1, TimeUnit.SECONDS)
            release.countDown()
            String inTheEnd = atOnce ?: ended.poll(30, TimeUnit.SECONDS)

        then: 'the promise is cancelled either way, and the task ends as its threads allow'
            running
            cancelled
            promise.cancelled
            atOnce == (interrupts ? 'interrupted' : null)
            inTheEnd == (interrupts ? 'interrupted' : 'finished')

        cleanup:
            release.countDown()
            executor.shutdownNow()

        where:
            type                                                | factoryOn                                                                        | interrupts
            'RxJava factory'                                    | { ExecutorService pool -> new RxPromiseFactory() }                               | true
            'RxJava factory on Schedulers.from(executor, true)' | { ExecutorService pool -> new RxPromiseFactory(Schedulers.from(pool, true)) }    | true
            'RxJava factory on Schedulers.from(executor)'       | { ExecutorService pool -> new RxPromiseFactory(Schedulers.from(pool)) }          | false
            'default factory'                                   | { ExecutorService pool -> new CompletableFuturePromiseFactory((Executor) pool) } | false

            effect = interrupts ? 'interrupts' : 'does not interrupt'
    }

    void 'the scheduler RxJava provides runs the tasks on platform threads'() {
        expect:
            !Promises.createPromise { Thread.currentThread().virtual }.get(30, TimeUnit.SECONDS)
    }

    private static List<List> wrappedFailures() {
        Map<String, Closure<PromiseFactory>> factories = [
                'RxJava factory'    : { new RxPromiseFactory() },
                'default factory': { new CompletableFuturePromiseFactory() }
        ]
        List<List> rows = []
        factories.each { String type, Closure<PromiseFactory> newFactory ->
            ['join()', 'get()'].each { String waiting ->
                ['task', 'then callback', 'onError callback'].each { String site ->
                    ['onError receives', 'the onError of a list receives', 'an onError after then receives'].each { String observation ->
                        rows << [type, newFactory, waiting, site, observation, 'IOException']
                    }
                    boolean wrapperKept = type == 'default factory' && waiting == 'get()' && site == 'onError callback'
                    String thrown = wrapperKept ? 'ExecutionException > ExecutionException > IOException' : 'ExecutionException > IOException'
                    ['get() throws', 'waitAll throws'].each { String observation ->
                        rows << [type, newFactory, waiting, site, observation, thrown]
                    }
                }
            }
        }
        return rows
    }

    /**
     * @return what the observation sees of the failure, as the class names of the failure and of its causes
     */
    private static String observedFailure(PromiseFactory factory, String waiting, String site, String observation) {
        Closure waits = waiting == 'join()' ?
                { CompletableFuture.failedFuture(new IOException('upstream')).join() } :
                { CompletableFuture.failedFuture(new IOException('upstream')).get() }
        Promise promise
        if (site == 'task') {
            promise = factory.createPromise { waits() }
        }
        else if (site == 'then callback') {
            promise = factory.createPromise { 1 }.then { waits() }
        }
        else {
            promise = factory.createPromise { throw new IllegalStateException('first') }.onError { waits() }
        }
        if (observation.endsWith('throws')) {
            try {
                observation == 'get() throws' ? promise.get(30, TimeUnit.SECONDS) : factory.waitAll([promise], 30, TimeUnit.SECONDS)
                return 'nothing'
            }
            catch (Throwable failure) {
                return causes(failure)
            }
        }
        def received = new LinkedBlockingQueue<Throwable>()
        if (observation == 'onError receives') {
            promise.onError { Throwable failure -> received.add(failure) }
        }
        else if (observation == 'the onError of a list receives') {
            factory.onError([promise]) { Throwable failure -> received.add(failure) }
        }
        else {
            promise.then { it }.onError { Throwable failure -> received.add(failure) }
        }
        return causes(received.poll(30, TimeUnit.SECONDS))
    }

    private static String causes(Throwable failure) {
        List<String> names = []
        Throwable current = failure
        while (current != null) {
            names << current.getClass().simpleName
            current = current.cause
        }
        return names.join(' > ')
    }
}
