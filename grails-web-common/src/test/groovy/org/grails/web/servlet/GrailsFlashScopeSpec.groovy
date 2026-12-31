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
package org.grails.web.servlet

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

import spock.lang.Specification

class GrailsFlashScopeSpec extends Specification {

    void 'views of an empty flash scope are mutable copies'() {
        given:
        def flash = new GrailsFlashScope(false)
        def keys = flash.keySet()
        def values = flash.values()
        def entries = flash.entrySet()

        when:
        boolean keyAdded = keys.add('x')
        boolean valueAdded = values.add('x')
        boolean entryAdded = entries.add(new AbstractMap.SimpleEntry<>('x', 'y'))

        then:
        keyAdded
        valueAdded
        entryAdded
        keys == ['x'] as Set
        values == ['x']
        entries == [new AbstractMap.SimpleEntry<>('x', 'y')] as Set
        flash.isEmpty()
        flash.size() == 0
        flash.keySet().isEmpty()
        flash.values().isEmpty()
        flash.entrySet().isEmpty()
    }

    void 'a retained flash.now stays the current map after clear()'() {
        given:
        def flash = new GrailsFlashScope(false)
        def now = flash.now
        now.local = 'here'
        flash.message = 'saved'

        when:
        flash.clear()

        then:
        flash.isEmpty()
        now.isEmpty()

        when:
        now.local = 'again'

        then:
        flash.local == 'again'
        flash.now.is(now)
    }

    void 'a function computing a flash.now entry can read flash.now while another thread calls #operation'() {
        given:
        def flash = new GrailsFlashScope(false)
        flash.message = 'saved'
        def computing = new CountDownLatch(1)
        def concurrent = new FutureTask<Object>({
            assert computing.await(10, TimeUnit.SECONDS)
            call.call(flash)
        } as Callable)
        def concurrentThread = daemon(concurrent)
        def compute = new FutureTask<Object>({
            flash.now.compute('x') { key, value ->
                computing.countDown()
                // Blocked once it waits for the entry being computed; an operation that needs no lock of it completes
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!concurrent.done && concurrentThread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    Thread.sleep(1)
                }
                flash.getNow()
                'computed'
            }
        } as Callable)

        when:
        concurrentThread.start()
        daemon(compute).start()

        then:
        compute.get(15, TimeUnit.SECONDS) == 'computed'

        when:
        concurrent.get(15, TimeUnit.SECONDS)

        then:
        flash.now == current

        when:
        flash.next()

        then:
        flash.now == pending

        where:
        operation     | call                                               || current            | pending
        'next()'      | { GrailsFlashScope it -> it.next() }               || [message: 'saved'] | [:]
        'clear()'     | { GrailsFlashScope it -> it.clear() }              || [:]                | [:]
        "put('y', _)" | { GrailsFlashScope it -> it.put('y', 'other') }    || [x: 'computed']    | [message: 'saved', y: 'other']
        "put('x', _)" | { GrailsFlashScope it -> it.put('x', 'replaced') } || [:]                | [message: 'saved', x: 'replaced']
        "put('x', null)" | { GrailsFlashScope it -> it.put('x', null) }    || [:]                | [message: 'saved']
    }

    void 'a value stored while the flash advances once is not lost'() {
        given:
        def executor = Executors.newFixedThreadPool(2)
        def start = new CyclicBarrier(2)

        when:
        def missing = (1..1000).findAll { int attempt ->
            def flash = new GrailsFlashScope(false)
            flash.earlier = 'earlier'
            def put = executor.submit({
                start.await(10, TimeUnit.SECONDS)
                flash.put('message', 'saved')
            } as Callable)
            def next = executor.submit({
                start.await(10, TimeUnit.SECONDS)
                flash.next()
            } as Callable)
            put.get(10, TimeUnit.SECONDS)
            next.get(10, TimeUnit.SECONDS)
            flash.message != 'saved' || flash.now.earlier != 'earlier'
        }

        then:
        missing.isEmpty()

        cleanup:
        executor.shutdownNow()
    }

    void 'storing a form whose getErrors() waits for its lock does not block flash.now for the thread that holds it'() {
        given:
        def flash = new GrailsFlashScope(false)
        def form = new LockingForm(['invalid'])

        when:
        def previous = whileFormLockIsHeld(flash, form) { flash.put('form', form) }

        then:
        previous == null
        flash.now == [progress: 42]
        flash.form.is(form)

        when: 'the errors read are restored by the next request'
        form.setErrors(null)
        flash.next()

        then:
        form.getErrors() == ['invalid']
        flash.form.is(form)
        flash.progress == null
    }

    void 'advancing to a form whose setErrors() waits for its lock does not block flash.now for the thread that holds it'() {
        given:
        def flash = new GrailsFlashScope(false)
        def form = new LockingForm(['invalid'])
        flash.put('form', form)
        form.setErrors(null)

        when:
        whileFormLockIsHeld(flash, form) { flash.next() }

        then:
        form.getErrors() == ['invalid']
        flash.form.is(form)
        flash.progress == 42

        when:
        flash.next()

        then:
        flash.isEmpty()
    }

    void 'a form whose getErrors() fails leaves the flash as it was'() {
        given:
        def flash = new GrailsFlashScope(false)
        flash.put('form', 'earlier')

        when:
        flash.put('form', [new LockingForm(['invalid']), new FailingForm()])

        then:
        thrown(IllegalStateException)
        flash.keySet() == ['form'] as Set
        flash.form == 'earlier'
    }

    /** A thread that does not keep the JVM running where a lock cycle, which cannot be interrupted, blocks it. */
    private static Thread daemon(Runnable task) {
        def thread = new Thread(task)
        thread.daemon = true
        thread
    }

    /**
     * Runs the operation, which calls an accessor of the form, on one thread while another holds the lock of the form
     * and, once the accessor waits for that lock, writes to flash.now.
     */
    private static Object whileFormLockIsHeld(GrailsFlashScope flash, LockingForm form, Callable<Object> operation) {
        def lockHeld = new CountDownLatch(1)
        def accessorEntered = new CountDownLatch(1)
        form.accessorEntered = accessorEntered
        def executor = Executors.newFixedThreadPool(2)
        try {
            def holder = executor.submit({
                form.lock.lockInterruptibly()
                try {
                    lockHeld.countDown()
                    assert accessorEntered.await(10, TimeUnit.SECONDS)
                    flash.getNow().put('progress', 42)
                }
                finally {
                    form.lock.unlock()
                }
            } as Callable)
            def result = executor.submit({
                assert lockHeld.await(10, TimeUnit.SECONDS)
                operation.call()
            } as Callable)
            holder.get(10, TimeUnit.SECONDS)
            return result.get(10, TimeUnit.SECONDS)
        }
        finally {
            // Interrupts the accessor, so that a lock cycle fails the feature and leaves no threads behind
            executor.shutdownNow()
        }
    }

    private static class LockingForm {

        final ReentrantLock lock = new ReentrantLock()
        volatile CountDownLatch accessorEntered
        private Object errors

        LockingForm(Object errors) {
            this.errors = errors
        }

        Object getErrors() {
            accessorEntered?.countDown()
            lock.lockInterruptibly()
            try {
                return this.@errors
            }
            finally {
                lock.unlock()
            }
        }

        void setErrors(Object errors) {
            accessorEntered?.countDown()
            lock.lockInterruptibly()
            try {
                this.@errors = errors
            }
            finally {
                lock.unlock()
            }
        }
    }

    private static class FailingForm {

        Object getErrors() {
            throw new IllegalStateException('errors unavailable')
        }
    }
}
