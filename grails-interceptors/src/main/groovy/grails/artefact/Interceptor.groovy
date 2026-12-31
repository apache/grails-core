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
package grails.artefact

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.regex.Pattern

import groovy.transform.CompileStatic
import groovy.transform.Generated

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.core.Ordered
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.util.UrlPathHelper

import grails.artefact.controller.support.RequestForwarder
import grails.artefact.controller.support.ResponseRedirector
import grails.artefact.controller.support.ResponseRenderer
import grails.interceptors.Matcher
import grails.util.GrailsNameUtils
import grails.web.api.ServletAttributes
import grails.web.api.WebAttributes
import grails.web.databinding.DataBinder
import grails.web.mapping.UrlMappingInfo
import org.grails.plugins.web.controllers.metaclass.RenderDynamicMethod
import org.grails.plugins.web.interceptors.GrailsInterceptorHandlerInterceptorAdapter
import org.grails.plugins.web.interceptors.InterceptorArtefactHandler
import org.grails.plugins.web.interceptors.UrlMappingMatcher
import org.grails.web.mapping.mvc.UrlMappingsHandlerMapping
import org.grails.web.servlet.mvc.exceptions.ControllerExecutionException
import org.grails.web.servlet.view.CompositeViewResolver
import org.grails.web.util.GrailsApplicationAttributes

/**
 * An interceptor can be used to intercept requests to controllers and URIs
 *
 * They replace the notion of filters from earlier versions of Grails, prior to Grails 3.0
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@CompileStatic
trait Interceptor implements ResponseRenderer, ResponseRedirector, RequestForwarder, DataBinder, WebAttributes, ServletAttributes, Ordered {

    /**
     * The order the interceptor should execute in
     */
    private int order = 0

    /**
     * The matchers defined by this interceptor
     */
    private final Collection<Matcher> matchers = new ConcurrentLinkedQueue<>()

    /**
     * @return Whether the current interceptor does match
     */
    @Generated
    boolean doesMatch() {
        doesMatch(request)
    }
    /**
     * Whether this interceptor matches the given request.
     *
     * <p>URI matchers see the same path that URL mappings route on, resolved with the same {@link UrlPathHelper}
     * call: path parameters ({@code ;name=value}) are removed per segment before percent-decoding, as Jakarta
     * Servlet 6.0 section 3.5.2 requires of containers, so an encoded semicolon ({@code %3B}) stays a literal
     * character (RFC 3986 section 2.2); the path is decoded exactly once (RFC 3986 section 2.4); and the context
     * path is stripped. Two points follow Spring, and therefore dispatch, rather than the URI specification: the
     * context path is compared case-insensitively although RFC 3986 section 6.2.2.1 defines paths as case-sensitive,
     * and during a {@code RequestDispatcher} include the included path is matched, which is also the path the
     * include is dispatched on. A matcher that disagreed with dispatch on either point would let a request reach a
     * controller without its interceptors, so dispatch wins.
     *
     * <p>The path is canonicalized at most once per call and passed to every {@link Matcher} that reads it; where no
     * matcher of this interceptor has a URI pattern, it is not resolved. A request whose URI contains an illegal percent
     * escape, which a Servlet 6.0 container rejects with 400 before dispatch, is matched undecoded rather than failing.
     *
     * @param request The request to match
     * @return Whether the current interceptor does match
     */
    @Generated
    boolean doesMatch(HttpServletRequest request) {
        Collection<Matcher> allMatchers = matchers
        if (allMatchers.isEmpty()) {
            // default to map just the controller by convention
            def matcher = new UrlMappingMatcher(this)
            matcher.matches(controller: Pattern.compile(GrailsNameUtils.getLogicalPropertyName(getClass().simpleName, InterceptorArtefactHandler.TYPE)))
            allMatchers << matcher
        }

        String uri = null
        String contextPath = request.contextPath
        String method = request.method
        UrlMappingInfo grailsMappingInfo = (UrlMappingInfo) request.getAttribute(UrlMappingsHandlerMapping.MATCHED_REQUEST)

        for (Matcher matcher in allMatchers) {
            if (uri == null && (!(matcher instanceof UrlMappingMatcher) || ((UrlMappingMatcher) matcher).uriRequired)) {
                try {
                    uri = UrlPathHelper.defaultInstance.getPathWithinApplication(request)
                } catch (IllegalArgumentException ignored) {
                    // illegal percent escape: match the undecoded path rather than fail
                    UrlPathHelper rawPathHelper = new UrlPathHelper()
                    rawPathHelper.urlDecode = false
                    uri = rawPathHelper.getPathWithinApplication(request)
                }
            }
            if (matcher.doesMatch(uri, grailsMappingInfo, method, contextPath)) {
                return true
            }
        }
        return false
    }

    /**
     * Matches all requests
     */
    @Generated
    Matcher matchAll() {
        def matcher = new UrlMappingMatcher(this)
        matcher.matchAll()
        matchers << matcher
        return matcher
    }

    /**
     * Returns the model of the current request.
     *
     * <p>If the action produced a {@link ModelAndView}, its model is returned. Otherwise, if the action called
     * {@code render(template: ..., model: ...)}, the map passed as {@code model} is returned. The template has
     * already been rendered at that point, so changes to the map do not affect the response.
     *
     * @return The current model, or {@code null} if there is none
     */
    @Generated
    Map<String, Object> getModel() {
        def modelAndView = (ModelAndView) currentRequestAttributes().getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, 0)
        if (modelAndView != null) {
            return modelAndView.modelMap
        }
        // Fallback: when render template: ..., model: ... is used, the model is stored in TEMPLATE_MODEL
        return (Map<String, Object>) currentRequestAttributes().getAttribute(GrailsApplicationAttributes.TEMPLATE_MODEL, 0)
    }

    /**
     * Sets the model
     *
     * @param model The model to set
     */
    @Generated
    void setModel(Map<String, Object> model) {
        def request = currentRequestAttributes()
        def modelAndView = (ModelAndView) request.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, 0)
        if (modelAndView == null) {
            modelAndView = new ModelAndView()
            request.setAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, modelAndView, 0)
        }
        modelAndView.getModel().putAll(model)
    }

    /**
     * @return The current view
     */
    @Generated
    String getView() {
        def modelAndView = (ModelAndView) currentRequestAttributes().getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, 0)
        return modelAndView?.viewName
    }

    /**
     * Sets the view name
     *
     * @param view The name of the view
     */
    @Generated
    void setView(String view) {
        def request = currentRequestAttributes()
        def modelAndView = (ModelAndView) request.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, 0)
        if (modelAndView == null) {
            modelAndView = new ModelAndView()
            request.setAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, modelAndView, 0)
        }
        modelAndView.viewName = view
    }

    /**
     * Obtains the ModelAndView for the currently executing controller
     *
     * @return The ModelAndView
     */
    @Generated
    ModelAndView getModelAndView() {
        (ModelAndView) currentRequestAttributes().getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, 0)
    }

    /**
     * Sets the ModelAndView of the current controller
     *
     * @param mav The ModelAndView
     */
    @Generated
    void setModelAndView(ModelAndView mav) {
        currentRequestAttributes().setAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW, mav, 0)
    }

    /**
     * Obtains the exception or error thrown while the request was processed
     *
     * @return The {@link Exception} or {@link Error}, or null if none was thrown
     */
    @Generated
    Throwable getThrowable() {
        def request = currentRequestAttributes()

        (Throwable) request.getAttribute(Matcher.THROWABLE, 0)
    }

    /**
     * Used to define a match. Example: match(controller:'book', action:'*')
     *
     * @param arguments The match arguments
     */
    @Generated
    Matcher match(Map arguments) {
        def matcher = new UrlMappingMatcher(this)
        matcher.matches(arguments)
        matchers << matcher
        return matcher
    }

    /**
     * Executed before a matched action
     *
     * @return Whether the action should continue and execute
     */
    @Generated
    boolean before() { true }

    /**
     * Executed after the action executes but prior to view rendering
     *
     * @return True if view rendering should continue, false otherwise
     */
    @Generated
    boolean after() { true }

    /**
     * Executed after view rendering completes
     *
     * @param t The exception instance if an exception was thrown, null otherwise
     */
    @Generated
    void afterView() {}

    /**
     * Sets a response header for the given name and value
     *
     * @param headerName The header name
     * @param headerValue The header value
     */
    @Generated
    void header(String headerName, headerValue) {
        if (headerValue != null) {
            final HttpServletResponse response = getResponse()
            response?.setHeader(headerName, headerValue.toString())
        }
    }

    /**
     * Overridden render method that renders the view directly inside before()
     *
     * @param argMap
     */
    @Generated
    void render(Map argMap) {
        boolean isRenderView = argMap.containsKey(RenderDynamicMethod.ARGUMENT_VIEW)
        if (isRenderView) {
            def req = request
            def previous = (ModelAndView) req.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW)
            req.setAttribute(GrailsInterceptorHandlerInterceptorAdapter.INTERCEPTOR_RENDERED_VIEW, true)
            ResponseRenderer.super.render(argMap)
            def mav = (ModelAndView) req.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW)
            if (mav != null) {
                def view = applicationContext.getBean(CompositeViewResolver.BEAN_NAME, CompositeViewResolver).resolveView(mav.viewName, request.getLocale())
                if (view != null) {
                    def resp = response
                    view.render(mav.model, req, resp)
                    mav.clear()
                    previous?.clear()
                } else {
                    throw new ControllerExecutionException("No view found for name [$mav.viewName]")
                }
            }
        } else {
            ResponseRenderer.super.render(argMap)
        }
    }

    /**
     * The order the interceptor should execute in
     */
    @Generated
    int getOrder() {
        return order
    }

    /**
     * The order the interceptor should execute in
     */
    @Generated
    void setOrder(int order) {
        this.order = order
    }

    /**
     * The matchers defined by this interceptor
     */
    @Generated
    Collection<Matcher> getMatchers() {
        return matchers
    }
}
