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
package undertowapp

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import org.springframework.validation.BindingResult

import grails.async.Promises
import grails.web.databinding.DataBindingUtils
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Starts tasks during a request and keeps what they saw, while the request is live and once it has completed.
 */
class TaskRequestService {

    final Map<String, Map<String, Object>> seen = new ConcurrentHashMap<>()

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

    // Waits until the task runs outside the request, as it does once the container is done with the request
    private static boolean awaitCompletion() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (GrailsWebRequest.lookup() != null && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        return GrailsWebRequest.lookup() == null
    }
}
