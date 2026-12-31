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
package org.grails.plugins.sitemesh3

import org.sitemesh.content.memory.InMemoryContent
import org.sitemesh.webapp.WebAppContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.context.request.RequestContextHolder

import org.grails.buffer.FastStringWriter
import org.grails.buffer.GrailsPrintWriter
import org.grails.encoder.impl.StandaloneCodecLookup
import org.grails.taglib.TagBodyClosure
import org.grails.taglib.TagMethodInvoker
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.web.servlet.mvc.GrailsWebRequest

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Verifies that the compile-time capture tags shipped by
 * {@link Sitemesh3LayoutTagLib} are defined as method handlers rather than
 * closure fields, so the GSP dispatch produced by {@code GrailsLayoutPreprocessor}
 * uses the faster reflective method-invocation path instead of cloning a closure
 * on every page render.
 */
class Sitemesh3LayoutTagLibSpec extends Specification {

    static final List<String> TAGS = [
            'captureHead',
            'captureBody',
            'captureTitle',
            'wrapTitleTag',
            'captureMeta',
            'captureContent',
            'parameter',
    ]

    @Unroll
    def "tag [#tag] is defined as a method handler, not a closure field"() {
        given:
        Sitemesh3LayoutTagLib tagLib = new Sitemesh3LayoutTagLib()

        expect: 'the tag is discovered as an invokable method'
        TagMethodInvoker.hasInvokableTagMethod(tagLib, tag)

        and: 'no closure field of the same name shadows it'
        TagMethodInvoker.getClosureTagProperty(tagLib, tag) == null

        where:
        tag << TAGS
    }

    def "every shipped tag is reported as an invokable method name"() {
        expect:
        TagMethodInvoker.getInvokableTagMethodNames(Sitemesh3LayoutTagLib).containsAll(TAGS)
    }

    def "an attribute value of a captured tag is encoded"() {
        given: 'the layout preprocessor rewrites the <body> of a decorated page to a capture tag, so'
        Sitemesh3LayoutTagLib tagLib = new Sitemesh3LayoutTagLib(codecLookup: codecLookup())
        FastStringWriter out = new FastStringWriter()

        when: 'its attributes are written here rather than by the page'
        tagLib.captureTagContent(new GrailsPrintWriter(out), 'body', [class: '"><script>x</script>'], null)

        then: 'the value stays inside the attribute instead of closing it and opening a tag'
        !out.toString().contains('<script>')
        out.toString().contains('&quot;&gt;&lt;script&gt;')
    }

    void 'attribute properties keep source values until the rendered markup is reused'() {
        given:
        def tags = new Sitemesh3LayoutTagLib(codecLookup: codecLookup())
        def page = new Sitemesh3CapturedPage()
        def request = new MockHttpServletRequest()
        request.setAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE, page)
        if (decorating) {
            request.setAttribute(WebAppContext.CONTENT_KEY, new InMemoryContent())
        }
        def webRequest = new GrailsWebRequest(request, new MockHttpServletResponse(), request.servletContext)
        webRequest.out = new StringWriter()
        RequestContextHolder.setRequestAttributes(webRequest)

        when:
        tags.captureMeta([name: 'Description', content: 'A & B "sample"'], null)
        tags.captureMeta(['http-equiv': 'refresh', content: '1;url=/?a&b'], null)
        tags.captureBody([title: 'A & B "sample"', onload: null]) { 'text' }
        tags.out.flush()
        String output = GrailsWebRequest.lookup().out.toString()
        if (materialized) {
            page.extractedProperties
        }

        then:
        output == '<meta name="Description" content="A &amp; B &quot;sample&quot;">' +
                '<meta http-equiv="refresh" content="1;url=/?a&amp;b">' +
                '<body title="A &amp; B &quot;sample&quot;" onload="">text</body>'
        !materialized || page.extractedProperties.getChild('body').getChild('title').value == 'A & B "sample"'
        !materialized || page.extractedProperties.getChild('meta').getChild('description').value == 'A & B "sample"'

        when:
        page.setRenderedContent(output)
        def parent = new Sitemesh3CapturedPage()
        parent.rememberLayout(page)
        def reused = parent.captureFor(output)

        then:
        reused.is(page)
        reused.extractedProperties.getChild('body').getChild('title').value == 'A &amp; B &quot;sample&quot;'
        reused.extractedProperties.getChild('body').getChild('onload').value == ''
        reused.extractedProperties.getChild('meta').getChild('Description').value == 'A &amp; B &quot;sample&quot;'
        !reused.extractedProperties.getChild('meta').getChild('description').hasValue()
        reused.extractedProperties.getChild('meta').getChild('http-equiv').getChild('refresh').value == '1;url=/?a&amp;b'

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        decorating | materialized
        false      | false
        false      | true
        true       | false
        true       | true
    }

    void 'reusing meta tags matches emitted tags independently of aliases and duplicate names'() {
        given:
        def tags = new Sitemesh3LayoutTagLib()
        def page = new Sitemesh3CapturedPage()
        def request = new MockHttpServletRequest()
        request.setAttribute(Sitemesh3CapturedPage.REQUEST_ATTRIBUTE, page)
        def webRequest = new GrailsWebRequest(request, new MockHttpServletResponse(), request.servletContext)
        webRequest.out = new StringWriter()
        RequestContextHolder.setRequestAttributes(webRequest)

        when:
        tags.captureHead([:], new TagBodyClosure(this, OutputContextLookupHelper.lookupOutputContext(), {
            tags.captureMeta([name: 'Author', content: 'first'], null)
            tags.captureMeta([name: 'Author', content: 'second'], null)
            tags.captureMeta([charset: 'UTF-8'], null)
        }))
        tags.captureBody([:]) { 'text' }
        tags.out.flush()
        String output = GrailsWebRequest.lookup().out.toString()
        page.setRenderedContent(output)
        def parent = new Sitemesh3CapturedPage()
        parent.rememberLayout(page)

        then:
        parent.captureFor(output).is(page)
        page.extractedProperties.getChild('meta').getChild('Author').value == 'second'
        !page.extractedProperties.getChild('meta').getChild('author').hasValue()

        cleanup:
        RequestContextHolder.resetRequestAttributes()
    }

    void 'literal capture retains the original string and existing buffers stay reusable'() {
        given:
        def tags = new Sitemesh3LayoutTagLib()
        String text = new String('literal')

        when:
        def captured = tags.wrapContentInBuffer { text }

        then:
        captured.toString().is(text)
        captured.preferSubChunkWhenWritingToOtherBuffer
        tags.wrapContentInBuffer(captured).is(captured)
    }

    private static StandaloneCodecLookup codecLookup() {
        new StandaloneCodecLookup().tap { it.afterPropertiesSet() }
    }
}
