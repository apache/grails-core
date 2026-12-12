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

import groovy.transform.CompileStatic

import jakarta.servlet.ServletRequestEvent
import jakarta.servlet.ServletRequestListener

import io.undertow.servlet.Servlets
import io.undertow.servlet.api.DeploymentInfo

import org.apache.grails.undertow.core.servlet.UndertowDeploymentInfoCustomizer

/**
 * Releases the latch a request holds once the container has ended a dispatch of it and has told the other request
 * listeners, such as the one of the async plugin: {@link Registration} adds it to Undertow ahead of the listeners that
 * Spring Boot registers, and Undertow tells the listeners that a dispatch has ended in the reverse order.
 */
@CompileStatic
class DispatchEndedListener implements ServletRequestListener {

    static final String LATCH = 'dispatchEnded'

    @Override
    void requestDestroyed(ServletRequestEvent event) {
        (event.servletRequest.getAttribute(LATCH) as CountDownLatch)?.countDown()
    }

    /**
     * Adds the listener to the deployment, whose listeners Undertow creates before Spring Boot registers its own.
     */
    static class Registration implements UndertowDeploymentInfoCustomizer {

        @Override
        void customize(DeploymentInfo deploymentInfo) {
            deploymentInfo.addListener(Servlets.listener(DispatchEndedListener))
        }
    }
}
