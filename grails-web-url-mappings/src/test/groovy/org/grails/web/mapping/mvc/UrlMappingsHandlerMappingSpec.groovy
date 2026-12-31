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

import java.sql.SQLException

import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import grails.artefact.Artefact
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.util.GrailsWebMockUtil
import grails.web.Action
import grails.web.HyphenatedUrlConverter
import grails.web.mapping.AbstractUrlMappingsSpec
import grails.web.mapping.UrlMapping
import grails.web.mapping.UrlMappingInfo
import grails.web.mapping.UrlMappingsHolder
import grails.web.mime.MimeType
import grails.web.mime.MimeTypeResolver
import org.grails.web.errors.GrailsWrappedRuntimeException
import org.grails.web.mapping.DefaultUrlMappingData
import org.grails.web.mapping.DefaultUrlMappingInfo
import org.grails.web.mapping.DefaultUrlMappingsHolder
import org.grails.web.mapping.ForwardUrlMappingInfo
import org.grails.web.mapping.RegexUrlMapping
import org.grails.web.mime.DefaultMimeTypeResolver
import org.grails.web.mime.HttpServletResponseExtension
import org.grails.web.util.GrailsApplicationAttributes
import org.grails.web.util.WebUtils
import org.springframework.http.server.observation.ServerRequestObservationContext
import org.springframework.mock.web.MockMultipartHttpServletRequest
import org.springframework.ui.ModelMap
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.WebRequest
import org.springframework.web.context.request.WebRequestInterceptor
import org.springframework.web.context.support.StaticWebApplicationContext
import org.springframework.web.filter.ServerHttpObservationFilter
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.handler.WebRequestHandlerInterceptorAdapter
import org.springframework.web.servlet.view.InternalResourceView
import spock.lang.Issue

/**
 * Created by graemerocher on 26/05/14.
 */
class UrlMappingsHandlerMappingSpec extends AbstractUrlMappingsSpec {

    void "Test that matched request is removed after completion"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = getUrlMappingsHolder {
            "/foo/bar"(controller: "foo", action: "bar")
        }
        def handlerMapping = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, holder))
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.setRequestURI('/foo/bar')

        when:
        def handlerChain = handlerMapping.getHandler(request)

        then:
        request.getAttribute(UrlMappingsHandlerMapping.MATCHED_REQUEST) != null

        when:
        handlerChain.interceptorList.each { interceptor ->
            assert interceptor.preHandle(request, webRequest.response, handlerChain.handler)
        }
        handlerChain.interceptorList.reverseEach { interceptor ->
            interceptor.afterCompletion(request, webRequest.response, handlerChain.handler, null)
        }

        then:
        request.getAttribute(UrlMappingsHandlerMapping.MATCHED_REQUEST) == null
    }

    void "Test that when a request coming from a 404 forward is matched the correct action is executed"() {
        given:"A URL mapping definition that has a 404 mapping"
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = getUrlMappingsHolder {
            "/foo/bar"(controller:"foo", action:"bar")
            "/foo/error"(controller:"foo", action:"error")
            "404"(controller: "foo", action:"notFound")
        }

        holder = new GrailsControllerUrlMappings(grailsApplication, holder)
        def handler = new UrlMappingsHandlerMapping(holder)

        when:"A request that contains a 404 error status code is handled"
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.renderView = true
        def request = webRequest.request
        request.setRequestURI("/foo/notThere")
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, "404")
        def handlerChain = handler.getHandler(request)

        then:"The handler chain is not null"
        handlerChain != null

        when:"A HandlerAdapter is used"
        def handlerAdapter = new UrlMappingsInfoHandlerAdapter()
        def result = handlerAdapter.handle(request, webRequest.response, handlerChain.handler)

        then:"The controller action that is mapped to the 404 handler is executed"
        webRequest.response.contentAsString == 'Not Found'
    }

    void "a mapping for an exception is found for #what"() {
        given:
        def holder = getUrlMappingsHolder {
            "500"(controller: 'errors', action: 'ioFailure', exception: IOException)
            "500"(controller: 'errors', action: 'illegalArgument', exception: IllegalArgumentException)
            "500"(controller: 'errors', action: 'anyFailure')
        }
        def handler = new UrlMappingsHandlerMapping(holder)
        def webContext = new StaticWebApplicationContext()
        webContext.beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, new DefaultGrailsApplication())
        webContext.refresh()
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, webContext)
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, '500')
        request.setAttribute(WebUtils.ERROR_EXCEPTION_ATTRIBUTE,
                wrapped ? new GrailsWrappedRuntimeException(request.servletContext, thrown) : thrown)

        when:
        def info = handler.getHandler(request).handler

        then:
        info.actionName == action

        cleanup:
        webContext.close()

        where:
        what                                                     | wrapped | thrown                                                                           | action
        'the exception an error handler is forwarded for'        | true    | new IOException('thrown', new IllegalStateException('its own cause'))            | 'ioFailure'
        'the exception the container reports'                    | false   | new IOException('thrown', new IllegalStateException('its own cause'))            | 'ioFailure'
        'the root cause an error handler is forwarded for'       | true    | new IllegalStateException('thrown', new IOException('the root cause'))           | 'ioFailure'
        'the root cause the container reports'                   | false   | new IllegalStateException('thrown', new IOException('the root cause'))           | 'ioFailure'
        'the exception first, where its root cause has one'      | true    | new IllegalArgumentException('thrown', new IOException('the root cause'))        | 'illegalArgument'
        'neither, which leaves the mapping without an exception' | true    | new IllegalStateException('thrown', new UnsupportedOperationException('no map')) | 'anyFailure'
    }

    void "where several mappings match the exception, the one declared last answers, which keeps #how"() {
        given:
        def holder = getUrlMappingsHolder(mappings)
        def handler = new UrlMappingsHandlerMapping(holder)
        def webContext = new StaticWebApplicationContext()
        webContext.beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, new DefaultGrailsApplication())
        webContext.refresh()
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, webContext)
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, '500')
        request.setAttribute(WebUtils.ERROR_EXCEPTION_ATTRIBUTE, new GrailsWrappedRuntimeException(request.servletContext,
                new DataLayerException(new SQLException('the root cause'))))

        when:
        def info = handler.getHandler(request).handler

        then:
        info.actionName == action

        cleanup:
        webContext.close()

        where:
        how                                                         | action     | mappings
        'the mapping for the exception ahead of its root cause'     | 'runtime'  | {
            "500"(controller: 'errors', action: 'database', exception: SQLException)
            "500"(controller: 'errors', action: 'runtime', exception: RuntimeException)
        }
        'a mapping declared before a broader one from answering'    | 'runtime'  | {
            "500"(controller: 'errors', action: 'database', exception: SQLException)
            "500"(controller: 'errors', action: 'database', exception: DataLayerException)
            "500"(controller: 'errors', action: 'runtime', exception: RuntimeException)
        }
        'the workaround the upgrade guide gives working'            | 'database' | {
            "500"(controller: 'errors', action: 'database', exception: SQLException)
            "500"(controller: 'errors', action: 'runtime', exception: RuntimeException)
            "500"(controller: 'errors', action: 'database', exception: DataLayerException)
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/10149')
    void "Test that when an include request from within a 404 forward is matched"() {
        given:"A URL mapping definition that has a 404 mapping"
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = getUrlMappingsHolder {
            "/foo/bar"(controller:"foo", action:"bar")
            "/foo/error"(controller:"foo", action:"error")
            "404"(controller: "foo", action:"notFound")
        }

        holder = new GrailsControllerUrlMappings(grailsApplication, holder)
        def handler = new UrlMappingsHandlerMapping(holder)

        when:"A request arrives that is an include within a 404 forward request"
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.renderView = true
        def request = webRequest.request
        request.setRequestURI("/foo/notThere")
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, "404")
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, "/foo/bar")
        def handlerChain = handler.getHandler(request)

        then:"The handler chain is not null"
        handlerChain != null

        when:"A HandlerAdapter is used"
        def handlerAdapter = new UrlMappingsInfoHandlerAdapter()
        def result = handlerAdapter.handle(request, webRequest.response, handlerChain.handler)

        then:"The correct action was executed to handle the include"
        result.viewName == 'bar'
        result.model == [foo:'bar']

    }

    void "Test that a matched URL returns a URLMappingInfo"() {

        given:
            def grailsApplication = new DefaultGrailsApplication(FooController)
            grailsApplication.initialise()
            def holder = getUrlMappingsHolder {
                "/foo/bar"(controller:"foo", action:"bar")
                "/foo/error"(controller:"foo", action:"error")
            }

            holder = new GrailsControllerUrlMappings(grailsApplication, holder)
            def handler = new UrlMappingsHandlerMapping(holder)

        when:"A URI is matched"

            def webRequest = GrailsWebMockUtil.bindMockWebRequest()
            webRequest.renderView = true
            def request = webRequest.request
            request.setRequestURI("/foo/bar")
            def handlerChain = handler.getHandler(request)

        then:"A handlerChain is created"
            handlerChain != null

        when:"A HandlerAdapter is used"
            def handlerAdapter = new UrlMappingsInfoHandlerAdapter()
            def result = handlerAdapter.handle(request, webRequest.response, handlerChain.handler)

        then:"The model and view is correct"
            result.viewName == 'bar'
            result.model == [foo:'bar']

        when:"A status is set on the response"
        request.setRequestURI("/foo/error")
        request.removeAttribute(UrlMappingsHandlerMapping.MATCHED_REQUEST)
        handlerChain = handler.getHandler(request)
        result = handlerAdapter.handle(request, webRequest.response, handlerChain.handler)

        then:"The result is null"
        result == null

    }

    void "Test that a matched URL returns a URLMappingInfo when result == null from controller"() {

        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = getUrlMappingsHolder {
            "/foo/foo-bar"(controller:"foo", action:"foo-bar")
            "/foo/error"(controller:"foo", action:"error")
        }
        def urlConverter = new HyphenatedUrlConverter()
        holder = new GrailsControllerUrlMappings(grailsApplication, holder, urlConverter)
        def handler = new UrlMappingsHandlerMapping(holder)

        when:"A URI is matched"

        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.renderView = true
        def request = webRequest.request
        request.setRequestURI("/foo/foo-bar")
        def handlerChain = handler.getHandler(request)

        then:"A handlerChain is created"
        handlerChain != null

        when:"A HandlerAdapter is used with a hyphenated url converter"
        def handlerAdapter = new UrlMappingsInfoHandlerAdapter()
        def result = handlerAdapter.handle(request, webRequest.response, handlerChain.handler)

        then:"The model and view is correct"
        result.viewName == 'fooBar'
        !result.model
    }

    void "Test that a matched URL returns a URLMappingInfo with controller with defaultAction"() {

        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = getUrlMappingsHolder {
            "/foo"(controller:"foo")
        }
        def urlConverter = new HyphenatedUrlConverter()
        holder = new GrailsControllerUrlMappings(grailsApplication, holder, urlConverter)
        def handler = new UrlMappingsHandlerMapping(holder)

        when:"A URI is matched"

        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.renderView = true
        def request = webRequest.request
        request.setRequestURI("/foo")
        def handlerChain = handler.getHandler(request)

        then:"A handlerChain is created"
        handlerChain != null

        when:"A HandlerAdapter is used with a hyphenated url converter"
        def handlerAdapter = new UrlMappingsInfoHandlerAdapter()
        def result = handlerAdapter.handle(request, webRequest.response, handlerChain.handler)

        then:"The model and view is correct"
        result.viewName == 'fooBar'
        !result.model
    }


    void "test modelAndView is returned for URI"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.renderView = true
        def request = webRequest.request
        def handlerAdapter = new UrlMappingsInfoHandlerAdapter()
        def result = handlerAdapter.handle(request, webRequest.response, new DefaultUrlMappingInfo("/index.html", new DefaultUrlMappingData("/"), grailsApplication))

        expect:
        result
        result.view instanceof InternalResourceView
        result.view.getUrl() == "/index.html"
    }

    void "the handler chain keeps WebRequestInterceptors first, then the route, and appends the error handling last"() {
        given: "a handler mapping with both a WebRequestInterceptor and an ordinary HandlerInterceptor"
        def handlerMapping = handlerMapping()
        def plainInterceptor = new HandlerInterceptor() {}
        def webRequestInterceptor = new WebRequestInterceptor() {
            void preHandle(WebRequest request) {}
            void postHandle(WebRequest request, ModelMap model) {}
            void afterCompletion(WebRequest request, Exception ex) {}
        }
        handlerMapping.setHandlerInterceptors([plainInterceptor] as HandlerInterceptor[])
        handlerMapping.setWebRequestInterceptors([webRequestInterceptor] as WebRequestInterceptor[])
        handlerMapping.setApplicationContext(new StaticWebApplicationContext())

        when:
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.request.setRequestURI("/foo/bar")
        def interceptors = handlerMapping.getHandler(webRequest.request).interceptorList

        then: "the WebRequestInterceptor is adapted and ordered first, ahead of ordinary interceptors"
        interceptors[0] instanceof WebRequestHandlerInterceptorAdapter
        interceptors.contains(plainInterceptor)

        and: "the route is set ahead of the ordinary interceptors, which can fail, and the error handling is last"
        interceptors[1].class.simpleName == 'ObservationRouteHandler'
        interceptors.indexOf(plainInterceptor) > 1
        interceptors[-1].class.simpleName == 'ErrorHandlingHandler'
        !interceptors.any { it.class.simpleName == 'HandledRequestHandler' }
    }

    void "where the handler mapping marks the requests it handles, the handled request is completed first in the chain, ahead of the WebRequestInterceptors"() {
        given:
        def handlerMapping = handlerMapping()
        handlerMapping.markHandledRequests = true
        def webRequestInterceptor = new WebRequestInterceptor() {
            void preHandle(WebRequest request) {}
            void postHandle(WebRequest request, ModelMap model) {}
            void afterCompletion(WebRequest request, Exception ex) {}
        }
        handlerMapping.setWebRequestInterceptors([webRequestInterceptor] as WebRequestInterceptor[])
        handlerMapping.setApplicationContext(new StaticWebApplicationContext())

        when:
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.request.setRequestURI("/foo/bar")
        def interceptors = handlerMapping.getHandler(webRequest.request).interceptorList

        then: "the first interceptor completes last, whichever interceptor stops the request"
        interceptors[0].class.simpleName == 'HandledRequestHandler'
        interceptors[1] instanceof WebRequestHandlerInterceptorAdapter
        interceptors[2].class.simpleName == 'ObservationRouteHandler'
        interceptors[-1].class.simpleName == 'ErrorHandlingHandler'
    }

    void "the Grails interceptors are shared rather than allocated per request"() {
        given:
        def handlerMapping = handlerMapping()
        handlerMapping.markHandledRequests = true
        handlerMapping.setApplicationContext(new StaticWebApplicationContext())

        when: "two separate requests are handled"
        def first = GrailsWebMockUtil.bindMockWebRequest()
        first.request.setRequestURI("/foo/bar")
        def firstChain = handlerMapping.getHandler(first.request).interceptorList
        RequestContextHolder.resetRequestAttributes()
        def second = GrailsWebMockUtil.bindMockWebRequest()
        second.request.setRequestURI("/foo/bar")
        def secondChain = handlerMapping.getHandler(second.request).interceptorList

        then: "both chains start and end with the very same interceptor instances"
        firstChain[0].is(secondChain[0])
        firstChain[-1].is(secondChain[-1])
        firstChain[-2].is(secondChain[-2])
    }

    private UrlMappingsHandlerMapping handlerMapping() {
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: "foo", action: "bar")
        })
        new UrlMappingsHandlerMapping(holder)
    }

    void "a request routed to an error handler keeps the route that failed on its observation"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
            "/handled"(controller: 'foo', action: 'fooBar')
            "500"(controller: 'foo', action: 'fooBar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.requestURI = '/foo/bar'
        def context = new ServerRequestObservationContext(request, webRequest.response)
        request.setAttribute(ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE, context)

        when: 'the action is routed'
        def chain = handler.getHandler(request)
        chain.interceptorList.each { it.preHandle(request, webRequest.response, chain.handler) }

        then:
        context.pathPattern == '/foo/bar'

        when: 'it failed, and its error handler is routed, as a forward to it is'
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, 500)
        chain = handler.getHandler(request)
        chain.handler.configure(webRequest)
        chain.interceptorList.each { it.preHandle(request, webRequest.response, chain.handler) }

        then: 'the error handler answers, and the route is still the one that failed'
        webRequest.actionName == 'fooBar'
        context.pathPattern == '/foo/bar'

        when: 'the error handler forwards, which takes the status code off the request and leaves the exception'
        request.removeAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE)
        request.setAttribute(WebUtils.ERROR_EXCEPTION_ATTRIBUTE, new IllegalStateException('failed'))
        request.requestURI = '/handled'
        chain = handler.getHandler(request)
        chain.interceptorList.each { it.preHandle(request, webRequest.response, chain.handler) }

        then:
        context.pathPattern == '/foo/bar'
    }

    void "the match of a dispatch answers for the async dispatch that follows it, and not for a #dispatch to another action"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
            "/other"(controller: 'foo', action: 'fooBar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.requestURI = '/foo/bar'
        def started = handler.getHandler(request).handler

        when: 'the action started async processing, and its result comes back on an async dispatch'
        request.dispatcherType = DispatcherType.ASYNC

        then:
        handler.getHandler(request).handler.is(started)

        when: 'the view of that result sends the request to another action'
        request.dispatcherType = dispatch
        request.requestURI = '/other'
        def info = handler.getHandler(request).handler

        then:
        info.actionName == 'fooBar'

        where:
        dispatch << [DispatcherType.FORWARD, DispatcherType.INCLUDE]
    }

    void "an include made for the error handler answers with it as a forward does, when the include was made for #made"() {
        given: 'an error handler with no URL of its own, as a status code mapping has'
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
            "500"(controller: 'foo', action: 'fooBar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        def errorHandler = holder.matchStatusCode(500)
        if (pageParameters) {
            // as the exception resolver passes it when the URL of the page carries parameters
            errorHandler = new DefaultUrlMappingInfo(errorHandler, pageParameters, grailsApplication)
        }

        when: 'it is included while the exception is resolved, under the URI built for it'
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, 500)
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/foo/fooBar')
        request.requestURI = '/foo/fooBar'
        request.setAttribute(UrlMappingsHandlerMapping.INCLUDED_MAPPING_INFO, errorHandler)
        def info = handler.getHandler(request).handler

        then: 'it answers with the controller of the error handler, and only that include does'
        info instanceof GrailsControllerUrlMappingInfo
        ((GrailsControllerUrlMappingInfo) info).controllerClass.clazz == FooController
        info.actionName == 'fooBar'
        request.getAttribute(UrlMappingsHandlerMapping.INCLUDED_MAPPING_INFO) == null
        handler.getHandler(request) == null

        where:
        made                                                | pageParameters
        'its mapping'                                       | [:]
        'its mapping with the parameters of the page\'s URL' | [slug: 'example']
    }

    void "an action an include runs sees the id of its mapping rather than the id of the page"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.currentRequest
        request.addParameter('id', '7')

        when: 'a page whose request has id 7 includes the action with id 9'
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/foo/bar')
        request.requestURI = '/foo/bar'
        request.setAttribute(UrlMappingsHandlerMapping.INCLUDED_MAPPING_INFO, new ForwardUrlMappingInfo(controller: 'foo', action: 'bar', id: '9'))
        handler.getHandler(request)

        then:
        webRequest.params.id == '9'
    }

    void "an include an error handler makes answers with the action it names rather than with the error handler"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
            "500"(controller: 'foo', action: 'fooBar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def request = GrailsWebMockUtil.bindMockWebRequest().request

        when: 'the error handler includes another action while the request still carries the error'
        request.setAttribute(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, 500)
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/foo/bar')
        request.requestURI = '/foo/bar'
        request.setAttribute(UrlMappingsHandlerMapping.INCLUDED_MAPPING_INFO, new ForwardUrlMappingInfo(controller: 'foo', action: 'bar'))
        def info = handler.getHandler(request).handler

        then: 'the include runs that action, not the error handler, which would include it again'
        info instanceof GrailsControllerUrlMappingInfo
        ((GrailsControllerUrlMappingInfo) info).controllerClass.clazz == FooController
        ((GrailsControllerUrlMappingInfo) info).info.actionName == 'bar'
    }

    void "an include made for #made answers with the action of its controller when no error is being handled"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
            "/foo/other"(controller: 'foo', action: 'fooBar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        def mapping = matched ? holder.match('/foo/other') : new ForwardUrlMappingInfo(controller: 'foo', action: action)

        when: 'it is included under a URI that maps to another action'
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/foo/bar')
        request.requestURI = '/foo/bar'
        request.setAttribute(UrlMappingsHandlerMapping.INCLUDED_MAPPING_INFO, mapping)
        def info = handler.getHandler(request).handler

        then: 'it answers with the action it was made for, on the controller that action belongs to'
        info instanceof GrailsControllerUrlMappingInfo
        ((GrailsControllerUrlMappingInfo) info).controllerClass.clazz == FooController
        ((GrailsControllerUrlMappingInfo) info).info.actionName == action
        request.getAttribute(UrlMappingsHandlerMapping.MATCHED_REQUEST).is(info)
        request.getAttribute(GrailsApplicationAttributes.GRAILS_CONTROLLER_CLASS).is(((GrailsControllerUrlMappingInfo) info).controllerClass)

        where:
        made                                           | matched | action
        'a mapping matched by its URI'                 | true    | 'fooBar'
        'a mapping built from a controller and action' | false   | 'fooBar'
        'a mapping built from a controller alone'      | false   | null
    }

    void "an include made for a view answers with that view when no error is being handled"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        def mapping = new ForwardUrlMappingInfo(view: '/foo/page')

        when:
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/foo/bar')
        request.requestURI = '/foo/bar'
        request.setAttribute(UrlMappingsHandlerMapping.INCLUDED_MAPPING_INFO, mapping)

        then:
        handler.getHandler(request).handler.is(mapping)
    }

    void "an action a page includes leaves the route of the page on its observation"() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def holder = new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            "/foo/bar"(controller: 'foo', action: 'bar')
            "/included"(controller: 'foo', action: 'fooBar')
        })
        def handler = new UrlMappingsHandlerMapping(holder)
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.requestURI = '/foo/bar'
        def context = new ServerRequestObservationContext(request, webRequest.response)
        request.setAttribute(ServerHttpObservationFilter.CURRENT_OBSERVATION_CONTEXT_ATTRIBUTE, context)
        def chain = handler.getHandler(request)
        chain.interceptorList.each { it.preHandle(request, webRequest.response, chain.handler) }

        when: 'the page includes another action'
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/included')
        request.requestURI = '/included'
        chain = handler.getHandler(request)
        chain.interceptorList.each { it.preHandle(request, webRequest.response, chain.handler) }

        then:
        context.pathPattern == '/foo/bar'
    }

    void 'by default, the mapping that handles a request is not set as its best matching handler, as before Grails 9'() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def handler = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }))
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.requestURI = '/foo/bar'

        when:
        def chain = handler.getHandler(request)

        then:
        chain.handler instanceof UrlMappingInfo
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) == null

        when: 'another handler mapping set it, and the URL mappings match nothing for the next dispatch'
        def earlier = new ForwardUrlMappingInfo(controllerName: 'foo')
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, earlier)
        request.requestURI = '/spring/endpoint'

        then: 'it is left as it is'
        handler.getHandler(request) == null
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE).is(earlier)
    }

    void 'the mapping that handles a request is its best matching handler, as a Spring MVC handler mapping sets it'() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def handler = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
            '/'(view: '/index')
        }))
        handler.markHandledRequests = true
        def request = GrailsWebMockUtil.bindMockWebRequest().request

        when: 'a request a controller mapping matches'
        request.requestURI = '/foo/bar'
        def chain = handler.getHandler(request)

        then:
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE).is(chain.handler)
        chain.handler instanceof GrailsControllerUrlMappingInfo

        when: 'a request a view mapping matches'
        request.removeAttribute(UrlMappingsHandlerMapping.MATCHED_REQUEST)
        request.requestURI = '/'
        chain = handler.getHandler(request)

        then:
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE).is(chain.handler)
        chain.handler.viewName == '/index'
    }

    void 'the mapping is no longer the best matching handler once its dispatch completes, #how'() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def handler = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }))
        handler.markHandledRequests = true
        boolean proceeds = proceed
        handler.setHandlerInterceptors([new HandlerInterceptor() {
            @Override
            boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object mapped) {
                proceeds
            }
        }] as HandlerInterceptor[])
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.requestURI = '/foo/bar'
        def chain = handler.getHandler(request)

        when: 'the dispatcher completes, in reverse, the interceptors that proceeded, and not one that stopped the request'
        def completed = chain.interceptorList.takeWhile { interceptor ->
            interceptor.preHandle(request, webRequest.response, chain.handler)
        }
        completed.reverseEach { interceptor -> interceptor.afterCompletion(request, webRequest.response, chain.handler, null) }

        then:
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) == null

        where:
        how                                           | proceed
        'after the action'                            | true
        'also where an interceptor stops the request' | false
    }

    void 'a dispatch another handler mapping handles meanwhile keeps the best matching handler it set'() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def handler = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }))
        handler.markHandledRequests = true
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        def request = webRequest.request
        request.requestURI = '/foo/bar'
        def chain = handler.getHandler(request)

        when: 'the action forwards to a handler of Spring MVC, which takes the attribute'
        def springHandler = new Object()
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, springHandler)
        chain.interceptorList.reverseEach { interceptor -> interceptor.afterCompletion(request, webRequest.response, chain.handler, null) }

        then:
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE).is(springHandler)
    }

    void 'a forward no mapping matches is no longer handled by the mapping of the dispatch that made it'() {
        given:
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def handler = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }))
        handler.markHandledRequests = true
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/bar'
        handler.getHandler(request)

        when: 'the action forwards to a URI that a handler mapping of Spring MVC, which comes later, handles'
        request.setAttribute(WebUtils.FORWARD_REQUEST_URI_ATTRIBUTE, '/foo/bar')
        request.requestURI = '/spring/endpoint'

        then:
        handler.getHandler(request) == null
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) == null
    }

    void 'a request no mapping matches keeps the best matching handler another handler mapping set'() {
        given:
        def handler = new UrlMappingsHandlerMapping(getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        })
        handler.markHandledRequests = true
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        def springHandler = new Object()
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, springHandler)
        request.requestURI = '/spring/endpoint'

        expect:
        handler.getHandler(request) == null
        request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE).is(springHandler)
    }

    void 'a request that accepts no configured type is matched on the version of its Accept-Version header alone'() {
        given: 'a resolver that resolves no type for the response, as Spring negotiation does for such a request'
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        def handler = new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }))
        handler.mimeTypeResolver = Stub(MimeTypeResolver) {
            resolveResponseMimeType(_) >> null
        }
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/bar'

        expect:
        handler.getHandler(request).handler.actionName == 'bar'
    }

    void 'the response MIME type is not negotiated to match a request where no mapping declares a version'() {
        given:
        def resolver = Mock(MimeTypeResolver)
        def handler = fooHandlerMapping {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }
        handler.mimeTypeResolver = resolver
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/bar'
        request.addHeader('Accept', 'application/json;v=2.0')

        when:
        def chain = handler.getHandler(request)

        then:
        0 * resolver._
        chain.handler.actionName == 'bar'
    }

    void 'a custom holder receives the Accept media type version for unversioned mappings (wrapped: #wrapped)'() {
        given:
        def holder = new DefaultUrlMappingsHolder([]) {
            String matchedVersion

            @Override
            UrlMappingInfo[] matchAll(String uri, String httpMethod, String version) {
                matchedVersion = version
                super.matchAll(uri, httpMethod, version)
            }
        }
        holder.addMappings {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }
        def handler = wrapped ? fooHandlerMapping(holder) : new UrlMappingsHandlerMapping(holder)
        handler.markHandledRequests = false
        handler.mimeTypeResolver = new DefaultMimeTypeResolver()
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/bar'
        request.addHeader('Accept', 'application/json;v=2.0')

        when:
        handler.getHandler(request)

        then:
        holder.matchedVersion == '2.0'

        where:
        wrapped << [false, true]
    }

    void 'the response MIME type is negotiated while matching #reason'() {
        given:
        def resolver = Mock(MimeTypeResolver)
        def handler = fooHandlerMapping {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }
        handler.mimeTypeResolver = resolver
        handler.markHandledRequests = markHandledRequests
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/bar'
        if (formatParameter) {
            request.addParameter('format', formatParameter)
        }
        if (formatAttribute) {
            request.setAttribute(GrailsApplicationAttributes.RESPONSE_FORMAT, formatAttribute)
        }

        when:
        handler.getHandler(request)

        then:
        1 * resolver.resolveResponseMimeType(_)

        where:
        reason                                             | formatParameter | formatAttribute | markHandledRequests
        'when the request names a format as a parameter'   | 'json'          | null            | false
        'when a format is already set for the response'    | null            | 'json'          | false
        'with the content negotiation of Spring MVC'       | null            | null            | true
    }

    void 'a format a filter puts in the params before routing is the format of the response'() {
        given: 'a request without a format of its own'
        def handler = fooHandlerMapping {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }
        handler.mimeTypeResolver = new DefaultMimeTypeResolver()
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.request.requestURI = '/foo/bar'
        webRequest.request.addHeader('Accept', 'application/xml')

        and: 'a filter that names one'
        webRequest.params.format = 'json'

        when:
        def chain = handler.getHandler(webRequest.request)

        then: 'matching reset the params, and the format still applies'
        chain.handler.actionName == 'bar'
        webRequest.params.format == null
        HttpServletResponseExtension.getFormat(webRequest.response) == 'json'
    }

    void 'a format field of a multipart request takes precedence over the extension of the URI'() {
        given:
        def handler = fooHandlerMapping {
            "/foo/bar(.$format)?"(controller: 'foo', action: 'bar')
        }
        handler.mimeTypeResolver = new DefaultMimeTypeResolver()
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.request.method = 'POST'
        webRequest.request.requestURI = '/foo/bar.xml'

        and: 'the multipart request the dispatcher resolved, whose fields the request itself does not have'
        def multipartRequest = new MockMultipartHttpServletRequest()
        multipartRequest.addParameter('format', 'json')
        webRequest.request.setAttribute(WebUtils.MULTIPART_HTTP_SERVLET_REQUEST_ATTRIBUTE, multipartRequest)

        when:
        def chain = handler.getHandler(webRequest.request)

        then:
        chain.handler.actionName == 'bar'
        webRequest.params.format == 'xml'
        HttpServletResponseExtension.getFormat(webRequest.response) == 'json'
    }

    void 'the version of the negotiated MIME type selects between versioned mappings'() {
        given:
        def handler = fooHandlerMapping {
            '/foo/versioned'(version: '1.0', controller: 'foo', action: 'bar')
            '/foo/versioned'(version: '2.0', controller: 'foo', action: 'fooBar')
        }
        handler.mimeTypeResolver = Stub(MimeTypeResolver) {
            resolveResponseMimeType(_) >> new MimeType('application/json', 'json', [v: version])
        }
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/versioned'

        expect:
        handler.getHandler(request).handler.actionName == action

        where:
        version || action
        '1.0'   || 'bar'
        '2.0'   || 'fooBar'
    }

    void 'the Accept media type version #version selects between mappings of #kind that declare any version'() {
        given: 'the default holder, with mappings where only what they match has a specific version'
        def versioned = getUrlMappingsHolder {
            '/foo/versioned'(version: '1.0', controller: 'foo', action: 'bar')
            '/foo/versioned'(version: '2.0', controller: 'foo', action: 'fooBar')
        }.urlMappings
        def holder = new DefaultUrlMappingsHolder(versioned.collect { UrlMapping mapping ->
            subclass ? new AnyVersionUrlMapping(mapping) : anyVersionUrlMapping(mapping)
        })
        def handler = fooHandlerMapping(holder)
        handler.mimeTypeResolver = new DefaultMimeTypeResolver()
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/versioned'
        request.addHeader('Accept', "application/json;v=$version")

        expect:
        holder.urlMappings*.version == [UrlMapping.ANY_VERSION, UrlMapping.ANY_VERSION]
        handler.getHandler(request)?.handler?.actionName == action

        where:
        version | subclass || action
        '1.0'   | false    || 'bar'
        '2.0'   | false    || 'fooBar'
        '3.0'   | false    || null
        '1.0'   | true     || 'bar'
        '2.0'   | true     || 'fooBar'
        '3.0'   | true     || null

        kind = subclass ? 'a subclass of the stock class' : 'a custom class'
    }

    void 'a versioned mapping added once requests are being matched is selected by the negotiated version'() {
        given:
        def resolver = Mock(MimeTypeResolver)
        def holder = getUrlMappingsHolder {
            '/foo/bar'(controller: 'foo', action: 'bar')
        }
        def handler = fooHandlerMapping(holder)
        handler.mimeTypeResolver = resolver
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/foo/bar'

        when:
        handler.getHandler(request)

        then:
        0 * resolver._

        when:
        holder.addMappings {
            '/foo/versioned'(version: '2.0', controller: 'foo', action: 'fooBar')
        }
        def second = GrailsWebMockUtil.bindMockWebRequest().request
        second.requestURI = '/foo/versioned'
        def chain = handler.getHandler(second)

        then:
        1 * resolver.resolveResponseMimeType(_) >> new MimeType('application/json', 'json', [v: '2.0'])
        chain.handler.actionName == 'fooBar'
    }

    private UrlMapping anyVersionUrlMapping(UrlMapping versioned) {
        Stub(UrlMapping) {
            getVersion() >> UrlMapping.ANY_VERSION
            getUrlData() >> versioned.urlData
            getConstraints() >> versioned.constraints
            match(_) >> { String uri -> versioned.match(uri) }
            compareTo(_) >> 0
        }
    }

    private UrlMappingsHandlerMapping fooHandlerMapping(Closure mappings) {
        fooHandlerMapping(getUrlMappingsHolder(mappings))
    }

    private UrlMappingsHandlerMapping fooHandlerMapping(UrlMappingsHolder holder) {
        def grailsApplication = new DefaultGrailsApplication(FooController)
        grailsApplication.initialise()
        new UrlMappingsHandlerMapping(new GrailsControllerUrlMappings(grailsApplication, holder))
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }
}

@Artefact('Controller')
class FooController  {

    static defaultAction = 'fooBar'

    @Action
    def bar() {
        [foo:"bar"]
    }

    @Action
    def fooBar() {

    }

    @Action
    def error() {
        RequestContextHolder.currentRequestAttributes().response.sendError(405)
    }

    @Action
    def notFound() {
        RequestContextHolder.currentRequestAttributes().response.writer << "Not Found"
    }
}

/** Stands in for a data access exception, such as Spring's {@code DataAccessException}, that wraps a {@code SQLException}. */
class DataLayerException extends RuntimeException {

    DataLayerException(Throwable cause) {
        super('a data layer failure', cause)
    }
}

/** Declares any version, whatever the version of what it matches. */
class AnyVersionUrlMapping extends RegexUrlMapping {

    private final RegexUrlMapping versioned

    AnyVersionUrlMapping(RegexUrlMapping versioned) {
        super(versioned.urlData, versioned.controllerName, versioned.actionName, null, null, null, null, ANY_VERSION, null, null)
        this.versioned = versioned
    }

    @Override
    UrlMappingInfo match(String uri, int uriSlashCount) {
        versioned.match(uri, uriSlashCount)
    }
}
