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
package grails.plugin.springsecurity.web.filter

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.boot.context.event.ApplicationStartedEvent
import org.springframework.context.ApplicationListener
import org.springframework.web.filter.GenericFilterBean

/**
 * Rejects every request with 503 Service Unavailable until the application has started.
 * <br>
 * The embedded web server starts accepting requests before Grails calls the plugins'
 * <code>doWithApplicationContext()</code>, which is where the security filter chains are built.
 * Until then the <code>FilterChainProxy</code> has no chains and would let every request through
 * unsecured. This filter is registered ahead of it and opens once the plugin has built the chains
 * and Spring Boot has published <code>ApplicationStartedEvent</code>.
 * <br>
 * Spring Boot publishes the event once every plugin's <code>doWithApplicationContext()</code> and the
 * <code>BootStrap</code> classes have run, so filters added there with
 * <code>SpringSecurityUtils.clientRegisterFilter()</code> are in place too. The filter also waits for
 * the chains, because an application event multicaster with a task executor runs the listeners on
 * other threads, and then nothing orders this one after the one that calls
 * <code>doWithApplicationContext()</code>.
 */
@Slf4j
@CompileStatic
class StartupGateFilter extends GenericFilterBean implements ApplicationListener<ApplicationStartedEvent> {

    private boolean initialized
    private boolean started
    private volatile boolean opened

    /**
     * Called by the plugin at the end of <code>doWithApplicationContext()</code>, once the security
     * filter chains are built.
     */
    synchronized void markInitialized() {
        initialized = true
        openIfReady()
    }

    synchronized void onApplicationEvent(ApplicationStartedEvent event) {
        started = true
        openIfReady()
    }

    boolean isOpen() {
        opened
    }

    void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (!opened) {
            log.debug('Rejecting request to {}, the application has not started yet', ((HttpServletRequest) req).requestURI)
            // set the status rather than calling sendError() so the container does not dispatch
            // the request to an error page in the application, which is not secured yet either
            ((HttpServletResponse) res).status = HttpServletResponse.SC_SERVICE_UNAVAILABLE
            return
        }

        chain.doFilter(req, res)
    }

    private void openIfReady() {
        if (initialized && started) {
            opened = true
            log.debug('Application has started, accepting requests')
        }
    }
}
