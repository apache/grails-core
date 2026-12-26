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

import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean

import undertowapp.DispatchEndedListener
import undertowapp.RequestCleanupListener
import undertowapp.SpringMvcHandlers
import undertowapp.StaticInitFailureFilter
import undertowapp.TaskRequestFailureFilter

beans = {
    staticInitFailureFilter(FilterRegistrationBean) {
        filter = new StaticInitFailureFilter()
        urlPatterns = ['/staticInitFailure/*']
    }
    springMvcHandlers(SpringMvcHandlers)
    // Added to Undertow ahead of the listeners that Spring Boot registers, the one of the async plugin included, so
    // Undertow tells it that a dispatch has ended after them
    dispatchEndedListener(DispatchEndedListener.Registration)
    // Ordered ahead of the listeners whose order is not set, as an application can order its listeners
    requestCleanupListener(ServletListenerRegistrationBean, new RequestCleanupListener()) {
        order = 0
    }
    taskRequestFailureFilter(FilterRegistrationBean) {
        filter = { TaskRequestFailureFilter filter ->
            taskRequestService = ref('taskRequestService')
        }
        urlPatterns = ['/taskRequest/failedInFilter']
    }
}
