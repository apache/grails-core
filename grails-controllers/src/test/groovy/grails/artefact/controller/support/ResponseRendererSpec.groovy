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
package grails.artefact.controller.support

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.servlet.View
import spock.lang.Specification

import grails.util.GrailsWebMockUtil
import org.grails.web.json.JSONObject
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.servlet.mvc.ParameterCreationListener
import org.grails.web.servlet.view.CompositeViewResolver
import org.grails.web.util.GrailsApplicationAttributes

class ResponseRendererSpec extends Specification {

    MockServletContext servletContext = new MockServletContext()
    WebApplicationContext applicationContext = Mock(WebApplicationContext)

    void setup() {
        applicationContext.getBeansOfType(ParameterCreationListener) >> [:]
        servletContext.setAttribute(GrailsApplicationAttributes.APPLICATION_CONTEXT, applicationContext)
    }

    void cleanup() {
        RequestContextHolder.setRequestAttributes(null)
    }

    private void bindRequest() {
        GrailsWebMockUtil.bindMockWebRequest(applicationContext, new MockHttpServletRequest(servletContext),
                new MockHttpServletResponse())
    }

    void 'the composite view resolver is looked up once and reused for every template rendered'() {
        given:
        def view = Mock(View)
        def viewResolver = Mock(CompositeViewResolver)
        def controller = new TemplateRenderingController()

        when: 'the same controller renders two templates'
        bindRequest()
        controller.renderTemplate('first')
        bindRequest()
        controller.renderTemplate('second')

        then: 'the view resolver bean is only resolved from the context once'
        1 * applicationContext.getBean(CompositeViewResolver.BEAN_NAME, CompositeViewResolver) >> viewResolver

        and: 'but each template is still resolved and rendered'
        1 * viewResolver.resolveView('/templateRendering/_first', _) >> view
        1 * viewResolver.resolveView('/templateRendering/_second', _) >> view
        2 * view.render(_, _, _)
    }

    void 'different controllers in the same servlet context share one view resolver lookup'() {
        given:
        def view = Mock(View)
        def viewResolver = Mock(CompositeViewResolver)

        when: 'two different controller classes each render a template'
        bindRequest()
        new TemplateRenderingController().renderTemplate('first')
        bindRequest()
        new OtherTemplateRenderingController().renderTemplate('second')

        then: 'the bean is still resolved only once, because the lookup is not per controller'
        1 * applicationContext.getBean(CompositeViewResolver.BEAN_NAME, CompositeViewResolver) >> viewResolver

        and: 'each controller resolves its own template uri'
        1 * viewResolver.resolveView('/templateRendering/_first', _) >> view
        1 * viewResolver.resolveView('/otherTemplateRendering/_second', _) >> view
        2 * view.render(_, _, _)
    }

    void 'a JSON object with a json key is rendered as it is, not read as render arguments'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()
        def object = new JSONObject()
        object.put('json', 'value')

        when:
        renderer.render(object)

        then: 'the whole object is written, with no named JSON renderer needed'
        response.contentType.startsWith('application/json')
        response.contentAsString.contains('"json"')
        response.contentAsString.contains('"value"')
    }

    void 'file renders are attachments by default without a file name'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render(file: '<svg/>'.bytes, contentType: 'image/svg+xml')

        then:
        response.getHeader('Content-Disposition') == 'attachment'
        response.contentAsByteArray == '<svg/>'.bytes
    }

    void 'file renders use the resolved file name for attachment disposition'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        File file = File.createTempFile('grails-render-', '.txt')
        file.text = 'download body'
        def renderer = new FileRenderingController()

        when:
        renderer.render(file: file, contentType: 'text/plain')

        then:
        response.getHeader('Content-Disposition') == "attachment;filename=\"${file.name}\""
        response.contentAsString == 'download body'

        cleanup:
        file.delete()
    }

    void 'file renders escape unsafe attachment file names'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render(file: 'download body'.bytes, contentType: 'text/plain', fileName: 'a"b\\c\r\n.txt')

        then:
        response.getHeader('Content-Disposition') == 'attachment;filename="a\\"b\\\\c__.txt"'
        response.contentAsString == 'download body'
    }

    void 'file renders may explicitly opt into inline disposition'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render(file: '<svg/>'.bytes, contentType: 'image/svg+xml', inline: true)

        then:
        response.getHeader('Content-Disposition') == null
    }

    void 'file renders preserve an existing content disposition header'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        response.setHeader('Content-Disposition', 'inline')
        def renderer = new FileRenderingController()

        when:
        renderer.render(file: '<svg/>'.bytes, contentType: 'image/svg+xml')

        then:
        response.getHeader('Content-Disposition') == 'inline'
    }

    void 'rendering an object uses text plain for inspect output'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render(new InspectableResponseValue('<script>alert(1)</script>'))

        then:
        response.contentType == 'text/plain;charset=utf-8'
        response.contentAsString == '<script>alert(1)</script>'
    }

    void 'rendering an unrecognized map uses text plain for inspect output'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render([unsafe: '<script>alert(1)</script>'])

        then:
        response.contentType == 'text/plain;charset=utf-8'
        response.contentAsString == "['unsafe':'<script>alert(1)</script>']"
    }

    void 'rendering an object keeps a content type already set on the response'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        response.contentType = 'text/html;charset=utf-8'
        def renderer = new FileRenderingController()

        when:
        renderer.render(new InspectableResponseValue('<script>alert(1)</script>'))

        then:
        response.contentType == 'text/html;charset=utf-8'
        response.contentAsString == '<script>alert(1)</script>'
    }

    void 'an unrecognized map keeps an explicit content type'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render(unsafe: '<script>alert(1)</script>', contentType: 'text/html')

        then:
        response.contentType == 'text/html;charset=utf-8'
        response.contentAsString == "['unsafe':'<script>alert(1)</script>', 'contentType':'text/html']"
    }

    void 'inspect output with an explicit encoding retains the response media type'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        response.contentType = 'text/html'
        def renderer = new FileRenderingController()

        when:
        renderer.render([foo: 'bar', encoding: 'UTF-8'])

        then:
        response.contentType == 'text/html;charset=UTF-8'
    }

    void 'rendering text keeps the html content type'() {
        given:
        bindRequest()
        def response = GrailsWebRequest.lookup().currentResponse
        def renderer = new FileRenderingController()

        when:
        renderer.render('<b>hello</b>')

        then:
        response.contentType == 'text/html;charset=utf-8'
        response.contentAsString == '<b>hello</b>'
    }
}

class TemplateRenderingController implements ResponseRenderer {

    void renderTemplate(String templateName) {
        render(template: templateName)
    }
}

class OtherTemplateRenderingController implements ResponseRenderer {

    void renderTemplate(String templateName) {
        render(template: templateName)
    }
}

class FileRenderingController implements ResponseRenderer {
}

class InspectableResponseValue {

    private final String inspectedValue

    InspectableResponseValue(String inspectedValue) {
        this.inspectedValue = inspectedValue
    }

    @Override
    String toString() {
        inspectedValue
    }
}
