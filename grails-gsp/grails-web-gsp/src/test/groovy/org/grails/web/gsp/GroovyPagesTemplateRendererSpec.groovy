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

import groovy.text.Template

import spock.lang.Specification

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

    private void render(Map attrs) {
        renderer.render(webRequest, null, attrs, null, new StringWriter())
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
