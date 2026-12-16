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

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import groovy.json.JsonOutput

import grails.async.web.WebPromises
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * Starts tasks that read the request they were started during, while it is live and once it has completed.
 */
class TaskRequestController {

    TaskRequestService taskRequestService

    def outlive() {
        request.setAttribute('model', 'books')
        taskRequestService.readOnceCompleted(params.run)
        render 'started'
    }

    // Asynchronous processing: the task renders the response once Undertow has ended the dispatch that started it, and
    // has told the listener of the async plugin
    def asynchronous() {
        request.setAttribute('model', 'books')
        final dispatchEnded = new CountDownLatch(1)
        request.setAttribute(DispatchEndedListener.LATCH, dispatchEnded)
        WebPromises.task {
            final ended = dispatchEnded.await(10, TimeUnit.SECONDS)
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            render "dispatch ended: ${ended}, web request: ${webRequest != null}, model: ${request.getAttribute('model')}, run: ${params.run}"
        }
    }

    // Answers with an error, which Undertow answers with the error page before it ends this dispatch
    def answeredByErrorPage() {
        request.setAttribute('model', 'books')
        request.setAttribute('run', params.run)
        taskRequestService.startBeforeError(params.run)
        render(status: 418)
    }

    def errorPage() {
        taskRequestService.answerError((String) request.getAttribute('run'))
        render(status: 418, text: 'answered by the error page')
    }

    // Queues a task, which a listener of the application lets read the request once Undertow has ended the request
    def readDuringCleanup() {
        request.setAttribute('model', 'books')
        taskRequestService.readDuringCleanup(params.run, request)
        render 'queued'
    }

    def seen() {
        render(contentType: 'application/json', text: JsonOutput.toJson(taskRequestService.seen))
    }
}
