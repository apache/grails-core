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
package org.grails.plugins.web.taglib

import java.nio.CharBuffer

import org.sitemesh.DecoratorSelector
import org.sitemesh.content.Content
import org.sitemesh.content.ContentProcessor
import org.sitemesh.content.memory.InMemoryContent
import org.sitemesh.webapp.WebAppContext

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.servlet.View
import org.springframework.web.servlet.ViewResolver

import spock.lang.Specification
import spock.lang.Unroll

import org.grails.plugins.sitemesh3.CaptureAwareContentProcessor
import org.grails.plugins.sitemesh3.Sitemesh3CapturedPage
import org.grails.plugins.sitemesh3.Sitemesh3LayoutTagLib
import org.grails.taglib.TagBodyClosure
import org.grails.taglib.TagMethodInvoker
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.taglib.encoder.OutputEncodingStack
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.WebUtils

/**
 * Verifies that the tags shipped by {@link RenderSitemeshTagLib} are defined as
 * method handlers rather than closure fields, so GSP dispatch uses the faster
 * reflective method-invocation path instead of cloning a closure per call.
 */
class RenderSitemeshTagLibSpec extends Specification {

    static final List<String> TAGS = [
            'applyLayout',
            'pageProperty',
            'ifPageProperty',
            'layoutTitle',
            'layoutHead',
            'layoutBody',
            'content',
    ]

    @Unroll
    def "tag [#tag] is defined as a method handler, not a closure field"() {
        given:
        RenderSitemeshTagLib tagLib = new RenderSitemeshTagLib()

        expect: 'the tag is discovered as an invokable method'
        TagMethodInvoker.hasInvokableTagMethod(tagLib, tag)

        and: 'no closure field of the same name shadows it'
        TagMethodInvoker.getClosureTagProperty(tagLib, tag) == null

        where:
        tag << TAGS
    }

    def "every shipped tag is reported as an invokable method name"() {
        expect:
        TagMethodInvoker.getInvokableTagMethodNames(RenderSitemeshTagLib).containsAll(TAGS)
    }

    void 'nested applyLayout passes the decorated capture to the next layout and the view without parsing'() {
        given:
        def request = bindRequest()
        def outer = new Sitemesh3CapturedPage()
        request.setAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE, outer)
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, 'simple')
        def fallback = Mock(ContentProcessor)
        def processor = new CaptureAwareContentProcessor(fallback)
        def capture = new Sitemesh3LayoutTagLib()
        def tags = new RenderSitemeshTagLib(contentProcessor: processor)
        tags.decoratorSelector = { page, siteMeshContext ->
            ['/layouts/' + request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE)] as String[]
        } as DecoratorSelector
        tags.viewResolver = { String path, Locale locale ->
            String name = path.substring('/layouts/'.length())
            return { model, req, response ->
                def stack = OutputEncodingStack.currentStack()
                stack.push(response.writer)
                try {
                    tags.out << '<html>'
                    capture.captureHead([:], tagBody {
                        tags.layoutHead([:], null)
                        capture.captureTitle([:], tagBody {
                            tags.out << name << ' '
                            tags.layoutTitle([:])
                        })
                    })
                    capture.captureContent([tag: 'nav']) { name }
                    capture.captureBody([class: name], tagBody {
                        tags.pageProperty([name: 'body.class'])
                        tags.pageProperty([name: 'page.nav'])
                        tags.pageProperty([name: 'page.extra'])
                        tags.layoutBody([:], null)
                    })
                    tags.out << '</html>'
                } finally {
                    stack.pop()
                }
            } as View
        } as ViewResolver
        def context = Stub(WebAppContext) { getRequest() >> request }

        when:
        tags.applyLayout([name: 'base', params: ['page.extra': 'param']], tagBody {
            tags.applyLayout([name: 'dialog'], tagBody {
                capture.captureHead([:], tagBody {
                    capture.captureTitle([:]) { 'Title' }
                    tags.out << '<link>'
                })
                capture.captureBody([:]) { 'text' }
            })
        })
        tags.out.flush()
        String output = GrailsWebRequest.lookup().out.toString()
        Content content = processor.build(CharBuffer.wrap(output), context)

        then:
        0 * fallback._
        request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE).is(outer)
        request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE) == 'simple'
        content.extractedProperties.getChild('title').value == 'base dialog Title'
        content.extractedProperties.getChild('head').value == '<link>'
        content.extractedProperties.getChild('body').value == 'dialogdialogparamtext'
        content.extractedProperties.getChild('page').getChild('nav').value == 'base'
        content.data.value == output

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'applyLayout parses uncaptured HTML and honors explicit parsing even with a capture'() {
        given:
        def request = bindRequest()
        def fallback = Mock(ContentProcessor)
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor(fallback),
                decoratorSelector: { content, context -> new String[0] } as DecoratorSelector)
        String html = '<html><body>raw</body></html>'

        when:
        tags.applyLayout([parse: force]) {
            if (force) {
                new Sitemesh3LayoutTagLib().captureContent([tag: 'nav']) { 'links' }
            }
            html
        }
        tags.out.flush()

        then:
        1 * fallback.build({ it.toString() == html }, _) >> new InMemoryContent()
        GrailsWebRequest.lookup().out.toString() == html
        request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE) == null

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        force << [false, 'true']
    }

    void 'literal and buffered text need no HTML parser'() {
        given:
        bindRequest()
        def fallback = Mock(ContentProcessor)
        def selector = Mock(DecoratorSelector)
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor(fallback),
                decoratorSelector: selector)
        Closure body = buffered ? tagBody { tags.out << 'plain text' } : { 'plain text' }

        when:
        tags.applyLayout([:], body)
        tags.out.flush()

        then:
        0 * fallback._
        1 * selector.selectDecoratorPaths({ it.extractedProperties.getChild('body').value == 'plain text' }, _) >> new String[0]
        GrailsWebRequest.lookup().out.toString() == 'plain text'

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        buffered << [false, true]
    }

    void 'a failed body restores the enclosing page and layout'() {
        given:
        def request = bindRequest()
        def outer = new Sitemesh3CapturedPage()
        request.setAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE, outer)
        request.setAttribute(WebUtils.LAYOUT_ATTRIBUTE, 'parent')
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor(),
                decoratorSelector: Stub(DecoratorSelector))

        when:
        tags.applyLayout([name: 'nested']) {
            throw new IllegalArgumentException('body failed')
        }

        then:
        thrown(IllegalArgumentException)
        request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE).is(outer)
        request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE) == 'parent'
        !outer.used

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    private static MockHttpServletRequest bindRequest() {
        def request = new MockHttpServletRequest()
        def response = new MockHttpServletResponse(contentType: 'text/html')
        def webRequest = new GrailsWebRequest(request, response, request.servletContext)
        webRequest.out = new StringWriter()
        RequestContextHolder.setRequestAttributes(webRequest)
        request
    }

    private TagBodyClosure tagBody(Closure body) {
        new TagBodyClosure(this, OutputContextLookupHelper.lookupOutputContext(), body)
    }
}
