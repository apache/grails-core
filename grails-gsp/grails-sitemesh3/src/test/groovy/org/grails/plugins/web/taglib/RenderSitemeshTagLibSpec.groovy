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

import grails.artefact.TagLibrary
import org.grails.encoder.impl.StandaloneCodecLookup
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
        def capture = new Sitemesh3LayoutTagLib(codecLookup: new StandaloneCodecLookup().tap { it.afterPropertiesSet() })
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
                    capture.captureBody([class: name, title: 'A & B "sample"'], tagBody {
                        if (name == 'base') {
                            tags.out << '<div'
                            tags.pageProperty([name: 'body.title', writeEntireProperty: true])
                            tags.out << '>'
                            tags.pageProperty([name: 'meta.author', default: 'unknown'])
                            tags.out << '</div>'
                        }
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
                    capture.captureMeta([name: 'author', content: 'Ada'], null)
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
        content.extractedProperties.getChild('head').value == '<meta name="author" content="Ada"><link>'
        content.extractedProperties.getChild('meta').getChild('author').value == 'Ada'
        content.extractedProperties.getChild('body').value == '<div title="A &amp; B &quot;sample&quot;">Ada</div>dialogdialogparamtext'
        content.extractedProperties.getChild('page').getChild('nav').value == 'base'
        content.data.value == output

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'dynamic nested layouts keep their own models and forward generated metadata for #inner'() {
        given:
        def request = bindRequest()
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor())
        def capture = new Sitemesh3LayoutTagLib()
        tags.decoratorSelector = { page, context ->
            ['/layouts/' + request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE)] as String[]
        } as DecoratorSelector
        tags.viewResolver = { String path, Locale locale ->
            return { model, req, response ->
                def stack = OutputEncodingStack.currentStack()
                stack.push(response.writer)
                try {
                    if (path == '/layouts/' + inner) {
                        capture.captureHead([:], tagBody {
                            tags.out << '<meta name="author" content="' << model.label << '">'
                        })
                        capture.captureBody([class: inner], tagBody { tags.layoutBody([:], null) })
                    } else {
                        capture.captureBody([:], tagBody {
                            tags.out << model.label << '/'
                            tags.pageProperty([name: 'meta.author'])
                            tags.out << '/'
                            tags.pageProperty([name: 'body.class'])
                            tags.out << '/'
                            tags.layoutBody([:], null)
                        })
                    }
                } finally {
                    stack.pop()
                }
            } as View
        } as ViewResolver

        when:
        tags.applyLayout([name: 'outer', model: [label: 'Book']], tagBody {
            tags.applyLayout([name: inner, model: [label: 'Ada']], tagBody {
                capture.captureBody([:]) { 'text' }
            })
        })
        tags.out.flush()

        then:
        GrailsWebRequest.lookup().out.toString() == "<body>Book/Ada/${inner}/text</body>"

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        inner << ['compact', 'full']
    }

    void 'outer applyLayout reads #property from #source in the inner layout'() {
        given:
        def request = bindRequest()
        def capture = new Sitemesh3LayoutTagLib()
        def generated = new GeneratedMarkupTagLib()
        def parser = new CaptureAwareContentProcessor()
        int parses = 0
        def fallback = { data, context ->
            parses++
            parser.build(data, context)
        } as ContentProcessor
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor(fallback))
        tags.decoratorSelector = { page, context ->
            ['/layouts/' + request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE)] as String[]
        } as DecoratorSelector
        tags.viewResolver = { String path, Locale locale ->
            return { model, req, response ->
                def stack = OutputEncodingStack.currentStack()
                stack.push(response.writer)
                try {
                    if (path == '/layouts/inner') {
                        capture.captureHead([:], tagBody {
                            capture.captureMeta([charset: 'UTF-8'], null)
                            if (markup == null) {
                                capture.captureMeta([name: 'author', content: 'Ada'], null)
                            } else {
                                generated.writeMarkup([markup: markup])
                            }
                        })
                        capture.captureBody([:]) { 'text' }
                    } else {
                        capture.captureBody([:], tagBody {
                            tags.pageProperty([name: property, default: 'missing'])
                        })
                    }
                } finally {
                    stack.pop()
                }
            } as View
        } as ViewResolver

        when:
        tags.applyLayout([name: 'outer'], tagBody {
            tags.applyLayout([name: 'inner'], tagBody {
                capture.captureBody([:]) { 'original' }
            })
        })
        tags.out.flush()

        then:
        GrailsWebRequest.lookup().out.toString() == '<body>Ada</body>'
        parses == expectedParses

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        source                | markup                               | property      | expectedParses
        'a captured meta tag' | null                                 | 'meta.author' | 0
        'a generated tag'     | '<meta name="author" content="Ada">' | 'meta.author' | 1
        'mixed case markup'   | '<MeTa name="author" content="Ada">' | 'meta.author' | 1
        'a generated title'   | '<TITLE lang="en">Ada</TITLE>'       | 'title'       | 1
    }

    private static class GeneratedMarkupTagLib implements TagLibrary {
        void writeMarkup(Map attrs) {
            out << attrs.markup
        }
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
        def selector = Mock(DecoratorSelector)
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor(),
                decoratorSelector: selector)
        Closure body = buffered ? tagBody { tags.out << 'plain text' } : { 'plain text' }

        when:
        tags.applyLayout([:], body)
        tags.out.flush()

        then:
        1 * selector.selectDecoratorPaths({ it instanceof Sitemesh3CapturedPage && it.extractedProperties.getChild('body').value == 'plain text' }, _) >> new String[0]
        GrailsWebRequest.lookup().out.toString() == 'plain text'

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        buffered << [false, true]
    }

    void 'plain text reaches a custom processor or fallback before decorator selection'() {
        given:
        bindRequest()
        def processor = Mock(ContentProcessor)
        def selector = Mock(DecoratorSelector)
        def tags = new RenderSitemeshTagLib(contentProcessor: wrapped ? new CaptureAwareContentProcessor(processor) : processor,
                decoratorSelector: selector)

        when:
        tags.applyLayout([:]) { 'hello' }
        tags.out.flush()

        then:
        1 * processor.build({ it.toString() == 'hello' }, _) >> {
            def content = new InMemoryContent()
            content.extractedProperties.getChild('page').getChild('variant').setValue('custom')
            content
        }
        1 * selector.selectDecoratorPaths({ it.extractedProperties.getChild('page').getChild('variant').value == 'custom' }, _) >> new String[0]
        GrailsWebRequest.lookup().out.toString() == 'hello'

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        wrapped << [false, true]
    }

    void 'a missing inner layout leaves the outer body and whitespace intact and its params private'() {
        given:
        def request = bindRequest()
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor())
        def pages = [:]
        tags.decoratorSelector = { content, context ->
            pages[request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE)] = content.extractedProperties
            new String[0]
        } as DecoratorSelector

        when:
        tags.applyLayout([name: 'outer'], tagBody {
            tags.out << '  '
            tags.applyLayout([name: 'missing', params: params]) { 'plain body' }
            tags.out << '  '
        })

        then:
        pages.outer.getChild('body').value == '  plain body  '
        !pages.outer.getChild('title').hasValue()

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        params << [[:], [body: 'override', title: 'Unused']]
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
