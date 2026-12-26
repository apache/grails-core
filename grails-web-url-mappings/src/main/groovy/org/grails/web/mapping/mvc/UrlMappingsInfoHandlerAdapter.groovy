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
package org.grails.web.mapping.mvc

import java.util.concurrent.ConcurrentHashMap

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationContextAware
import org.springframework.web.context.request.async.WebAsyncManager
import org.springframework.web.context.request.async.WebAsyncUtils
import org.springframework.web.servlet.HandlerAdapter
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.view.InternalResourceView

import grails.core.GrailsControllerClass
import grails.util.Environment
import grails.web.mapping.LinkGenerator
import grails.web.mapping.ResponseRedirector
import grails.web.mapping.UrlMappingInfo
import grails.web.mvc.FlashScope
import org.grails.web.servlet.mvc.ActionResultTransformer
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes
import org.grails.web.util.WebUtils

/**
 * A {@link HandlerAdapter} that takes a matched {@link UrlMappingInfo} and executes the underlying controller producing an appropriate model
 *
 * @author Graeme Rocher
 * @since 3.0
 */
@Slf4j
@CompileStatic
class UrlMappingsInfoHandlerAdapter implements HandlerAdapter, ApplicationContextAware {

    ApplicationContext applicationContext

    protected Collection<ActionResultTransformer> actionResultTransformers = Collections.emptyList()
    protected Map<String, Object> controllerCache = new ConcurrentHashMap<>()
    protected ResponseRedirector redirector
    protected ObservationRegistry observationRegistry = ObservationRegistry.NOOP
    protected ActionReturnValues actionReturnValues

    void setApplicationContext(ApplicationContext applicationContext) {
        this.actionResultTransformers = applicationContext.getBeansOfType(ActionResultTransformer).values()
        this.applicationContext = applicationContext
        this.redirector = new ResponseRedirector(applicationContext.getBean(LinkGenerator))
        this.observationRegistry = applicationContext.getBeanProvider(ObservationRegistry)
                .getIfAvailable({ -> ObservationRegistry.NOOP })
        this.actionReturnValues = new ActionReturnValues(applicationContext)
    }

    @Override
    boolean supports(Object handler) { handler instanceof UrlMappingInfo }

    @Override
    ModelAndView handle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {

        UrlMappingInfo info = (UrlMappingInfo) handler

        GrailsWebRequest webRequest = GrailsWebRequest.lookup(request)

        // the dispatch that returns the result of asynchronous processing, not a forward or include made during it,
        // which carries the same request attributes
        boolean isAsyncRequest = request.dispatcherType == DispatcherType.ASYNC && !WebUtils.isError(request)
        if (isAsyncRequest) {
            Object modelAndView = request.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW)
            if (modelAndView instanceof ModelAndView resolvedModelAndView) {
                return resolvedModelAndView
            }
            WebAsyncManager asyncManager = WebAsyncUtils.getAsyncManager(request)
            if (asyncManager.hasConcurrentResult()) {
                Object asyncResult = asyncManager.concurrentResult
                asyncManager.clearConcurrentResult()
                if (asyncResult instanceof Exception exception) {
                    throw exception
                }
                if (asyncResult instanceof Throwable failure) {
                    throw new IllegalStateException('Asynchronous controller action failed', failure)
                }
                if (asyncResult instanceof ModelAndView resolvedModelAndView) {
                    return resolvedModelAndView
                }
                if (asyncResult != null && actionReturnValues != null && ActionReturnValues.isAsync(request)) {
                    // the value a CompletableFuture or a DeferredResult an action returned completed with
                    return actionReturnValues.writeAsync(asyncResult, request, response)
                }
            }
        }
        else {
            if (info instanceof GrailsControllerUrlMappingInfo) {
                GrailsControllerUrlMappingInfo controllerUrlMappingInfo = (GrailsControllerUrlMappingInfo) info
                GrailsControllerClass controllerClass = controllerUrlMappingInfo.controllerClass
                Object controller

                def fullName = controllerClass.fullName
                if (controllerClass.isSingleton()) {
                    controller = controllerCache.get(fullName)
                    if (controller == null) {
                        controller = applicationContext ? applicationContext.getBean(fullName) : controllerClass.newInstance()
                        if (!Environment.isReloadingAgentEnabled()) {
                            // don't cache when reloading active
                            controllerCache.put(fullName, controller)
                        }
                    }
                }
                else {
                    controller = applicationContext ? applicationContext.getBean(fullName) : controllerClass.newInstance()
                }

                def action = controllerUrlMappingInfo.actionName ?: controllerClass.defaultAction
                if (!webRequest.actionName) {
                    webRequest.actionName = action
                }
                webRequest.controllerNamespace = controllerClass.namespace
                request.setAttribute(GrailsApplicationAttributes.CONTROLLER, controller)
                // Names the controller as AbstractGrailsControllerUrlMappings does when it registers one. The Gradle
                // plugin's traceNativeMetadata reads both messages to say which actions a trace did not run.
                log.debug('Invoking controller: namespace={}, name={}, plugin={}, action=[{}]', controllerClass.namespace, controllerClass.logicalPropertyName, ControllerOwner.pluginOf(controllerClass), action)
                Object result = null
                def obsRegistry = this.observationRegistry
                if (obsRegistry == null || obsRegistry.isNoop()) {
                    result = controllerClass.invoke(controller, action)
                }
                else {
                    // scope open across invoke so the action's DB/cache spans nest under this span
                    def controllerName = controllerClass.logicalPropertyName ?: 'unknown'
                    def observation = Observation.createNotStarted('grails.controller', obsRegistry)
                            .contextualName('grails.controller ' + controllerName)
                            .lowCardinalityKeyValue('grails.controller', controllerName)
                            .lowCardinalityKeyValue('grails.action', action ? action.toString() : 'unknown')
                            .start()
                    def observationScope = observation.openScope()
                    try {
                        result = controllerClass.invoke(controller, action)
                    }
                    catch (Throwable t) {
                        observation.error(t)
                        throw t
                    }
                    finally {
                        observationScope.close()
                        observation.stop()
                    }
                }

                if (actionResultTransformers) {
                    for (transformer in actionResultTransformers) {
                        result = transformer.transformActionResult(webRequest, action, result)
                    }
                }

                def modelAndView = request.getAttribute(GrailsApplicationAttributes.MODEL_AND_VIEW)
                String methodName = controllerClass.actionUriToViewName(action)
                if (modelAndView instanceof ModelAndView) {
                    return (ModelAndView) modelAndView
                }
                else if (actionReturnValues?.isBody(result, controller, methodName, webRequest)) {
                    // a ResponseEntity, a ProblemDetail or the value of an action annotated @ResponseBody, which
                    // Spring MVC writes as the response
                    return actionReturnValues.write(result, controller, methodName, request, response)
                }
                else if (result instanceof Map) {
                    String viewName = controllerClass.actionUriToViewName(action)
                    def finalModel = new LinkedHashMap<String, Object>()
                    def flashScope = webRequest.getFlashScope()
                    if (!flashScope.isEmpty()) {
                        def chainModel = flashScope.get(FlashScope.CHAIN_MODEL)
                        if (chainModel instanceof Map) {
                            finalModel.putAll((Map) chainModel)
                        }
                    }
                    finalModel.putAll((Map) result)

                    return new ModelAndView(viewName, finalModel)
                }
                else if (result instanceof ModelAndView) {
                    return (ModelAndView) result
                } else if (result == null &&
                          webRequest.renderView) {
                    return new ModelAndView(controllerClass.actionUriToViewName(action))
                }
            }
            else if (info.viewName) {
                return new ModelAndView(info.viewName)
            }
            else if (info.redirectInfo) {
                def i = info.redirectInfo
                if (i instanceof Map) {
                    redirector?.redirect((Map) i)
                }
                else {
                    redirector?.redirect(uri: i.toString())
                }
            } else if (info.getURI()) {
                return new ModelAndView(new InternalResourceView(info.getURI()))
            }
        }
        return null
    }

}
