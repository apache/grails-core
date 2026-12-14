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

import groovy.transform.CompileStatic

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.web.filter.OncePerRequestFilter

/**
 * Starts tasks during a request, then fails, as a filter can, so the exception reaches the container, which answers
 * it with the error page. One of the tasks only starts once Jetty has ended the dispatch, before the error page.
 */
@CompileStatic
class TaskRequestFailureFilter extends OncePerRequestFilter {

    TaskRequestService taskRequestService

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) {
        final run = request.getParameter('run')
        request.setAttribute('model', 'books')
        request.setAttribute('run', run)
        taskRequestService.startBeforeError(run, 3)
        taskRequestService.startBetweenDispatches(run, request)
        throw new TaskRequestFailure('failed once tasks have started')
    }

    static class TaskRequestFailure extends RuntimeException {

        TaskRequestFailure(String message) {
            super(message)
        }
    }
}
