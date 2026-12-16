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

class UrlMappings {

    static mappings = {
        "/$controller/$action?/$id?(.$format)?" {
            constraints {
            }
        }

        "/"(view: "/index")
        "/failing/$action"(controller: 'failing')
        "/admin/pages/$action"(controller: 'pages', namespace: 'admin')
        "/page/$slug"(controller: 'failing', action: 'includesAnswerOfController')

        "500"(view: '/error')
        "500"(controller: 'failing', action: 'errorHandler', exception: UnsupportedOperationException)
        "500"(controller: 'failing', action: 'errorHandler', exception: StackOverflowError)
        "500"(controller: 'failing', action: 'forwardingErrorHandler', exception: ArithmeticException)
        "500"(controller: 'failing', action: 'includingErrorHandler', exception: NoSuchElementException)
        "500"(controller: 'failing', action: 'failingErrorHandler', exception: IndexOutOfBoundsException)
        "500"(controller: 'failing', action: 'errorHandlerFailingWithServerError', exception: IllegalMonitorStateException)
        "500"(controller: 'errorPage', action: 'handle', exception: StaticInitFailure)
        "500"(controller: 'taskRequest', action: 'errorPage', exception: TaskRequestFailureFilter.TaskRequestFailure)
        "418"(controller: 'taskRequest', action: 'errorPage')
        "413"(controller: 'upload', action: 'tooLarge')
        "404"(view: '/notFound')
    }
}
