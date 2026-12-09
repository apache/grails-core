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

import jakarta.servlet.DispatcherType
import jakarta.servlet.Filter
import jakarta.servlet.FilterChain
import jakarta.servlet.ServletContext
import jakarta.servlet.ServletException
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse

import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.core.Ordered

/**
 * Marks a request whose dispatch an exception ends, which Jetty answers with the error page, for
 * {@link TaskRequestListener}. Jetty ends that dispatch, and tells the request listeners, before it sends the error for
 * the exception, so nothing else on the request tells the listener then that the error page follows.
 * {@link Registration} registers it ahead of the other filters, on Jetty only.
 */
@PackageScope
@CompileStatic
class JettyExceptionFilter implements Filter {

    static final String EXCEPTION = JettyExceptionFilter.name + '.EXCEPTION'

    @Override
    void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        try {
            chain.doFilter(request, response)
        }
        catch (Throwable failure) {
            // Jetty answers the exception with the error page unless the response is committed, when it aborts the
            // response, or asynchronous processing has started, when it leaves the exception to the processing
            if (!response.committed && !request.asyncStarted) {
                request.setAttribute(EXCEPTION, Boolean.TRUE)
            }
            throw failure
        }
    }

    /**
     * Registers the filter ahead of the other filters, and only when the container is Jetty. Spring Boot runs the
     * initializers in groups, filter registrations with filter registrations, so a registration of another kind ordered
     * ahead of the filters would move every initializer of that kind, those of the application too, ahead of them.
     */
    @PackageScope
    static class Registration extends FilterRegistrationBean<JettyExceptionFilter> {

        private static final String JETTY_PACKAGE = 'org.eclipse.jetty.'

        private final ObjectProvider<ServletContext> servletContext

        Registration(ObjectProvider<ServletContext> servletContext) {
            super(new JettyExceptionFilter())
            this.servletContext = servletContext
            name = 'grailsJettyExceptionFilter'
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC)
            order = Ordered.HIGHEST_PRECEDENCE
        }

        /**
         * Enabled on Jetty only. Spring Boot provides the servlet context as a bean before it registers the filters.
         */
        @Override
        boolean isEnabled() {
            super.enabled && servletContext.ifUnique?.class?.name?.startsWith(JETTY_PACKAGE)
        }
    }
}
