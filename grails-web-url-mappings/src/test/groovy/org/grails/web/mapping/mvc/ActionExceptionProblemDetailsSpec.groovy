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

import groovy.json.JsonSlurper
import org.codehaus.groovy.runtime.InvokerInvocationException

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import ch.qos.logback.classic.Level
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry

import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.core.MethodParameter
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.http.server.observation.ServerRequestObservationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.ErrorResponse
import org.springframework.web.ErrorResponseException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.async.AsyncRequestNotUsableException
import org.springframework.web.context.request.async.AsyncRequestTimeoutException
import org.springframework.web.context.support.GenericWebApplicationContext
import org.springframework.web.filter.ServerHttpObservationFilter
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.HandlerMapping
import org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice

import grails.config.Settings
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.web.mapping.UrlMappingInfo
import grails.web.mapping.UrlMappingsHolder
import org.apache.grails.core.testing.support.LogCapture
import org.grails.config.PropertySourcesConfig
import org.grails.core.DefaultGrailsControllerClass
import org.grails.plugins.web.mime.MimeTypesConfiguration
import org.grails.support.MockApplicationContext
import org.grails.web.mapping.DefaultUrlMappingEvaluator
import org.grails.web.mapping.DefaultUrlMappingsHolder
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.servlet.mvc.exceptions.ControllerExecutionException
import org.grails.web.util.GrailsApplicationAttributes
import org.grails.web.util.WebUtils
import spock.lang.Specification

/**
 * An exception a controller action throws is written as a problem where {@code grails.exceptionresolver.problemDetails}
 * is set, by Spring MVC's translation and its handler adapter, unless the application's error page is for it.
 */
class ActionExceptionProblemDetailsSpec extends Specification {

    private static final IllegalStateException SERVER_ERROR = new IllegalStateException('secret')

    private static final String CHROME = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 ' +
            '(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'

    private static final String CHROME_ACCEPT = 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'

    private GenericWebApplicationContext context

    private MockHttpServletRequest request

    private MockHttpServletResponse response

    private GrailsWebRequest webRequest

    private List<ErrorResponse.Interceptor> interceptors = []

    void setup() {
        request = new MockHttpServletRequest(new MockServletContext())
        request.requestURI = '/problem/index'
        response = new MockHttpServletResponse()
        webRequest = new GrailsWebRequest(request, response, request.servletContext)
        request.setAttribute(GrailsApplicationAttributes.WEB_REQUEST, webRequest)
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
        context?.close()
    }

    void 'with the setting, an exception is written as a problem that does not expose its message, to a client that #client'() {
        given:
        def resolver = resolver([problemDetails: true])
        if (accept) {
            request.addHeader(HttpHeaders.ACCEPT, accept)
        }

        when:
        def modelAndView = resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret'))

        then:
        modelAndView != null
        modelAndView.empty
        response.status == 500
        response.contentType == 'application/problem+json'
        problem() == [title: 'Internal Server Error', status: 500]
        !response.contentAsString.contains('secret')

        and: 'no view is rendered after it'
        !webRequest.renderView

        where:
        client               | accept
        'names no type'      | null
        'accepts any type'   | '*/*'
        'asks for JSON'      | 'application/json'
        'asks for text'      | 'text/plain'
        'asks for JSON first' | 'application/json, text/html;q=0.9'
    }

    void 'an exception is left to the other resolvers for a client that prefers HTML: #accept'() {
        given:
        def resolver = resolver([problemDetails: true])
        request.addHeader(HttpHeaders.ACCEPT, accept)

        expect:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret')) == null
        response.status == 200
        !response.contentAsString

        where:
        accept << ['text/html', 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8', 'application/json;q=0.5, text/html']
    }

    void 'the Accept header of a user agent the settings disregard decides between the error page and the problem, with grails.mime.negotiation.spring #spring: #client'() {
        given: 'an application whose formats are resolved as configured, which disregards the Accept header of WebKit browsers'
        def resolver = negotiatingResolver((Settings.MIME_NEGOTIATION_SPRING): spring,
                (Settings.MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS): ['WebKit'])
        def info = action(new ProblemController())
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, info)
        request.addHeader(HttpHeaders.USER_AGENT, userAgent)
        if (accept) {
            request.addHeader(HttpHeaders.ACCEPT, accept)
        }

        when:
        def modelAndView = resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then: 'the format Grails resolves is any format, so the header as the client sent it decides'
        webRequest.response.format == 'all'
        (modelAndView == null) == errorPage
        response.contentType == (errorPage ? null : 'application/problem+json')

        where:
        spring | client                            | userAgent    | accept             || errorPage
        true   | 'a browser'                       | CHROME       | CHROME_ACCEPT      || true
        true   | 'a browser that asks for JSON'    | CHROME       | 'application/json' || false
        true   | 'a browser that accepts any type' | CHROME       | '*/*'              || false
        true   | 'a client that names no type'     | 'curl/8.7.1' | null               || false
        true   | 'a client that accepts any type'  | 'curl/8.7.1' | '*/*'              || false
        false  | 'a browser'                       | CHROME       | CHROME_ACCEPT      || true
        false  | 'a browser that asks for JSON'    | CHROME       | 'application/json' || false
        false  | 'a browser that accepts any type' | CHROME       | '*/*'              || false
        false  | 'a client that names no type'     | 'curl/8.7.1' | null               || false
        false  | 'a client that accepts any type'  | 'curl/8.7.1' | '*/*'              || false
    }

    void 'a browser the settings disregard the Accept header of gets the problem where Spring MVC ignores the header, with grails.mime.negotiation.spring #spring'() {
        given: 'an application that has Spring MVC ignore the Accept header'
        def resolver = negotiatingResolver([(Settings.MIME_NEGOTIATION_SPRING): spring,
                (Settings.MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS): ['WebKit']], AcceptHeaderIgnoredConfiguration)
        def info = action(new ProblemController())
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, info)
        request.addHeader(HttpHeaders.USER_AGENT, CHROME)
        request.addHeader(HttpHeaders.ACCEPT, CHROME_ACCEPT)

        when:
        resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then:
        response.status == 500
        response.contentType == 'application/problem+json'

        where:
        spring << [true, false]
    }

    void 'the Accept header of a user agent the settings disregard decides ahead of the default content type #defaultType, with grails.mime.negotiation.spring #spring: #client'() {
        given: 'an application that has Spring MVC answer a request that names no type in a default content type'
        def resolver = negotiatingResolver([(Settings.MIME_NEGOTIATION_SPRING): spring,
                (Settings.MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS): ['WebKit']],
                defaultType == 'JSON' ? DefaultJsonConfiguration : DefaultHtmlConfiguration)
        def info = action(new ProblemController())
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, info)
        request.addHeader(HttpHeaders.USER_AGENT, userAgent)
        if (accept) {
            request.addHeader(HttpHeaders.ACCEPT, accept)
        }
        if (format) {
            request.addParameter('format', format)
        }

        when:
        def modelAndView = resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then:
        (modelAndView == null) == errorPage
        response.contentType == (errorPage ? null : 'application/problem+json')

        where:
        [spring, [defaultType, client, userAgent, accept, format, errorPage]] << [[true, false], [
                ['JSON', 'a browser', CHROME, CHROME_ACCEPT, null, true],
                ['JSON', 'a browser that names any format', CHROME, CHROME_ACCEPT, 'all', true],
                ['JSON', 'a browser that names the JSON format', CHROME, CHROME_ACCEPT, 'json', false],
                ['JSON', 'a browser that names the HTML format', CHROME, 'application/json', 'html', true],
                ['JSON', 'a browser that accepts any type', CHROME, '*/*', null, false],
                ['JSON', 'a browser whose header is not disregarded', 'Firefox/140.0', CHROME_ACCEPT, null, true],
                ['JSON', 'a client that names no type', 'curl/8.7.1', null, null, false],
                ['HTML', 'a browser', CHROME, CHROME_ACCEPT, null, true],
                ['HTML', 'a browser that asks for JSON', CHROME, 'application/json', null, false],
                ['HTML', 'a browser that accepts any type', CHROME, '*/*', null, true],
                ['HTML', 'a client that names no type', 'curl/8.7.1', null, null, true]
        ]].combinations()
    }

    void 'a parameter Spring MVC negotiates by decides ahead of the Accept header the settings disregard, with grails.mime.negotiation.spring #spring and #type'() {
        given: 'an application that has Spring MVC negotiate by a parameter of its own, ahead of the Accept header'
        def resolver = negotiatingResolver([(Settings.MIME_NEGOTIATION_SPRING): spring,
                (Settings.MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS): ['WebKit']], TypeParameterConfiguration)
        def info = action(new ProblemController())
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, info)
        request.addHeader(HttpHeaders.USER_AGENT, CHROME)
        request.addHeader(HttpHeaders.ACCEPT, CHROME_ACCEPT)
        if (type) {
            request.addParameter('type', type)
        }

        when:
        def modelAndView = resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then:
        (modelAndView == null) == errorPage
        response.contentType == (errorPage ? null : 'application/problem+json')

        where:
        spring | type   || errorPage
        true   | 'json' || false
        true   | null   || true
        false  | 'json' || false
        false  | null   || true
    }

    void 'the format withFormat selected decides for a browser the settings disregard the Accept header of, with grails.mime.negotiation.spring #spring'() {
        given:
        def resolver = negotiatingResolver((Settings.MIME_NEGOTIATION_SPRING): spring,
                (Settings.MIME_DISABLE_ACCEPT_HEADER_FOR_USER_AGENTS): ['WebKit'])
        def info = action(new ProblemController())
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, info)
        request.addHeader(HttpHeaders.USER_AGENT, CHROME)
        request.addHeader(HttpHeaders.ACCEPT, CHROME_ACCEPT)

        when: 'the action throws after it selected JSON, its first format, for the browser'
        webRequest.response.withFormat {
            json { }
            html { }
        }
        resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then:
        response.contentType == 'application/problem+json'

        where:
        spring << [true, false]
    }

    void 'without the setting, an exception is left to the other resolvers'() {
        given:
        def resolver = resolver(setting)

        expect:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret')) == null
        response.status == 200

        where:
        setting << [[:], [problemDetails: false]]
    }

    void 'a handler that is not an action is left to the other resolvers'() {
        given:
        def resolver = resolver([problemDetails: true])

        expect:
        resolver.resolveException(request, response, new Object(), new IllegalStateException('secret')) == null
    }

    void 'an exception after the response is committed is left to the other resolvers'() {
        given:
        def resolver = resolver([problemDetails: true])
        response.committed = true

        expect:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret')) == null
    }

    void 'the problem has the status and detail #description declares'() {
        given:
        def resolver = resolver([problemDetails: true])

        when:
        resolver.resolveException(request, response, action(new ProblemController()), exception)

        then:
        response.status == status
        problem().detail == detail

        where:
        description               | exception                                                           | status | detail
        'a ResponseStatusException' | new ResponseStatusException(HttpStatus.GONE, 'Withdrawn')         | 410    | 'Withdrawn'
        '@ResponseStatus'          | new TeapotException()                                               | 418    | 'Short and stout'
        '@ResponseStatus of a cause' | new RuntimeException(new TeapotException())                       | 418    | 'Short and stout'
        'an ErrorResponse'          | new ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE, ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, 'Later'), null) | 503 | 'Later'
    }

    void 'an exception wrapped by a dynamic invocation is written as the exception the action threw'() {
        given:
        def resolver = resolver([problemDetails: true])
        def thrown = new ErrorResponseException(HttpStatus.CONFLICT, ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, 'Taken'), null)

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new InvokerInvocationException(thrown))

        then:
        response.status == 409
        problem().detail == 'Taken'
    }

    void 'an exception wrapped by #wrapper keeps its own status, whatever caused it'() {
        given:
        def resolver = resolver([problemDetails: true])
        def thrown = new ResponseStatusException(HttpStatus.GONE, 'Gone for good', new IllegalStateException('why'))

        when:
        resolver.resolveException(request, response, action(new ProblemController()), wrap.call(thrown))

        then:
        response.status == 410
        problem().status == 410

        where:
        wrapper                | wrap
        'a dynamic invocation' | { Throwable it -> new InvokerInvocationException(it) }
        'an action execution'  | { Throwable it -> new ControllerExecutionException('Failed', it) }
        'both'                 | { Throwable it -> new ControllerExecutionException('Failed', new InvokerInvocationException(it)) }
    }

    void 'a request that can no longer be answered writes nothing'() {
        given:
        def resolver = resolver([problemDetails: true])

        when:
        def modelAndView = resolver.resolveException(request, response, action(new ProblemController()), new AsyncRequestNotUsableException('gone'))

        then:
        modelAndView.empty
        !response.contentAsString
    }

    void 'an exception a URL mapping names, or whose cause it names, is left to the Grails exception resolver'() {
        given:
        def resolver = resolver([problemDetails: true]) {
            "500"(controller: 'errors', action: 'denied', exception: SecurityException)
            "500"(controller: 'errors', action: 'serverError')
        }

        expect:
        resolver.resolveException(request, response, action(new ProblemController()), new SecurityException('denied')) == null
        resolver.resolveException(request, response, action(new ProblemController()), new RuntimeException(new SecurityException('denied'))) == null

        and: 'a mapping for the status alone is the error page of a client that prefers HTML'
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret')) != null
        response.status == 500
    }

    void 'the exception handlers of the advice go first, with #settings'() {
        given:
        def resolver = resolver(settings)

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalArgumentException('advised'))

        then:
        response.status == 422
        problem().detail == 'advised'

        when: 'none of them handles it'
        response = new MockHttpServletResponse()
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret'))

        then:
        response.status == 500
        problem() == [title: 'Internal Server Error', status: 500]

        where:
        settings << [[problemDetails: true], [springHandlers: true, problemDetails: true]]
    }

    void 'an application that turns the exception handlers off gets the problem without them'() {
        given:
        def resolver = resolver([springHandlers: false, problemDetails: true])

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalArgumentException('advised'))

        then:
        response.status == 500
        problem() == [title: 'Internal Server Error', status: 500]
    }

    void 'a controller the request has not created yet does not stop an exception being written'() {
        given:
        def resolver = resolver([problemDetails: true])
        def info = new GrailsControllerUrlMappingInfo(new DefaultGrailsControllerClass(ProblemController), Stub(UrlMappingInfo) {
            getActionName() >> 'index'
        })

        when:
        resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then:
        response.status == 500
        problem().status == 500
    }

    void 'a server error is recorded on the HTTP server observation, and a client error is not'() {
        given: 'the filter a running application has around its requests'
        def resolver = resolver([problemDetails: true])

        when:
        def observed = observedError { req, res ->
            resolver.resolveException(req, res, action(new ProblemController()), thrown)
        }

        then:
        observed.is(recorded)

        where:
        thrown                                         | recorded
        new ResponseStatusException(HttpStatus.GONE)   | null
        SERVER_ERROR                                   | SERVER_ERROR
    }

    void 'the handlers of the observation, one of which marks the span, are told of a server error and not of a client error'() {
        given: 'the filter a running application has around its requests'
        List<Throwable> notified = []
        def registry = ObservationRegistry.create()
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            boolean supportsContext(Observation.Context context) {
                context instanceof ServerRequestObservationContext
            }

            @Override
            void onError(Observation.Context context) {
                notified << context.error
            }
        })
        def resolver = resolver([problemDetails: true])
        def handler = action(new ProblemController())
        FilterChain application = { req, res ->
            resolver.resolveException((HttpServletRequest) req, (HttpServletResponse) res, handler, thrown)
        } as FilterChain

        when:
        new ServerHttpObservationFilter(registry).doFilter(request, response, application)

        then:
        notified == (told ? [thrown] : [])

        where:
        thrown                                              | told
        new IllegalStateException('secret')                 | true
        new ResponseStatusException(HttpStatus.BAD_REQUEST) | false
    }

    void 'an Error an action threw is recorded on the HTTP server observation as itself, when #wrapper wrapped it'() {
        given: 'the filter a running application has around its requests'
        def resolver = resolver([problemDetails: true])

        when:
        def observed = observedError { req, res ->
            resolver.resolveException(req, res, action(new ProblemController()), thrown)
        }

        then: 'as the filter that observes the request reports one that reaches it'
        response.status == 500
        problem().status == 500
        observed.is(error)

        where:
        wrapper                   | error                            | thrown
        'Spring MVC'              | new AssertionError('failed')     | new ServletException("Handler dispatch failed: $error", error)
        'a dynamic invocation'    | new StackOverflowError('deep')   | new InvokerInvocationException(error)
    }

    void 'the request of an unexpected exception is logged, and that of an exception raised on purpose is not'() {
        given:
        def resolver = resolver([problemDetails: true])
        def logCapture = new LogCapture(ActionExceptionHandlerResolver)
        request.method = 'GET'

        when:
        resolver.resolveException(request, response, action(new ProblemController()),
                new ErrorResponseException(HttpStatus.SERVICE_UNAVAILABLE))

        then:
        response.status == 503
        logCapture.events.empty

        when:
        response = new MockHttpServletResponse()
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret'))

        then:
        logCapture.events*.formattedMessage == ['IllegalStateException occurred when processing request: [GET] /problem/index']

        cleanup:
        logCapture.close()
    }

    void 'the advice for the controller the request is mapped to applies to the problem when the request holds #held'() {
        given:
        def resolver = resolver([problemDetails: true])
        if (controller != null) {
            request.setAttribute(GrailsApplicationAttributes.CONTROLLER, controller)
        }
        def info = new GrailsControllerUrlMappingInfo(new DefaultGrailsControllerClass(ProblemController), Stub(UrlMappingInfo) {
            getActionName() >> 'index'
        })

        when:
        resolver.resolveException(request, response, info, new IllegalStateException('secret'))

        then:
        problem().status == 500
        response.getHeader(ProblemResponseAdvice.HEADER) == ProblemController.simpleName

        where:
        held                                                             | controller
        'no controller, as when an interceptor fails before creating it' | null
        'the controller that forwarded to it'                            | new ForwardingProblemController()
        'that controller'                                                | new ProblemController()
    }

    void 'an ErrorResponse.Interceptor sees the problem, as it sees one a handler method returns'() {
        given:
        interceptors = [new ErrorResponse.Interceptor() {
            @Override
            void handleError(ProblemDetail detail, ErrorResponse errorResponse) {
                detail.instance = URI.create('urn:problem:1')
            }
        }]
        def resolver = resolver([problemDetails: true])

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret'))

        then:
        problem().instance == 'urn:problem:1'
    }

    void 'a failure to write the problem leaves the exception to the other resolvers, which can still render a view'() {
        given:
        def resolver = resolver([problemDetails: true])
        def failing = Spy(response) {
            getOutputStream() >> { throw new IOException('closed') }
        }

        expect:
        resolver.resolveException(request, failing, action(new ProblemController()), new IllegalStateException('secret')) == null
        webRequest.renderView
    }

    void 'a client that disconnects while the problem is written gets nothing more, and nothing is logged as a failure'() {
        given:
        def resolver = resolver([problemDetails: true])
        def logCapture = new LogCapture(ActionExceptionHandlerResolver)
        def disconnected = Spy(response) {
            getOutputStream() >> { throw new IOException('Broken pipe') }
        }

        when:
        def modelAndView = resolver.resolveException(request, disconnected, action(new ProblemController()), new IllegalStateException('secret'))

        then:
        modelAndView.empty
        !logCapture.events.any { it.level.isGreaterOrEqual(Level.WARN) && !it.formattedMessage.contains('occurred when processing request') }

        cleanup:
        logCapture.close()
    }

    void 'a disconnected client is not logged as a request that failed'() {
        given:
        def resolver = resolver([problemDetails: true])
        def logCapture = new LogCapture(ActionExceptionHandlerResolver)

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new IOException('Broken pipe'))

        then:
        response.status == 500
        !logCapture.events.any { it.level.isGreaterOrEqual(Level.WARN) }

        cleanup:
        logCapture.close()
    }

    void 'the request of a forwarded action is logged by the URI the client asked for'() {
        given:
        def resolver = resolver([problemDetails: true])
        def logCapture = new LogCapture(ActionExceptionHandlerResolver)
        request.method = 'GET'
        request.setAttribute(WebUtils.FORWARD_REQUEST_URI_ATTRIBUTE, '/asked/for')

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret'))

        then:
        logCapture.events*.formattedMessage == ['IllegalStateException occurred when processing request: [GET] /asked/for']

        cleanup:
        logCapture.close()
    }

    void 'an action a page includes is left to the other resolvers, so that a problem is not written into the page'() {
        given:
        def resolver = resolver([problemDetails: true])
        request.setAttribute(WebUtils.INCLUDE_REQUEST_URI_ATTRIBUTE, '/problem/index')

        expect:
        resolver.resolveException(request, response, action(new ProblemController()), new IllegalStateException('secret')) == null
        !response.contentAsString
    }

    void 'an exception handler method that fails does not stop the problem being written in another type'() {
        given:
        def resolver = resolver([problemDetails: true])

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new UnsupportedOperationException('csv'))

        then:
        response.status == 500
        response.contentType == 'application/problem+json'
    }

    void 'an asynchronous timeout a URL mapping names under its own status is left to the Grails exception resolver'() {
        given:
        def resolver = resolver([problemDetails: true]) {
            "503"(controller: 'errors', action: 'timedOut', exception: AsyncRequestTimeoutException)
        }

        expect:
        resolver.resolveException(request, response, action(new ProblemController()), new AsyncRequestTimeoutException()) == null
    }

    void 'an asynchronous timeout no URL mapping names is written as a problem'() {
        given:
        def resolver = resolver([problemDetails: true])

        when:
        resolver.resolveException(request, response, action(new ProblemController()), new AsyncRequestTimeoutException())

        then:
        response.status == 503
        problem().status == 503
    }

    /** What the observation of a request whose chain runs the given closure carried when it stopped. */
    private Throwable observedError(Closure chain) {
        Throwable observed = null
        def registry = ObservationRegistry.create()
        registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
            @Override
            boolean supportsContext(Observation.Context context) {
                context instanceof ServerRequestObservationContext
            }

            @Override
            void onStop(Observation.Context context) {
                observed = context.error
            }
        })
        new ServerHttpObservationFilter(registry).doFilter(request, response, { req, res ->
            chain.call((HttpServletRequest) req, (HttpServletResponse) res)
        } as FilterChain)
        observed
    }

    private Map problem() {
        new JsonSlurper().parseText(response.contentAsString) as Map
    }

    private ActionExceptionHandlerResolver resolver(Map<String, Boolean> settings, Closure mappings = null) {
        context = new GenericWebApplicationContext()
        context.environment.propertySources.addFirst(new MapPropertySource('test',
                settings.collectEntries { key, value -> ["grails.exceptionresolver.$key".toString(), value] } as Map<String, Object>))
        List<HttpMessageConverter<?>> converters = [new JacksonJsonHttpMessageConverter()]
        context.registerBean(ProblemControllerAdvice)
        context.registerBean(ProblemResponseAdvice)
        context.registerBean(ExceptionHandlerExceptionResolver, { new ExceptionHandlerExceptionResolver(messageConverters: converters) })
        context.registerBean('requestMappingHandlerAdapter', RequestMappingHandlerAdapter, {
            new RequestMappingHandlerAdapter(messageConverters: converters, errorResponseInterceptors: interceptors)
        })
        if (mappings != null) {
            def grailsContext = new MockApplicationContext()
            grailsContext.registerMockBean(GrailsApplication.APPLICATION_ID, new DefaultGrailsApplication())
            def holder = new DefaultUrlMappingsHolder(new DefaultUrlMappingEvaluator(grailsContext).evaluateMappings(mappings))
            context.registerBean(UrlMappingsHolder.BEAN_ID, UrlMappingsHolder, { holder })
        }
        context.registerBean(ActionExceptionHandlerResolver)
        context.refresh()
        context.getBean(ActionExceptionHandlerResolver)
    }

    /**
     * The resolver of an application that writes problems, with the Grails MIME types, Spring MVC's configuration and the
     * {@code grails.mime} settings given, as a running application has them.
     */
    private ActionExceptionHandlerResolver negotiatingResolver(Map<String, Object> settings, Class<?>... configurations) {
        context = new GenericWebApplicationContext(request.servletContext)
        context.environment.propertySources.addFirst(new MapPropertySource('test',
                [(Settings.SETTING_EXCEPTION_RESOLVER_PROBLEM_DETAILS): true] + settings))
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBean(NegotiatingConfiguration)
        configurations.each { Class<?> configuration -> context.registerBean(configuration) }
        context.registerBean(ActionExceptionHandlerResolver)
        context.refresh()
        request.servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context)
        // as the dispatcher servlet binds the request, which the formats are resolved for
        RequestContextHolder.requestAttributes = webRequest
        context.getBean(ActionExceptionHandlerResolver)
    }

    private GrailsControllerUrlMappingInfo action(Object controller) {
        request.setAttribute(GrailsApplicationAttributes.CONTROLLER, controller)
        new GrailsControllerUrlMappingInfo(new DefaultGrailsControllerClass(controller.getClass()), Stub(UrlMappingInfo) {
            getActionName() >> 'index'
        })
    }
}

/** Spring MVC's configuration and the Grails MIME types, with what a running application writes problems with. */
@Configuration(proxyBeanMethods = false)
@EnableWebMvc
@Import(MimeTypesConfiguration)
class NegotiatingConfiguration {

    @Bean
    GrailsApplication grailsApplication(ApplicationContext applicationContext, ConfigurableEnvironment environment) {
        def application = new DefaultGrailsApplication()
        application.config = new PropertySourcesConfig(environment.propertySources)
        application.applicationContext = applicationContext
        application.mainContext = applicationContext
        application
    }
}

/** Has Spring MVC negotiate by a request parameter, which the request does not have, and ignore the {@code Accept} header. */
@Configuration(proxyBeanMethods = false)
class AcceptHeaderIgnoredConfiguration implements WebMvcConfigurer {

    @Override
    void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
        configurer.favorParameter(true).ignoreAcceptHeader(true)
    }
}

/** Has Spring MVC answer a request that names no type with JSON. */
@Configuration(proxyBeanMethods = false)
class DefaultJsonConfiguration implements WebMvcConfigurer {

    @Override
    void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
        configurer.defaultContentType(MediaType.APPLICATION_JSON)
    }
}

/** Has Spring MVC answer a request that names no type with HTML. */
@Configuration(proxyBeanMethods = false)
class DefaultHtmlConfiguration implements WebMvcConfigurer {

    @Override
    void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
        configurer.defaultContentType(MediaType.TEXT_HTML)
    }
}

/** Has Spring MVC negotiate by a {@code type} parameter, then the {@code Accept} header, then JSON. */
@Configuration(proxyBeanMethods = false)
class TypeParameterConfiguration implements WebMvcConfigurer {

    @Override
    void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
        configurer.favorParameter(true).parameterName('type').defaultContentType(MediaType.APPLICATION_JSON)
    }
}

class ProblemController {

    def index() {
    }
}

class ForwardingProblemController {

    def index() {
    }
}

@ResponseStatus(code = HttpStatus.I_AM_A_TEAPOT, reason = 'Short and stout')
class TeapotException extends RuntimeException {
}

@ControllerAdvice(assignableTypes = ProblemController)
class ProblemControllerAdvice {

    @ExceptionHandler(IllegalArgumentException)
    ProblemDetail unprocessable(IllegalArgumentException e) {
        ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.message)
    }

    @ExceptionHandler(value = UnsupportedOperationException, produces = 'text/csv')
    String failing(UnsupportedOperationException e) {
        throw e
    }
}

@ControllerAdvice(assignableTypes = ProblemController)
class ProblemResponseAdvice implements ResponseBodyAdvice<Object> {

    static final String HEADER = 'X-Advised-For'

    @Override
    boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        true
    }

    @Override
    Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                           Class<? extends HttpMessageConverter<?>> selectedConverterType, ServerHttpRequest request,
                           ServerHttpResponse response) {
        response.headers.set(HEADER, ProblemController.simpleName)
        body
    }
}
