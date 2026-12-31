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
package org.grails.web.gsp

import java.lang.ref.WeakReference

import groovy.text.Template

import org.springframework.core.io.Resource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Specification

import grails.core.GrailsDomainClass
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.gsp.io.GroovyPageScriptSource
import org.grails.taglib.GrailsTagException
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes

class GroovyPagesTemplateRendererSpec extends Specification {

    private final List<Map> models = []
    private final GrailsApplicationAttributes attributes = Mock()
    private final GrailsWebRequest webRequest = Stub(GrailsWebRequest) {
        getAttributes() >> attributes
        getAttribute(_, _) >> null
    }
    private final GroovyPageScriptSource source = Stub() {
        getURI() >> '/book/_card.gsp'
    }
    private final GrailsConventionGroovyPageLocator locator = Stub()
    private final GroovyPagesTemplateEngine engine = Mock()
    private final GroovyPagesTemplateRenderer renderer = new GroovyPagesTemplateRenderer(
            groovyPageLocator: locator, groovyPagesTemplateEngine: engine, cacheEnabled: true)

    void 'a template is created once and its URI is not resolved a second time'() {
        given:
        locator.findTemplateInBinding(*_) >> source

        when:
        2.times {
            render(template: 'card', model: [title: 'It'])
        }

        then:
        1 * engine.createTemplate(source) >> recordingTemplate()
        0 * attributes.getTemplateUri(*_)
        models*.title == ['It', 'It']
    }

    void 'the message for a missing template names the path that was searched'() {
        given:
        attributes.getTemplateUri('card', _) >> '/book/_card.gsp'
        locator.findTemplateInBinding(*_) >> null

        when:
        render(template: 'card')

        then:
        def e = thrown(GrailsTagException)
        e.message.contains('Template not found for name [card] and path [/book/_card.gsp]')

        when:
        render(template: 'card', optional: 'true')

        then:
        noExceptionThrown()
    }

    void 'requests share the template of a path and get the one of their own path'() {
        given:
        GroovyPageScriptSource other = Stub() {
            getURI() >> '/book/_other.gsp'
        }
        locator.findTemplateInBinding(_, _, 'card', _) >> source
        locator.findTemplateInBinding(_, _, 'other', _) >> other

        when:
        2.times {
            render(newWebRequest(), [template: 'card', model: [title: 'Card']])
            render(newWebRequest(), [template: 'other', model: [title: 'Other']])
        }

        then:
        1 * engine.createTemplate(source) >> recordingTemplate()
        1 * engine.createTemplate(other) >> recordingTemplate()
        models*.title == ['Card', 'Other', 'Card', 'Other']
    }

    void 'the cache does not keep the request that first rendered a template that is #scenario'() {
        given:
        locator.findTemplateInBinding(*_) >> (found ? source : null)
        engine.createTemplate(source) >> recordingTemplate()

        when:
        WeakReference<GrailsWebRequest> first = renderInNewRequest()
        for (int i = 0; i < 100 && first.get() != null; i++) {
            System.gc()
            Thread.sleep(50)
        }

        then:
        first.get() == null
        models.size() == (found ? 1 : 0)

        when: 'the entry is used by another request'
        renderInNewRequest()

        then:
        models.size() == (found ? 2 : 0)

        where:
        scenario               | found
        'found'                | true
        'missing and optional' | false
    }

    void 'a generated template is given the URI of the request it is generated for'() {
        given: 'a template that is not cached, and can only be created from its source for the first request'
        List<String> generated = []
        List<String> descriptions = []
        renderer.cacheEnabled = false
        renderer.scaffoldingTemplateGenerator = new RecordingTemplateGenerator(generated)
        renderer.scaffoldedActionMap = [book: ['show']]
        renderer.controllerToScaffoldedDomainClassMap = [book: Stub(GrailsDomainClass)]
        renderer.afterPropertiesSet()
        locator.findTemplateInBinding(*_) >> source
        engine.createTemplate(source) >>> [recordingTemplate(), null]

        and:
        GrailsWebRequest first = requestFor('list', '/first/_card.gsp')
        GrailsWebRequest second = requestFor('show', '/second/_other.gsp')

        when:
        RequestContextHolder.requestAttributes = first
        render(first, [template: 'card', model: [title: 'Created']])
        RequestContextHolder.requestAttributes = second
        render(second, [template: 'card', model: [title: 'Generated']])

        then:
        1 * engine.createTemplate(_ as Resource, false) >> { Resource resource, boolean cacheable ->
            descriptions << resource.description
            recordingTemplate()
        }
        descriptions.size() == 1
        descriptions.first().contains('/second/_other.gsp')
        generated == ['/_other']
        models*.title == ['Created', 'Generated']

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'each item of a collection gets a model of its own'() {
        given:
        locator.findTemplateInBinding(*_) >> source
        engine.createTemplate(source) >> recordingTemplate()

        when:
        render([template: 'card', model: [title: 'It'], collection: ['a', 'b']] + attrs)

        then:
        models == expected.collect { [body: null, title: 'It'] + it }
        !models[0].is(models[1])

        where:
        attrs         || expected
        [:]           || [[it: 'a', string: 'a'], [it: 'b', string: 'b']]
        [var: 'name'] || [[name: 'a'], [name: 'b']]
    }

    void 'a bean is passed under the name of the var attribute, or else as it'() {
        given:
        locator.findTemplateInBinding(*_) >> source
        engine.createTemplate(source) >> recordingTemplate()

        when:
        render(template: 'card', bean: 'a')
        render(template: 'card', bean: 'a', var: 'name')

        then:
        models == [[body: null, it: 'a'], [body: null, name: 'a']]
    }

    private void render(GrailsWebRequest request = webRequest, Map attrs) {
        renderer.render(request, null, attrs, null, new StringWriter())
    }

    private WeakReference<GrailsWebRequest> renderInNewRequest() {
        GrailsWebRequest request = newWebRequest()
        render(request, [template: 'card', optional: 'true'])
        new WeakReference<>(request)
    }

    private static GrailsWebRequest newWebRequest() {
        new GrailsWebRequest(new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext())
    }

    private GrailsWebRequest requestFor(String action, String templateUri) {
        GrailsApplicationAttributes requestAttributes = Stub() {
            getTemplateUri(_, _) >> templateUri
        }
        Stub(GrailsWebRequest) {
            getAttributes() >> requestAttributes
            getAttribute(_, _) >> null
            getControllerName() >> 'book'
            getActionName() >> action
        }
    }

    private Template recordingTemplate() {
        new Template() {
            @Override
            Writable make() {
                make([:])
            }

            @Override
            Writable make(Map binding) {
                models << binding
                return { Writer out -> out } as Writable
            }
        }
    }
}

class RecordingTemplateGenerator {

    private final List<String> generated

    RecordingTemplateGenerator(List<String> generated) {
        this.generated = generated
    }

    void generateView(GrailsDomainClass domainClass, String viewName, Writer out) {
        generated << viewName
        out << 'generated'
    }
}
