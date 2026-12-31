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
import org.sitemesh.SiteMeshContext
import org.sitemesh.content.Content
import org.sitemesh.content.ContentProcessor
import org.sitemesh.content.ContentProperty
import org.sitemesh.content.memory.InMemoryContent
import org.sitemesh.content.tagrules.TagBasedContentProcessor
import org.sitemesh.content.tagrules.TagRuleBundle
import org.sitemesh.content.tagrules.html.CoreHtmlTagRuleBundle
import org.sitemesh.content.tagrules.html.ExportTagToContentRule
import org.sitemesh.tagprocessor.State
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
        def processor = new CaptureAwareContentProcessor()
        def capture = new Sitemesh3LayoutTagLib(codecLookup: new StandaloneCodecLookup().tap { it.afterPropertiesSet() })
        def tags = new RenderSitemeshTagLib(contentProcessor: processor)
        def selectedFor = []
        tags.decoratorSelector = { page, siteMeshContext ->
            selectedFor << page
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

        then: 'a parsed page is not a captured one'
        selectedFor.size() == 2
        selectedFor.every { it instanceof Sitemesh3CapturedPage }
        content instanceof Sitemesh3CapturedPage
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
        int parses = 0
        def tags = new RenderSitemeshTagLib(contentProcessor: new CaptureAwareContentProcessor())
        tags.decoratorSelector = { page, context ->
            parses += page instanceof Sitemesh3CapturedPage ? 0 : 1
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

    void 'the outer layout reads the same #property from a nested layout as from its parsed HTML'() {
        when: 'the outer layout decorates the nested one'
        String reused = applyNested([:], layout, property)

        then:
        reused == "<body>${expected}</body>"
        (decorated.last() instanceof Sitemesh3CapturedPage) == captured

        when: 'parsing is forced'
        String parsed = applyNested([parse: 'true'], layout, property)

        then:
        parsed == reused
        !(decorated.last() instanceof Sitemesh3CapturedPage)

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        property           | captured | expected                 | layout
        'body.title'       | true     | 'A &amp; B'              | { t, c -> c.captureBody([title: 'A & B']) { 'x' } }
        'body.title'       | true     | ''                       | { t, c -> c.captureBody([title: null]) { 'x' } }
        'body.data-Foo'    | false    | 'bar'                    | { t, c -> c.captureBody(['data-Foo': 'bar']) { 'x' } }
        'meta.description' | true     | 'A &amp; B &quot;q&quot;' | withHead { t, c -> c.captureMeta([name: 'description', content: 'A & B "q"'], null) }
        'meta.author'      | true     | 'Ada'                    | withHead { t, c -> c.captureMeta([name: 'author', content: 'Ada', gsp_sm_xmlClosingForEmptyTag: '/'], null) }
        'meta.author'      | false    | 'Ada'                    | withHead { t, c -> c.captureMeta([NAME: 'author', CONTENT: 'Ada'], null) }
        'meta.http-equiv.x' | false   | 'Ada'                    | withHead { t, c -> c.captureMeta(['HTTP-EQUIV': 'x', content: 'Ada'], null) }
        'lang'             | false    | 'en'                     | { t, c -> t.out << '<html lang="en">'; c.captureBody([:]) { 'x' }; t.out << '</html>' }
        'head.profile'     | false    | 'p'                      | { t, c -> c.captureHead([profile: 'p']) { '<link>' }; c.captureBody([:]) { 'x' } }
        'title.lang'       | false    | 'en'                     | withHead { t, c -> c.captureTitle([lang: 'en']) { 'Title' } }
        'title'            | false    | ''                       | withHead { t, c -> t.out << '<title/>' }
        'sitemesh.aside'   | false    | 'cut'                    | { t, c -> c.captureBody([:]) { 'x<sitemesh:cut id="aside">cut</sitemesh:cut>' } }
        'body'             | false    | 'x'                      | { t, c -> c.captureBody([:]) { 'x<sitemesh:cut id="aside">cut</sitemesh:cut>' } }
        'frameset'         | false    | 'true'                   | { t, c -> c.captureBody([:]) { 'x<frameset rows="1"></frameset>' } }
    }

    void 'a nested layout that keeps its forwarded head out of the output hides no direct meta tag'() {
        given:
        Closure layout = { t, c ->
            c.captureHead([:], tagBody {
                tagBody { t.layoutHead([:], null) }.call()
                t.out << '<meta name="author" content="direct">'
            })
            c.captureBody([:]) { 'x' }
        }
        Closure page = { t, c ->
            c.captureHead([:], tagBody { c.captureMeta([name: 'author', content: 'discarded'], null) })
            c.captureBody([:]) { 'page' }
        }

        expect:
        applyNested([:], layout, 'meta.author', page) == '<body>direct</body>'
        !(decorated.last() instanceof Sitemesh3CapturedPage)

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'the params and body meta tags of a parsed page stay out of the outer layout'() {
        given:
        Closure layout = { t, c ->
            c.captureHead([:], tagBody { t.layoutHead([:], null) })
            c.captureBody([:]) { 'x' }
        }

        expect:
        applyNested([:], layout, 'meta.author', { t, c -> t.out << html },
                [parse: 'true', params: ['meta.author': 'SecretParam']]) == "<body>${expected}</body>"

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        html                                                                                | expected
        '<head><link></head><body>page</body>'                                              | 'missing'
        '<head><link></head><body><meta name="author" content="body">page</body>'           | 'missing'
        '<head><meta name="author" content="Ada"></head><body>page</body>'                  | 'Ada'
        '<head><meta name="description" content="Book"></head><body>page</body>'            | 'missing'
    }

    void 'an attribute is escaped once by #scenario'() {
        given: 'a page and two layouts which pass its body title on'
        def request = bindRequest()
        def (tags, capture) = tagLibs()
        def layout = { String name ->
            capture.captureHead([:], tagBody { tags.layoutHead([:], null) })
            capture.captureBody([title: tagBody { tags.pageProperty([name: 'body.title']) }.call().toString()], tagBody {
                if (name == 'dialog') {
                    embedded.call(tags, capture)
                }
                tags.out << name << ':'
                tags.pageProperty([name: 'meta.description'])
                tags.out << ' '
                tags.layoutBody([:], null)
            })
        }
        decorateWith(tags, request, [base: { layout('base') }, dialog: { layout('dialog') }, box: {
            tags.out << '['
            tags.pageProperty([name: 'body.title'])
            tags.out << ']'
        }])

        when:
        tags.applyLayout([name: names], tagBody {
            capture.captureHead([:], tagBody { capture.captureMeta([name: 'description', content: 'C & D'], null) })
            capture.captureBody([title: 'A & B']) { 'text' }
        })
        tags.out.flush()

        then:
        GrailsWebRequest.lookup().out.toString() ==
                '<head><meta name="description" content="C &amp; D"></head><body title="A &amp; B">' + expected + '</body>'

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        scenario                     | names          | expected                                | embedded
        'chained decorators'         | 'dialog, base' | 'base:C & D dialog:C & D text'          | { t, c -> }
        'applyLayout inside a layout' | 'dialog'      | '[E & F]dialog:C & D text'              | { t, c ->
            t.applyLayout([name: 'box'], tagBody { c.captureBody([title: 'E & F']) { 'inner' } })
        }
    }

    void 'custom rules see the output of a nested layout through #processor'() {
        given:
        Closure layout = { t, c -> c.captureBody([:]) { 'x<widget>custom</widget>' } }

        expect:
        applyNested([:], layout, 'widget', { t, c -> c.captureBody([:]) { 'page' } }, [:], custom) == '<body>custom</body>'

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        processor                  | custom
        'a custom rule bundle'     | new CaptureAwareContentProcessor(new CoreHtmlTagRuleBundle(), new WidgetTagRuleBundle())
        'a wrapped processor'      | new CaptureAwareContentProcessor(new TagBasedContentProcessor(new CoreHtmlTagRuleBundle(), new WidgetTagRuleBundle()))
        'a processor of its own'   | new CapturingProcessor()
    }

    private static class WidgetTagRuleBundle implements TagRuleBundle {

        @Override
        void install(State state, ContentProperty properties, SiteMeshContext context) {
            state.addRule('widget', new ExportTagToContentRule(context, properties.getChild('widget'), true))
        }

        @Override
        void cleanUp(State state, ContentProperty properties, SiteMeshContext context) {
        }
    }

    /** Keeps the page that the capture tags of a layout filled in, as a replacement for the stock processor can. */
    private static class CapturingProcessor implements ContentProcessor {

        private final ContentProcessor parser =
                new TagBasedContentProcessor(new CoreHtmlTagRuleBundle(), new WidgetTagRuleBundle())

        @Override
        Content build(CharBuffer data, SiteMeshContext context) {
            def page = context.request.getAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE)
            if (page?.used) {
                page.setRenderedContent(data)
                return page
            }
            parser.build(data, context)
        }
    }

    List<Content> decorated = []

    // Applies an outer layout, which writes the given property, to a nested layout.
    private String applyNested(Map outerAttrs, Closure layout, String property,
                               Closure page = { t, c -> c.captureBody([:]) { 'page' } }, Map innerAttrs = [:],
                               ContentProcessor processor = new CaptureAwareContentProcessor()) {
        def request = bindRequest()
        def (tags, capture) = tagLibs(processor)
        decorateWith(tags, request, [
                inner: { layout.call(tags, capture) },
                outer: { capture.captureBody([:], tagBody { tags.pageProperty([name: property, default: 'missing']) }) }
        ])
        tags.applyLayout([name: 'outer'] + outerAttrs, tagBody {
            tags.applyLayout([name: 'inner'] + innerAttrs, tagBody { page.call(tags, capture) })
        })
        tags.out.flush()
        GrailsWebRequest.lookup().out.toString()
    }

    private static List tagLibs(ContentProcessor processor = new CaptureAwareContentProcessor()) {
        def codecs = new StandaloneCodecLookup().tap { it.afterPropertiesSet() }
        [new RenderSitemeshTagLib(contentProcessor: processor, codecLookup: codecs), new Sitemesh3LayoutTagLib(codecLookup: codecs)]
    }

    private void decorateWith(RenderSitemeshTagLib tags, MockHttpServletRequest request, Map<String, Closure> layouts) {
        tags.decoratorSelector = { content, context ->
            decorated << content
            request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE).split(', ').collect { '/layouts/' + it } as String[]
        } as DecoratorSelector
        tags.viewResolver = { String path, Locale locale ->
            return { model, req, response ->
                def stack = OutputEncodingStack.currentStack()
                stack.push(response.writer)
                try {
                    layouts[path.substring('/layouts/'.length())].call()
                } finally {
                    stack.pop()
                }
            } as View
        } as ViewResolver
    }

    // A nested layout whose head holds what the given closure writes.
    private Closure withHead(Closure head) {
        return { t, c ->
            c.captureHead([:], tagBody { head.call(t, c) })
            c.captureBody([:]) { 'x' }
        }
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
