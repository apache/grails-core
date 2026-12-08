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
package org.grails.plugins.web.async

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.ServletRequestListener

/**
 * Tells the tasks started during a request when the container is done with it, before it recycles the request, so
 * their web requests are detached from then on. The async plugin registers it.
 */
@PackageScope
@CompileStatic
class TaskRequestListener implements ServletRequestListener {

    @Override
    void requestDestroyed(ServletRequestEvent event) {
        TaskRequestCompletion.destroyed(event.servletRequest)
    }
}
