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

import java.util.concurrent.ConcurrentHashMap

import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletRequestWrapper
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper

import org.grails.web.util.GrailsApplicationAttributes
import org.grails.web.util.WebUtils

/**
 * The request a task started during a web request is given: a wrapper of the request the task was started during
 * that calls it until the request completes, and then throws an {@link IllegalStateException} on every call.
 *
 * <p>While the request is live, {@link #getRequest()} is the request itself, so unwrapping the task's request, as
 * {@code org.springframework.web.util.WebUtils.getNativeRequest} does, finds what it wraps. Once the request has
 * completed, the wrapper no longer holds it, since the container recycles it for the requests that follow.</p>
 */
@PackageScope
@CompileStatic
class TaskRequest extends HttpServletRequestWrapper {

    // What a view keeps on the request as it renders, which belongs to the thread rendering it, so a task keeps
    // its own: the web request's out, the page scope, and what GSP, JSP and the layouts keep for the tags the view
    // calls. The names of the modules grails-async does not depend on are written out
    private static final Set<String> OWN = Set.of(
            GrailsApplicationAttributes.OUT,
            GrailsApplicationAttributes.PAGE_SCOPE,
            // GSP's output stack, which a tag's out writes through
            'org.grails.web.encoder.OUTPUT_ENCODING_STACK',
            // The JSP page context, for JSP tags in GSP
            'jakarta.servlet.jsp.jspPageContext',
            // The writers a layout tag captures into
            'be.ixor.grails.gsptaglib.WRITER_STACK',
            // The page a layout captures the head and body of
            'org.apache.grails.web.layout.EmbeddedGrailsLayoutView.GSP_GRAILS_LAYOUT_PAGE',
            WebUtils.SITEMESH2_PAGE_ATTRIBUTE,
            'org.grails.plugins.sitemesh3.Sitemesh3CapturedPage')

    private final TaskGuard guard

    // The task's own values of those
    private final Map<String, Object> own = new ConcurrentHashMap<>()

    // The thread running the task inline, on the thread rendering the request, such as under a caller-runs
    // executor: there what the view keeps is the task's too
    private volatile Thread renderingThread

    @PackageScope
    final TaskRequestLifecycle lifecycle

    @PackageScope
    TaskRequest(HttpServletRequest live, TaskRequestLifecycle lifecycle) {
        this(TaskGuard.of(lifecycle, live, 'request'), lifecycle)
    }

    private TaskRequest(TaskGuard guard, TaskRequestLifecycle lifecycle) {
        super(guard.proxy(HttpServletRequest))
        this.guard = guard
        this.lifecycle = lifecycle
    }

    /**
     * @return the request the task was started during while it is live, or, once it has completed, an object
     *         that throws an {@link IllegalStateException} on every call
     */
    @Override
    ServletRequest getRequest() {
        Object live = guard?.live
        return live != null ? (ServletRequest) live : super.getRequest()
    }

    /**
     * Calls the given request from now on, as a container does when it wraps the request for a forward and
     * unwraps it after.
     *
     * @param request the request
     * @throws IllegalStateException once the request has completed
     */
    @Override
    void setRequest(ServletRequest request) {
        if (guard == null) {
            super.setRequest(request)
            return
        }
        if (request == null) {
            throw new IllegalArgumentException('Request cannot be null')
        }
        guard.replace(request)
    }

    /**
     * The request's attribute, except those that belong to the thread processing the request: the web request it
     * is bound to, which a task finds its own of through {@code GrailsWebRequest.lookup()}, and what a view keeps
     * as it renders, such as the writer it renders through as the web request's out, its page scope and its
     * layout, which a task does not share. The task's out is then its response's writer, unless it sets one of its
     * own, which only it sees.
     */
    @Override
    Object getAttribute(String name) {
        if (name == GrailsApplicationAttributes.WEB_REQUEST) {
            return null
        }
        if (OWN.contains(name) && !rendering) {
            lifecycle.check(this, 'request')
            return own.get(name)
        }
        return super.getAttribute(name)
    }

    @Override
    Enumeration<String> getAttributeNames() {
        List<String> names = Collections.list(super.attributeNames)
        names.remove(GrailsApplicationAttributes.WEB_REQUEST)
        if (!rendering) {
            names.removeAll(OWN)
            names.addAll(own.keySet())
        }
        return Collections.enumeration(names)
    }

    /**
     * Sets the request's attribute, except the web request the request is bound to, which a task does not replace,
     * and what a view keeps as it renders, which the task keeps for itself.
     */
    @Override
    void setAttribute(String name, Object value) {
        if (name == GrailsApplicationAttributes.WEB_REQUEST) {
            return
        }
        if (OWN.contains(name) && !rendering) {
            lifecycle.check(this, 'request')
            if (value == null) {
                own.remove(name)
            }
            else {
                own.put(name, value)
            }
            return
        }
        super.setAttribute(name, value)
    }

    @Override
    void removeAttribute(String name) {
        if (name == GrailsApplicationAttributes.WEB_REQUEST) {
            return
        }
        if (OWN.contains(name) && !rendering) {
            lifecycle.check(this, 'request')
            own.remove(name)
            return
        }
        super.removeAttribute(name)
    }

    /**
     * Runs the task inline, on the thread rendering the request, which shares what the view keeps as it renders.
     *
     * @param task the task
     */
    @PackageScope
    void runRendering(Runnable task) {
        Thread previous = renderingThread
        renderingThread = Thread.currentThread()
        try {
            task.run()
        }
        finally {
            renderingThread = previous
        }
    }

    /**
     * @return whether the task runs inline, on the thread rendering the request, right now
     */
    @PackageScope
    boolean isRendering() {
        return Thread.currentThread().is(renderingThread)
    }

    @Override
    boolean isWrapperFor(ServletRequest wrapped) {
        ServletRequest request = getRequest()
        return request.is(wrapped) || (request instanceof ServletRequestWrapper && ((ServletRequestWrapper) request).isWrapperFor(wrapped))
    }

    @Override
    boolean isWrapperFor(Class<?> wrappedType) {
        if (!ServletRequest.isAssignableFrom(wrappedType)) {
            throw new IllegalArgumentException("Given class ${wrappedType.name} not a subinterface of ${ServletRequest.name}")
        }
        ServletRequest request = getRequest()
        return wrappedType.isInstance(request) ||
                (request instanceof ServletRequestWrapper && ((ServletRequestWrapper) request).isWrapperFor(wrappedType))
    }
}
