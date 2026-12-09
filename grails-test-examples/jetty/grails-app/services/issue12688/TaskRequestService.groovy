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
package issue12688

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import jakarta.servlet.http.HttpServletRequest

import org.springframework.core.task.TaskDecorator
import org.springframework.validation.BindingResult

import grails.async.Promises
import grails.web.databinding.DataBindingUtils
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Starts tasks during a request and keeps what they saw, while the request is live and once it has completed.
 */
class TaskRequestService {

    TaskDecorator grailsWebRequestTaskDecorator

    final Map<String, Map<String, Object>> seen = new ConcurrentHashMap<>()

    private final Map<String, ErrorRun> errorRuns = new ConcurrentHashMap<>()

    // A task that outlives the request: it takes the web request while the request is live, waits until the
    // container is done with the request, then binds an object as code outside a request does
    void readOnceCompleted(String name) {
        CountDownLatch taken = new CountDownLatch(1)
        Promises.task {
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            Map<String, Object> result = [live: webRequest?.currentRequest?.getAttribute('model')]
            taken.countDown()
            result.detached = awaitCompletion()
            Book book = new Book()
            // Resolves the mime type of the request through GrailsWebRequest.lookup(), as binding a domain class does
            BindingResult errors = DataBindingUtils.bindObjectToInstance(book, [title: 'Grails'])
            result.title = book.title
            result.bindingErrors = errors?.allErrors*.defaultMessage ?: []
            seen[name] = result
        }.onError { Throwable failure ->
            seen[name] = [failure: failure.toString()]
            taken.countDown()
        }
        taken.await(10, TimeUnit.SECONDS)
    }

    // A task started before the request answers with an error: it reads the request while the error page answers it,
    // then waits until the container is done with the request
    void startBeforeError(String name, int readers = 2) {
        final run = new ErrorRun(readers)
        errorRuns[name] = run
        seen[name] = run.seen
        Promises.task {
            run.answering.await(10, TimeUnit.SECONDS)
            run.seen.beforeError = readThenAwaitCompletion(run.read)
        }
    }

    // A task decorated before an exception ends the dispatch, which only starts once Jetty has ended that dispatch,
    // before it dispatches the error page: it reads the request while the error page answers it, then waits until the
    // container is done with the request
    void startBetweenDispatches(String name, HttpServletRequest request) {
        final run = errorRuns[name]
        final dispatchEnded = new CountDownLatch(1)
        final taskStarted = new CountDownLatch(1)
        request.setAttribute(DispatchEndedListener.LATCH, dispatchEnded)
        request.setAttribute(DispatchEndedListener.TASK_STARTED, taskStarted)
        final task = grailsWebRequestTaskDecorator.decorate {
            final result = [afterDispatchEnded: dispatchEnded.count == 0] as Map<String, Object>
            taskStarted.countDown()
            run.answering.await(10, TimeUnit.SECONDS)
            // Whether the listener held Jetty until the task had started, so the task started before the error page
            result.startedBeforeErrorPage = request.getAttribute(DispatchEndedListener.HELD_UNTIL_TASK_STARTED)
            result.putAll(readThenAwaitCompletion(run.read))
            run.seen.betweenDispatches = result
        }
        Thread.start {
            dispatchEnded.await(10, TimeUnit.SECONDS)
            task.run()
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
        final CountDownLatch read

        ErrorRun(int readers) {
            read = new CountDownLatch(readers)
        }
    }
}
