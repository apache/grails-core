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
package org.grails.web.taglib

import groovy.transform.CompileStatic

import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Specification

import grails.artefact.Artefact
import grails.testing.web.UrlMappingsUnitTest
import org.grails.buffer.StreamCharBuffer
import org.grails.plugins.web.taglib.ApplicationTagLib
import org.grails.plugins.web.taglib.FormTagLib
import org.grails.taglib.GroovyPageTagWriter
import org.grails.taglib.TagBodyClosure
import org.grails.taglib.TagOutput
import org.grails.taglib.encoder.OutputEncodingStack
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * The tags that write their body straight into their own output, on their own, where the page has to capture the
 * body, and inside a tag that captures its own body, where it does not.
 */
class TagBodyStreamingSpec extends Specification implements UrlMappingsUnitTest<BodyStreamingUrlMappings> {

    private static final String STATIC_PAGE = '<%@ page compileStatic="true" %>'

    void setup() {
        mockTagLibs(ApplicationTagLib, FormTagLib, BodyStreamingTagLib, ExtendedApplicationTagLib)
    }

    void 'g:#tag renders the same whether or not its body is captured: #description'() {
        given:
        def model = [value: '<"&>', nothing: null]

        expect:
        applyTemplate(template, model) == expected
        applyTemplate("<b:capture>${template}</b:capture>", model) == expected
        applyTemplate("<b:capture><b:capture>1${template}2</b:capture></b:capture>", model) == "1${expected}2"

        and: 'a statically compiled page, which treats some expressions differently, does so either way'
        applyTemplate("${STATIC_PAGE}<b:capture>${template}</b:capture>", model) == applyTemplate("${STATIC_PAGE}${template}", model)

        where:
        tag       | description                   | template                                                                                     || expected
        'link'    | 'a text body'                 | '<g:link controller="book" action="list">Books</g:link>'                                     || '<a href="/book/list">Books</a>'
        'link'    | 'no body'                     | '<g:link controller="book" action="list"/>'                                                  || '<a href="/book/list"></a>'
        'link'    | 'an empty body'               | '<g:link controller="book" action="list"></g:link>'                                          || '<a href="/book/list"></a>'
        'link'    | 'an expression that is null'  | '<g:link controller="book" action="list">${nothing}</g:link>'                                || '<a href="/book/list"></a>'
        'link'    | 'markup and an expression'    | '<g:link controller="book" action="list"><i>${value}</i></g:link>'                           || '<a href="/book/list"><i>&lt;&quot;&amp;&gt;</i></a>'
        'link'    | 'a raw expression'            | '<g:link controller="book" action="list">${raw(value)}</g:link>'                             || '<a href="/book/list"><"&></a>'
        'link'    | 'a long body'                 | '<g:link controller="book" action="list">' + 'x' * 3000 + '${value}</g:link>'                || '<a href="/book/list">' + 'x' * 3000 + '&lt;&quot;&amp;&gt;</a>'
        'link'    | 'a body closure'              | '${raw(g.link(controller: "book", action: "list") { "Click" })}'                              || '<a href="/book/list">Click</a>'
        'link'    | 'a string body'               | '${raw(g.link(controller: "book", action: "list", "Click"))}'                                || '<a href="/book/list">Click</a>'
        'link'    | 'its own codec'               | '<g:link controller="book" action="list" encodeAs="Raw"><i>${value}</i></g:link>'            || '<a href="/book/list" encodeAs="Raw"><i><"&></i></a>'
        'withTag' | 'a nested tag'                | '<g:withTag name="p">a<g:withTag name="i">${value}</g:withTag>b</g:withTag>'                 || '<p>a<i>&lt;&quot;&amp;&gt;</i>b</p>'
        'withTag' | 'a link'                      | '<g:withTag name="p"><g:link controller="book" action="list">x</g:link></g:withTag>'         || '<p><a href="/book/list">x</a></p>'
        'form'    | 'markup and a field'          | '<g:form controller="book" action="list"><i>${value}</i><g:textField name="q"/></g:form>'    || '<form action="/book/list" method="post" ><i>&lt;&quot;&amp;&gt;</i><input type="text" name="q" value="" id="q" /></form>'
        'withTag' | 'encoded markup'              | '<g:applyCodec staticPartsCodec="HTML"><g:withTag name="p"><i>${value}</g:withTag></g:applyCodec>' || '<p>&lt;i&gt;&lt;&quot;&amp;&gt;</p>'
        'withTag' | 'output encoded as a whole'   | '<g:applyCodec taglibCodec="HTML"><g:withTag name="p"><i>${value}</g:withTag></g:applyCodec>'      || '&lt;p&gt;&lt;i&gt;&lt;&quot;&amp;&gt;&lt;/p&gt;'
    }

    void 'the body of g:#tag is isolated from the outer buffer and from previous tag bodies'() {
        given: 'a page that prints which writer the outer tag uses, and which one consecutive tag bodies use'
        def template = "<b:target/>|${open}<b:target/>${close}${open}<b:target/>${close}"

        when: 'inside a buffered capture tag'
        def (outer, firstInner, secondInner) = targets(applyTemplate("<b:capture>${template}</b:capture>"))

        then:
        firstInner != outer
        secondInner != outer
        secondInner != firstInner

        when: 'writing directly to the response'
        (outer, firstInner, secondInner) = targets(applyTemplate(template))

        then:
        firstInner != outer
        secondInner != outer
        secondInner != firstInner

        where:
        tag       | open                                          | close
        'link'    | '<g:link controller="book" action="list">'    | '</g:link>'
        'withTag' | '<g:withTag name="p">'                        | '</g:withTag>'
        'form'    | '<g:form controller="book" action="list">'    | '</g:form>'
    }

    void 'a retained Writable writer in g:link does not corrupt a subsequent g:link body'() {
        given:
        Writer savedWriter = null
        Writable retaining = { Writer w ->
            savedWriter = w
            w.write('one')
            w
        } as Writable
        Writable triggerStale = { Writer w ->
            savedWriter.write('stale')
            w
        } as Writable

        when:
        String rendered = applyTemplate(
                '<g:link controller="book" action="list">${raw(first)}</g:link>${raw(poke)}<g:link controller="book" action="list">two</g:link>',
                [first: retaining, poke: triggerStale]
        )

        then:
        savedWriter != null
        rendered == '<a href="/book/list">one</a><a href="/book/list">two</a>'
    }

    void 'g:link preserves deferred output from an empty sub-buffer populated after the tag finishes'() {
        given:
        def deferred = new StreamCharBuffer()
        deferred.preferSubChunkWhenWritingToOtherBuffer = true
        Writable populateDeferred = { Writer w ->
            deferred.writer.write('later')
            deferred.writer.flush()
            w
        } as Writable

        expect:
        applyTemplate(
                '<b:capture><g:link controller="book" action="list">${raw(deferred)}</g:link>${raw(populate)}</b:capture>',
                [deferred: deferred, populate: populateDeferred]
        ) == '<a href="/book/list">later</a>'
    }

    void 'a large body followed by another tag preserves the first body intact'() {
        given:
        String large = 'x' * 3000

        expect:
        applyTemplate('<b:capture><g:link controller="book" action="list">${large}</g:link><g:link controller="book" action="list">next</g:link></b:capture>', [large: large]) ==
                "<a href=\"/book/list\">${large}</a><a href=\"/book/list\">next</a>"
    }

    void 'g:link writes #description'() {
        given:
        def model = [value: '<"&>', nothing: null]

        expect:
        applyTemplate(template, model) == expected
        applyTemplate("<b:capture>${template}</b:capture>", model) == expected

        where:
        description                             | template                                                                                                     || expected
        'attributes in their order'             | '<g:link title="t" controller="book" class="c" action="list" rel="r">x</g:link>'                              || '<a href="/book/list" title="t" class="c" rel="r">x</a>'
        'attribute values encoded'              | '<g:link controller="book" action="list" title="${value}">x</g:link>'                                         || '<a href="/book/list" title="&lt;&quot;&amp;&gt;">x</a>'
        'encoded attribute values once'         | '<g:link controller="book" action="list" title="${value.encodeAsHTML()}">x</g:link>'                          || '<a href="/book/list" title="&lt;&quot;&amp;&gt;">x</a>'
        'an attribute built from text'          | '<g:link controller="book" action="list" title="a ${value}">x</g:link>'                                       || '<a href="/book/list" title="a &lt;&quot;&amp;&gt;">x</a>'
        'other values as text'                  | '<g:link controller="book" action="list" tabindex="${1}" data-list="${[1, 2]}" data-on="${true}">x</g:link>'  || '<a href="/book/list" tabindex="1" data-list="[1, 2]" data-on="true">x</a>'
        'an empty attribute for null'           | '<g:link controller="book" action="list" title="${nothing}">x</g:link>'                                       || '<a href="/book/list" title="">x</a>'
        'elementId as the id, before the others' | '<g:link class="c" elementId="e" controller="book" action="list">x</g:link>'                                  || '<a href="/book/list" id="e" class="c">x</a>'
        'the attributes in its params'          | '<g:link controller="book" action="list" params="${[q: 1, attrs: [class: value, rel: null]]}">x</g:link>'      || '<a href="/book/list?q=1" class="&lt;&quot;&amp;&gt;" rel="">x</a>'
        'its own attributes before those'       | '<g:link title="t" controller="book" action="list" params="${[attrs: [class: \'c\']]}">x</g:link>'             || '<a href="/book/list" title="t" class="c">x</a>'
        'the attributes of a named mapping'     | '<link:productDetail attrs="[class: \'c\']" productName="scotch">x</link:productDetail>'                      || '<a href="/showProduct/scotch" class="c">x</a>'
        'the event as a parameter'              | '<g:link controller="book" action="list" event="buy" params="${[q: 1]}">x</g:link>'                           || '<a href="/book/list?q=1&amp;_eventId=buy">x</a>'
    }

    void 'g:link invokes custom encodeAsHTML() on #description'() {
        given:
        def model = [value: value]

        expect:
        applyTemplate('<g:link controller="book" action="list" title="${value}">x</g:link>', model) == "<a href=\"/book/list\" title=\"${expected}\">x</a>"
        applyTemplate('<b:capture><g:link controller="book" action="list" title="${value}">x</g:link></b:capture>', model) == "<a href=\"/book/list\" title=\"${expected}\">x</a>"
        applyTemplate('<g:link controller="book" action="list" params="${[attrs: [title: value]]}">x</g:link>', model) == "<a href=\"/book/list\" title=\"${expected}\">x</a>"

        where:
        description                | value                    || expected
        'an ordinary custom type'  | new Money()              || 'OWN'
        'a custom Number subclass' | new CustomNumber(42)     || 'CUSTOM'
        'a custom CharSequence'    | new CustomCharSequence('plain') || 'CUSTOM'
    }

    void 'g:img converts custom attribute values to String before HTML encoding'() {
        given:
        def model = [num: new CustomNumber(42), seq: new CustomCharSequence('plain')]

        expect:
        applyTemplate('<g:img uri="/images/logo.png" title="${num}" alt="${seq}"/>', model) == '<img src="/images/logo.png" title="42" alt="plain" />'
    }

    void 'g:createLink adds parameters for an event only'() {
        given:
        def params = [q: 1]

        expect: 'the parameters it was given are as they were'
        applyTemplate('${raw(g.createLink(controller: "book", action: "list", params: p))}', [p: params]) == '/book/list?q=1'
        params == [q: 1]

        and:
        applyTemplate('<g:createLink controller="book" action="list" event="buy"/>') == '/book/list?_eventId=buy'
        applyTemplate('<g:createLink url="${[controller: \'book\', action: \'list\', event: \'buy\']}"/>') == '/book/list?_eventId=buy'
    }

    void 'g:createLink has the response add the session id when that is enabled'() {
        given:
        def tagLib = applicationContext.getBean(ApplicationTagLib.name, ApplicationTagLib)
        tagLib.useJsessionId = true
        RequestContextHolder.setRequestAttributes(new GrailsWebRequest(request, new JsessionIdMockHttpServletResponse(), servletContext))

        expect:
        tagLib.createLink(controller: 'book', action: 'list') == '/book/list;jsessionid=test'

        cleanup:
        tagLib.useJsessionId = false
        RequestContextHolder.setRequestAttributes(webRequest)
    }

    void 'a tag library that extends ApplicationTagLib renders its links'() {
        expect:
        applyTemplate('<ext:link controller="book" action="list" title="t">x</ext:link>') == '<a href="/extended/book/list" title="t">x</a>'
    }

    void 'attrsToString encodes the values, and leaves out those that are null'() {
        expect:
        ApplicationTagLib.attrsToString(attrs) == expected

        where:
        attrs                                       || expected
        [title: '<"&>', none: null, tabindex: 1]    || ' title="&lt;&quot;&amp;&gt;" tabindex="1"'
        [title: "a ${1}"]                           || ' title="a 1"'
        [:]                                         || ''
        null                                        || ''
    }

    void 'withTag isolates tentative body from draining writeTo on the outer buffer'() {
        given:
        def tagLib = applicationContext.getBean(ApplicationTagLib.name, ApplicationTagLib)
        def outer = new GroovyPageTagWriter()
        outer << 'header'
        def copy = new StringWriter()
        def previousStack = OutputEncodingStack.currentStack(false)
        def stack = OutputEncodingStack.currentStack(true, outer, false, true)
        def body = new TagBodyClosure(this, stack.outputContext, { ->
            tagLib.out << 'partial'
            outer.buffer.writeTo(copy, false, true)
            throw new IllegalStateException('failed')
        })

        when:
        try {
            writeParagraph(tagLib, body)
        } catch (IllegalStateException e) {
            assert e.message == 'failed'
            outer << 'fallback'
        }

        then:
        copy.toString() == 'header<p>'
        outer.toString() == 'fallback'

        cleanup:
        stack?.pop()
        stack?.outputContext?.currentOutputEncodingStack = previousStack
    }

    void 'withTag isolates tentative body from non-draining writeTo, toString, and toCharArray on the outer buffer'() {
        given:
        def tagLib = applicationContext.getBean(ApplicationTagLib.name, ApplicationTagLib)
        def outer = new GroovyPageTagWriter()
        outer << 'header'
        def copy = new StringWriter()
        String seenToString = null
        String seenCharArray = null
        def previousStack = OutputEncodingStack.currentStack(false)
        def stack = OutputEncodingStack.currentStack(true, outer, false, true)
        def body = new TagBodyClosure(this, stack.outputContext, { ->
            tagLib.out << 'partial'
            outer.buffer.writeTo(copy, false, false)
            seenToString = outer.buffer.toString()
            seenCharArray = new String(outer.buffer.toCharArray())
            throw new IllegalStateException('failed')
        })

        when:
        try {
            writeParagraph(tagLib, body)
        } catch (IllegalStateException e) {
            assert e.message == 'failed'
            outer << 'fallback'
        }

        then:
        copy.toString() == 'header<p>'
        seenToString == 'header<p>'
        seenCharArray == 'header<p>'
        outer.toString() == 'header<p>fallback'

        cleanup:
        stack?.pop()
        stack?.outputContext?.currentOutputEncodingStack = previousStack
    }

    void 'withTag isolates tentative body when outer buffer connects to a target writer during the body'() {
        given:
        def tagLib = applicationContext.getBean(ApplicationTagLib.name, ApplicationTagLib)
        def outer = new GroovyPageTagWriter()
        outer << 'header'
        def target = new StringWriter()
        def previousStack = OutputEncodingStack.currentStack(false)
        def stack = OutputEncodingStack.currentStack(true, outer, false, true)
        def body = new TagBodyClosure(this, stack.outputContext, { ->
            outer.buffer.connectTo(target, true)
            tagLib.out << 'partial'
            throw new IllegalStateException('failed')
        })

        when:
        try {
            writeParagraph(tagLib, body)
        } catch (IllegalStateException e) {
            assert e.message == 'failed'
            outer << 'fallback'
            outer.flush()
        }

        then:
        target.toString() == 'header<p>fallback'

        cleanup:
        stack?.pop()
        stack?.outputContext?.currentOutputEncodingStack = previousStack
    }

    void 'withTag preserves direct writes to the retained outer writer when the body throws or succeeds'() {
        given:
        def tagLib = applicationContext.getBean(ApplicationTagLib.name, ApplicationTagLib)
        def outer = new GroovyPageTagWriter()
        outer << 'header'
        def previousStack = OutputEncodingStack.currentStack(false)
        def stack = OutputEncodingStack.currentStack(true, outer, false, true)
        def body = new TagBodyClosure(this, stack.outputContext, { ->
            tagLib.out << 'partial'
            outer << 'notice'
            if (shouldThrow) {
                throw new IllegalStateException('failed')
            }
        })

        when:
        try {
            writeParagraph(tagLib, body)
        } catch (IllegalStateException e) {
            assert e.message == 'failed'
            outer << 'fallback'
        }

        then:
        outer.toString() == expected

        cleanup:
        stack?.pop()
        stack?.outputContext?.currentOutputEncodingStack = previousStack

        where:
        shouldThrow || expected
        true        || 'header<p>noticefallback'
        false       || 'header<p>noticepartial</p>'
    }

    void 'withTag discards a failed body with a reader opened #readAt'() {
        given:
        def tagLib = applicationContext.getBean(ApplicationTagLib.name, ApplicationTagLib)
        def writer = new GroovyPageTagWriter()
        writer << 'header'
        if (readAt == 'before') {
            writer.buffer.reader.withCloseable { assert it.read() == (int) 'h' }
        }
        def previousStack = OutputEncodingStack.currentStack(false)
        def stack = OutputEncodingStack.currentStack(true, writer, false, true)
        def body = new TagBodyClosure(this, stack.outputContext, { ->
            tagLib.out << 'partial'
            if (readAt == 'during') {
                writer.buffer.reader.withCloseable { assert it.read() == (int) 'h' }
            }
            throw new IllegalStateException('failed')
        })

        when:
        try {
            writeParagraph(tagLib, body)
        } catch (IllegalStateException e) {
            assert e.message == 'failed'
            writer << 'fallback'
        }

        then:
        writer.toString() == 'header<p>fallback'

        cleanup:
        stack?.pop()
        stack?.outputContext?.currentOutputEncodingStack = previousStack

        where:
        readAt << ['never', 'before', 'during']
    }

    void 'a buffered tag body that writes before throwing discards its partial output when caught'() {
        given:
        String longPrefix = 'p' * 2000

        expect: 'a caller tag that catches around the whole tag sees only its fallback'
        applyTemplate('<b:capture><b:catchFallback><g:link controller="book" action="list">prefix<b:fail/></g:link></b:catchFallback></b:capture>') == 'fallback'

        and: 'a caller catching around a streamed body sees no partial body output written before the exception'
        applyTemplate('<b:capture><b:catchBody>prefix<b:fail/></b:catchBody></b:capture>') == 'fallback'
        applyTemplate('<b:capture>before|<b:catchBody>${longPrefix}<g:link controller="book" action="list">nested</g:link><b:fail/></b:catchBody>|after</b:capture>', [longPrefix: longPrefix]) == 'before|fallback|after'
        applyTemplate('<b:capture><% try { %><g:link controller="book" action="list">prefix<b:fail/></g:link><% } catch (RuntimeException ignored) { %>fallback<% } %></b:capture>') == '<a href="/book/list">fallback'
    }

    // Invoke the tag itself, bypassing the dynamic tag call that captures the entire element.
    @CompileStatic
    private static void writeParagraph(ApplicationTagLib tagLib, Closure body) {
        tagLib.withTag([name: 'p'], body)
    }

    private static List<String> targets(String output) {
        output.findAll(/#\d+/)
    }
}

@Artefact('TagLib')
class BodyStreamingTagLib {

    static namespace = 'b'

    Closure capture = { attrs, body ->
        out << body()
    }

    Closure catchFallback = { attrs, body ->
        try {
            out << body()
        }
        catch (RuntimeException ignored) {
            out << 'fallback'
        }
    }

    Closure catchBody = { attrs, body ->
        try {
            TagOutput.writeBody(out, body)
        }
        catch (RuntimeException ignored) {
            out << 'fallback'
        }
    }

    Closure fail = { attrs ->
        throw new IllegalStateException('boom')
    }

    Closure target = { attrs ->
        out << '#' << System.identityHashCode(OutputEncodingStack.currentStack().currentOriginalWriter)
    }
}

@Artefact('TagLib')
class ExtendedApplicationTagLib extends ApplicationTagLib {

    static namespace = 'ext'

    @Override
    def createLink(Map attrs) {
        "/extended${super.createLink(attrs)}"
    }
}

@Artefact('UrlMappings')
class BodyStreamingUrlMappings {

    static mappings = {
        "/$controller/$action?/$id?"()

        name productDetail: "/showProduct/$productName/$flavor?" {
            controller = 'product'
            action = 'show'
        }
    }
}

class Money {

    def encodeAsHTML() {
        'OWN'
    }

    @Override
    String toString() {
        '<5>'
    }
}

class CustomNumber extends Number {

    private final int value

    CustomNumber(int value) {
        this.value = value
    }

    def encodeAsHTML() {
        'CUSTOM'
    }

    @Override
    int intValue() {
        value
    }

    @Override
    long longValue() {
        value
    }

    @Override
    float floatValue() {
        value
    }

    @Override
    double doubleValue() {
        value
    }

    @Override
    String toString() {
        Integer.toString(value)
    }
}

class CustomCharSequence implements CharSequence {

    private final String text

    CustomCharSequence(String text) {
        this.text = text
    }

    def encodeAsHTML() {
        'CUSTOM'
    }

    @Override
    int length() {
        text.length()
    }

    @Override
    char charAt(int index) {
        text.charAt(index)
    }

    @Override
    CharSequence subSequence(int start, int end) {
        text.subSequence(start, end)
    }

    @Override
    String toString() {
        text
    }
}
