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
package org.grails.plugins.web.rest.render

import groovy.json.JsonSlurper

import spock.lang.Specification
import tools.jackson.databind.json.JsonMapper

import org.springframework.core.MethodParameter
import org.springframework.http.HttpOutputMessage
import org.springframework.http.MediaType
import org.springframework.http.converter.StringHttpMessageConverter
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.http.server.ServerHttpRequest
import org.springframework.http.server.ServerHttpResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.GenericWebApplicationContext
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice

import grails.converters.json.NamedJsonConfigurationRegistry
import grails.util.GrailsWebMockUtil
import grails.web.mime.MimeType
import org.grails.plugins.web.rest.render.json.DefaultJsonRenderer
import org.grails.web.converters.jackson.GrailsJsonMapperCustomizer
import org.grails.web.converters.jackson.JacksonNamedJsonRenderer
import org.grails.web.util.GrailsApplicationAttributes

class SpringResponseBodySpec extends Specification {

    GenericWebApplicationContext context

    JacksonJsonHttpMessageConverter source = new JacksonJsonHttpMessageConverter()

    DefaultJsonRenderer<Object> renderer

    void setup() {
        def servletContext = new MockServletContext()
        context = new GenericWebApplicationContext(servletContext)
        context.registerBean(SpringMessageConverters)
        context.registerBean(RecordingResponseBodyAdvice)
        context.refresh()
        servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context)
        renderer = new DefaultJsonRenderer<Object>(Object)
        renderer.useSpringJson = true
        renderer.grailsJsonMapperCustomizer = new GrailsJsonMapperCustomizer()
        renderer.springHttpMessageConvertersSupplier = { [source] }
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
        context.close()
    }

    void 'the responses of an action share its return type, and the advice of the application applies to each'() {
        when:
        def written = [
                respond(new SpringBodyBookController(), 'show', [title: 'one']),
                respond(new SpringBodyBookController(), 'show', [title: 'two']),
                respond(new SpringBodyBookController(), 'list', [title: 'three']),
                respond(new SpringBodyAuthorController(), 'show', [title: 'four']),
                respond(new SpringBodyBookController(), 'missing', [title: 'five']),
                respond(new SpringBodyBookController(), 'missing', [title: 'six'])
        ]
        List<MethodParameter> returnTypes = context.getBean(RecordingResponseBodyAdvice).returnTypes

        then:
        written*.title == ['one', 'two', 'three', 'four', 'five', 'six']
        returnTypes.size() == 6
        returnTypes[1].is(returnTypes[0])
        returnTypes[0].method.name == 'show'
        returnTypes[0].containingClass == SpringBodyBookController
        returnTypes[2].method.name == 'list'
        returnTypes[3].method.name == 'show'
        returnTypes[3].containingClass == SpringBodyAuthorController

        and: 'a name that is not an action stands for no method of the controller'
        returnTypes[4].method.name == 'respond'
        returnTypes[4].containingClass == SpringBodyBookController
        returnTypes[5].is(returnTypes[4])
    }

    void 'each response uses the selected converter even when two converters compare equal'() {
        given:
        def a = new PrefixingStringConverter('A')
        def b = new PrefixingStringConverter('B')
        assert a == b
        assert !a.is(b)

        when:
        def responses = [a, b, a].collect { converter ->
            def webRequest = GrailsWebMockUtil.bindMockWebRequest(context)
            SpringResponseBody.write('body', new ServletRenderContext(webRequest), converter, MediaType.TEXT_PLAIN)
            webRequest.response.contentAsString
        }

        then:
        responses == ['Abody', 'Bbody', 'Abody']
    }

    void 'the converter derived from an application converter is kept, apart from that of a projected response'() {
        given:
        def holder = context.getBean(SpringMessageConverters)
        def book = new SpringBodyBook(title: 'Grails', pages: 10)

        when:
        def excluded = respond(new SpringBodyBookController(), 'show', book, [excludes: ['pages']])
        def whole = respond(new SpringBodyBookController(), 'show', book)
        def kept = holder.getGrailsConverter(source)
        def included = respond(new SpringBodyBookController(), 'show', book, [includes: ['pages']])
        def again = respond(new SpringBodyBookController(), 'show', book)

        then:
        excluded == [title: 'Grails']
        whole == [title: 'Grails', pages: 10]
        included == [pages: 10]
        again == whole
        kept != null
        !kept.projected
        holder.getGrailsConverter(source).is(kept)
    }

    void 'the converter of a named configuration is made for each response'() {
        given:
        def registry = new NamedJsonConfigurationRegistry(JsonMapper.builder().build())
        registry.register('plain') { }
        renderer.namedJsonRenderer = new JacksonNamedJsonRenderer(registry)
        def book = new SpringBodyBook(title: 'Grails', pages: 10)

        when:
        def titled = respond(new SpringBodyBookController(), 'show', book, [jsonConfiguration: 'plain', excludes: ['pages']])
        def paged = respond(new SpringBodyBookController(), 'show', book, [jsonConfiguration: 'plain', excludes: ['title']])

        then:
        titled == [title: 'Grails']
        paged == [pages: 10]
    }

    void 'updating supportedMediaTypes on the source converter refreshes the cached Grails converter'() {
        given:
        def holder = context.getBean(SpringMessageConverters)
        def halJson = MediaType.parseMediaType('application/hal+json')
        source.supportedMediaTypes = [MediaType.APPLICATION_JSON]
        def book = new SpringBodyBook(title: 'Grails', pages: 10)

        when: 'an initial application/json response caches the derived converter'
        def initial = respond(new SpringBodyBookController(), 'show', book)
        def cached = holder.getGrailsConverter(source)

        then:
        initial == [title: 'Grails', pages: 10]
        cached != null
        cached.sourceTypes == [MediaType.APPLICATION_JSON]

        when: 'the application adds application/hal+json to the source converter and renders it'
        source.supportedMediaTypes = [MediaType.APPLICATION_JSON, halJson]
        def webRequest = GrailsWebMockUtil.bindMockWebRequest(context)
        webRequest.request.setAttribute(GrailsApplicationAttributes.CONTROLLER, new SpringBodyBookController())
        webRequest.actionName = 'show'
        def renderContext = new ServletRenderContext(webRequest) {
            @Override
            MimeType getAcceptMimeType() {
                new MimeType('application/hal+json', 'json')
            }
        }
        renderer.render(book, renderContext)
        def refreshed = holder.getGrailsConverter(source)

        then: 'the cached converter is rebuilt and writes application/hal+json'
        !refreshed.is(cached)
        refreshed.sourceTypes == [MediaType.APPLICATION_JSON, halJson]
        webRequest.response.contentType.startsWith('application/hal+json')
        new JsonSlurper().parseText(webRequest.response.contentAsString) == [title: 'Grails', pages: 10]

        when: 'a subsequent render uses the unchanged media types'
        def nextRequest = GrailsWebMockUtil.bindMockWebRequest(context)
        nextRequest.request.setAttribute(GrailsApplicationAttributes.CONTROLLER, new SpringBodyBookController())
        nextRequest.actionName = 'show'
        renderer.render(book, new ServletRenderContext(nextRequest) {
            @Override
            MimeType getAcceptMimeType() {
                new MimeType('application/hal+json', 'json')
            }
        })

        then: 'the refreshed converter is reused'
        holder.getGrailsConverter(source).is(refreshed)
    }

    private Object respond(Object controller, String actionName, Object value, Map arguments = [:]) {
        def webRequest = GrailsWebMockUtil.bindMockWebRequest(context)
        webRequest.request.setAttribute(GrailsApplicationAttributes.CONTROLLER, controller)
        webRequest.actionName = actionName
        renderer.render(value, new ServletRenderContext(webRequest, arguments))
        def text = webRequest.response.contentAsString
        RequestContextHolder.resetRequestAttributes()
        new JsonSlurper().parseText(text)
    }
}

class PrefixingStringConverter extends StringHttpMessageConverter {

    private final String prefix

    PrefixingStringConverter(String prefix) {
        this.prefix = prefix
        supportedMediaTypes = [MediaType.TEXT_PLAIN]
    }

    @Override
    protected void writeInternal(String value, HttpOutputMessage outputMessage) {
        super.writeInternal(prefix + value, outputMessage)
    }

    @Override
    boolean equals(Object other) {
        other instanceof PrefixingStringConverter && supportedMediaTypes == other.supportedMediaTypes
    }

    @Override
    int hashCode() {
        supportedMediaTypes.hashCode()
    }
}

@ControllerAdvice
class RecordingResponseBodyAdvice implements ResponseBodyAdvice<Object> {

    final List<MethodParameter> returnTypes = []

    @Override
    boolean supports(MethodParameter returnType, Class converterType) {
        true
    }

    @Override
    Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                           Class selectedConverterType, ServerHttpRequest request, ServerHttpResponse response) {
        returnTypes << returnType
        body
    }
}

class SpringBodyBook {

    String title

    int pages
}

class SpringBodyBookController {

    def show() {
    }

    def list() {
    }
}

class SpringBodyAuthorController {

    def show() {
    }
}
