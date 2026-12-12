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

    def live() {
        request.setAttribute('model', 'books')
        taskRequestService.readWhileLive(params.run)
        render 'read'
    }

    def startOnceCompleted() {
        taskRequestService.startOnceCompleted(params.run)
        render 'started'
    }

    // Asynchronous processing: the task renders the response once the action has returned
    def asynchronous() {
        request.setAttribute('model', 'books')
        WebPromises.task {
            sleep(300)
            GrailsWebRequest webRequest = GrailsWebRequest.lookup()
            render "web request: ${webRequest != null}, model: ${request.getAttribute('model')}, run: ${params.run}"
        }
    }

    // Answers with an error, which Tomcat answers with the error page before it ends this dispatch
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

    // Queues a task, which a listener of the application lets read the request once Tomcat has ended the request
    def readDuringCleanup() {
        request.setAttribute('model', 'books')
        taskRequestService.readDuringCleanup(params.run, request)
        render 'queued'
    }

    def seen() {
        render(contentType: 'application/json', text: JsonOutput.toJson(taskRequestService.seen))
    }
}
