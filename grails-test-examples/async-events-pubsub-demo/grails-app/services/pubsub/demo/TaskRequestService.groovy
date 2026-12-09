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
package pubsub.demo

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import jakarta.servlet.http.HttpServletRequest

import grails.async.Promises
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Starts tasks during a request and keeps what they saw, while the request is live and once it has completed.
 */
class TaskRequestService {

    final Map<String, Map<String, Object>> seen = new ConcurrentHashMap<>()

    private final Map<String, ErrorRun> errorRuns = new ConcurrentHashMap<>()

    // A task that outlives the request: it takes the web request while the request is live, waits until the
    // container is done with the request, then binds a domain class as code outside a request does
    void readOnceCompleted(String name) {
        CountDownLatch taken = new CountDownLatch(1)
        Promises.task {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            Map<String, Object> result = [live: webRequest?.currentRequest?.getAttribute('model')]
            taken.countDown()
            result.detached = awaitCompletion()
            Book book = new Book(title: 'Grails')
            result.title = book.title
            result.bindingErrors = book.errors.allErrors*.defaultMessage
            seen[name] = result
        }.onError { Throwable failure ->
            seen[name] = [failure: failure.toString()]
            taken.countDown()
        }
        taken.await(10, TimeUnit.SECONDS)
    }

    // A task the request waits for: it reads the request while it is live, including what was set after it started
    void readWhileLive(String name) {
        HttpServletRequest live = GrailsWebRequest.lookup().currentRequest
        CountDownLatch set = new CountDownLatch(1)
        CountDownLatch read = new CountDownLatch(1)
        Promises.task {
            set.await(10, TimeUnit.SECONDS)
            HttpServletRequest request = GrailsWebRequest.lookup().currentRequest
            seen[name] = [model: request.getAttribute('model'), late: request.getAttribute('late'), uri: request.requestURI]
            read.countDown()
        }
        live.setAttribute('late', 'set after the task started')
        set.countDown()
        read.await(10, TimeUnit.SECONDS)
    }

    // A task that starts once the request has completed: a task that outlives the request starts it then, and it
    // binds a domain class as code outside a request does
    void startOnceCompleted(String name) {
        CountDownLatch started = new CountDownLatch(1)
        Promises.task {
            started.countDown()
            boolean detached = awaitCompletion()
            Map<String, Object> result = Promises.task {
                Book book = new Book(title: 'Grails')
                [outside: GrailsWebRequest.lookup() == null, title: book.title, bindingErrors: book.errors.allErrors*.defaultMessage]
            }.get(5, TimeUnit.SECONDS) as Map<String, Object>
            seen[name] = [detached: detached] + result
        }.onError { Throwable failure ->
            seen[name] = [failure: failure.toString()]
            started.countDown()
        }
        started.await(10, TimeUnit.SECONDS)
    }

    // A task started before the request answers with an error: it reads the request while the error page answers it,
    // then waits until the container is done with the request
    void startBeforeError(String name) {
        final run = new ErrorRun()
        errorRuns[name] = run
        seen[name] = run.seen
        Promises.task {
            run.answering.await(10, TimeUnit.SECONDS)
            run.seen.beforeError = readThenAwaitCompletion(run.read)
        }
    }

    // Answers the error of a request: lets the task started before the error read the request, and starts a task that
    // reads it, as an error page that reports the error in the background does
    void answerError(String name) {
        final run = errorRuns.remove(name)
        Promises.task {
            run.seen.fromErrorPage = readThenAwaitCompletion(run.read)
        }
        run.answering.countDown()
        run.read.await(10, TimeUnit.SECONDS)
    }

    // A task the request queues: a listener of the application lets it read the request while it cleans up after the
    // request, then it waits until the container is done with the request
    void readDuringCleanup(String name, HttpServletRequest request) {
        final cleanup = new CountDownLatch(1)
        final read = new CountDownLatch(1)
        request.setAttribute(RequestCleanupListener.CLEANUP, cleanup)
        request.setAttribute(RequestCleanupListener.READ, read)
        Promises.task {
            final result = [cleanup: cleanup.await(10, TimeUnit.SECONDS)] as Map<String, Object>
            result.live = GrailsWebRequest.lookup()?.currentRequest?.getAttribute('model')
            read.countDown()
            result.detached = awaitCompletion()
            seen[name] = result
        }
    }

    private static Map<String, Object> readThenAwaitCompletion(CountDownLatch read) {
        final result = [live: GrailsWebRequest.lookup()?.currentRequest?.getAttribute('model')] as Map<String, Object>
        read.countDown()
        result.detached = awaitCompletion()
        result
    }

    // Waits until the task runs outside the request, as it does once the container is done with the request
    private static boolean awaitCompletion() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (GrailsWebRequest.lookup() != null && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        return GrailsWebRequest.lookup() == null
    }

    private static class ErrorRun {

        final Map<String, Object> seen = new ConcurrentHashMap<>()
        final CountDownLatch answering = new CountDownLatch(1)
        final CountDownLatch read = new CountDownLatch(2)
    }
}
