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

import org.sitemesh.DecoratorSelector
import org.sitemesh.content.Content

import org.springframework.web.servlet.View
import org.springframework.web.servlet.ViewResolver

import spock.lang.Specification

import grails.artefact.TagLibrary
import grails.gsp.TagLib
import grails.testing.web.taglib.TagLibUnitTest
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.plugins.sitemesh3.CaptureAwareContentProcessor
import org.grails.plugins.sitemesh3.Sitemesh3CapturedPage
import org.grails.plugins.sitemesh3.Sitemesh3LayoutTagLib
import org.grails.web.util.WebUtils

/**
 * Renders compiled GSPs, with the capture tags that the layout preprocessor adds, and
 * checks that an outer layout reads the same properties from a nested layout whether
 * its capture is reused or its HTML is parsed by SiteMesh.
 */
class NestedLayoutGspSpec extends Specification implements TagLibUnitTest<RenderSitemeshTagLib> {

    private static final String CAPTURE = '<%@ page grailsLayoutPreprocess="true" %>'

    Map<String, String> layouts = [:]
    Map<String, Content> decorated = [:]

    void setup() {
        mockTagLibs(Sitemesh3LayoutTagLib, RewritingTagLib)
        views['/shared/_item.gsp'] = '<i>${item}</i>'
        tagLib.contentProcessor = new CaptureAwareContentProcessor()
        tagLib.decoratorSelector = { content, context ->
            String name = request.getAttribute(WebUtils.LAYOUT_ATTRIBUTE)
            decorated[name] = content
            ['/layouts/' + name] as String[]
        } as DecoratorSelector
        tagLib.viewResolver = { String path, Locale locale ->
            return { model, req, resp ->
                String name = path.substring('/layouts/'.length())
                applicationContext.getBean(GroovyPagesTemplateEngine)
                        .createTemplate(CAPTURE + layouts[name], name + layouts[name].hashCode())
                        .make(model ?: [:]).writeTo(resp.writer)
            } as View
        } as ViewResolver
    }

    void cleanup() {
        views.clear()
    }

    void 'a tag that changes what it wraps changes #property for the outer layout'() {
        expect:
        read(property, layout) == expected
        !reused
        read(property, layout, true) == expected

        where:
        property     | expected        | layout
        'body'       | 'New book'      | '<r:rewrite from="Old draft" to="New book"><body>Old draft</body></r:rewrite>'
        'body.class' | 'new'           | '<r:rewrite from="old" to="new"><body class="old">x</body></r:rewrite>'
        'title'      | 'New book'      | '<head><r:rewrite from="Old draft" to="New book"><title>Old draft</title></r:rewrite></head><body>x</body>'
        'title'      | 'New book'      | '<r:rewrite from="Old draft" to="New book"><head><title>Old draft</title></head><body>x</body></r:rewrite>'
        'head'       | '<link b>'      | '<r:rewrite from="link a" to="link b"><head><link a></head></r:rewrite><body>x</body>'
        'meta.author' | 'Ada'          | '<head><r:rewrite from="Bob" to="Ada"><meta name="author" content="Bob"></r:rewrite></head><body>x</body>'
        'body'       | 'cut'           | '<r:rewrite from=" short" to=""><body>cut short</body></r:rewrite>'
        'title'      | 'missing'       | '<head><r:discard><title>Gone</title></r:discard></head><body>x</body>'
        'meta.author' | 'missing'      | '<head><r:discard><meta name="author" content="Gone"></r:discard></head><body>x</body>'
        'body.class' | 'missing'       | '<r:discard><body class="gone">x</body></r:discard><body>x</body>'
    }

    void 'the outer layout reads #property as SiteMesh names it from #metas'() {
        expect:
        read(property, "<head>${metas}</head><body>x</body>") == expected
        reused
        read(property, "<head>${metas}</head><body>x</body>", true) == expected
        !reused

        and: 'the same tags in the page, forwarded by the inner layout'
        read(property, '<head><g:layoutHead/></head><body>x</body>', false, "<head>${metas}</head><body>page</body>") == expected
        reused

        where:
        property                       | expected    | metas
        'meta.author'                  | 'First'     | '<meta name="author" content="First"><meta name="Author" content="Second">'
        'meta.author'                  | 'First'     | '<meta name="Author" content="Second"><meta name="author" content="First">'
        'meta.Author'                  | 'Second'    | '<meta name="author" content="First"><meta name="Author" content="Second">'
        'meta.author'                  | 'missing'   | '<meta name="Author" content="Second">'
        'meta.Author'                  | 'A &amp; B' | '<meta name="Author" content="A & B">'
        'meta.author'                  | 'missing'   | '<meta name="Author" content="A & B">'
        'meta.author'                  | 'Second'    | '<meta name="author" content="First"><meta name="author" content="Second">'
        'meta.author'                  | 'missing'   | '<meta name="author" content="First"><meta name="author">'
        'meta.a&amp;b'                 | 'Book'      | '<meta name="a&b" content="Book">'
        'meta.a&b'                     | 'missing'   | '<meta name="a&b" content="Book">'
        'meta.DC.title'                | 'missing'   | '<meta name="DC.title" content="Book">'
        'meta.twitter:card'            | 'Book'      | '<meta name="twitter:card" content="Book"/>'
        'meta.http-equiv.Content-Type' | 'Book'      | '<meta http-equiv="Content-Type" content="Book">'
        'meta.http-equiv.content-type' | 'missing'   | '<meta http-equiv="Content-Type" content="Book">'
        'meta.http-equiv.Content-Type' | 'missing'   | '<meta http-equiv="content-type" content="Book">'
    }

    void 'forwarding the head of a reused layout keeps the meta names and values from its markup'() {
        given:
        layouts.inner = '<head><meta name="Author" content="A & B"></head><body>inner</body>'
        layouts.middle = "<g:applyLayout name=\"outer\" parse=\"${parse}\">" +
                '<head><g:layoutHead/></head><body><g:layoutBody/></body></g:applyLayout>'
        layouts.outer = "<body>[<g:pageProperty name=\"${property}\" default=\"missing\"/>]</body>"

        when:
        String output = applyTemplate(CAPTURE +
                '<g:applyLayout name="middle"><g:applyLayout name="inner"><body>page</body></g:applyLayout></g:applyLayout>')

        then:
        output == "<body>[${expected}]</body>"
        decorated.middle instanceof Sitemesh3CapturedPage
        (decorated.outer instanceof Sitemesh3CapturedPage) == !parse

        where:
        property      | parse || expected
        'meta.Author' | false || 'A &amp; B'
        'meta.Author' | true  || 'A &amp; B'
        'meta.author' | false || 'missing'
        'meta.author' | true  || 'missing'
    }

    void 'a tag that SiteMesh skips supplies no #property: #layout'() {
        expect:
        read(property, layout) == expected
        !reused
        read(property, layout, true) == expected

        where:
        property      | expected                     | layout
        'meta.author' | 'missing'                    | '<head><!--<meta name="author" content="Book">--></head><body>x</body>'
        'meta.author' | 'Book'                       | '<head><!--[if IE]><meta name="author" content="Book"><![endif]--></head><body>x</body>'
        'title'       | 'missing'                    | '<head><!--<title>Hidden</title>--></head><body>x</body>'
        'title'       | 'Shown'                      | '<head><!--<title>Hidden</title>--><title>Shown</title></head><body>x</body>'
        'body.class'  | 'missing'                    | '<!--<body class="hidden">Hidden</body>-->text'
        'body'        | 'Shown'                      | '<!--<body>Hidden</body>--><body>Shown</body>'
        'body'        | 'a<!-- </body> -->b'         | '<body>a<!-- </body> -->b</body>'
        'meta.author' | 'missing'                    | '<head><script>var s = \'<meta name="author" content="Book">\';</script></head><body>x</body>'
        'title'       | 'missing'                    | '<head><xmp><title>Hidden</title></xmp></head><body>x</body>'
        'meta.author' | 'missing'                    | '<head><![CDATA[<meta name="author" content="Book">]]></head><body>x</body>'
    }

    void 'body attributes with a dotted name keep the name that SiteMesh gives them'() {
        given:
        String layout = '<body data.x="1">x</body>'

        expect:
        read('body.data.x', layout) == 'missing'
        read('body.data.x', layout, true) == 'missing'
    }

    void 'an ordinary layout is reused without a parse and has the same #property as a parsed one'() {
        given:
        String layout = '<!DOCTYPE html>\n<html><head><meta charset="UTF-8"/><meta name="layout" content="main"/>' +
                '<meta http-equiv="Content-Type" content="text/html"/><script src="a.js"></script><g:layoutHead/>' +
                '<title>Book <g:layoutTitle/></title></head><body class="wide" data-a="1 & 2"><g:if test="${true}">yes</g:if>' +
                '<g:each in="${[1, 2]}" var="n"><b>${n}</b></g:each>' +
                '<g:render template="/shared/item" model="[item: \'three\']"/><g:layoutBody/></body></html>'
        String page = '<head><title>Page</title><meta name="viewport" content="wide"></head><body>text ${1 + 1}</body>'

        when:
        String actual = read(property, layout, false, page)

        then:
        reused
        actual == expected

        and:
        read(property, layout, true, page) == expected
        !reused

        where:
        property                       | expected
        'title'                        | 'Book Page'
        'meta.layout'                  | 'main'
        'meta.viewport'                | 'wide'
        'meta.http-equiv.Content-Type' | 'text/html'
        'body.class'                   | 'wide'
        'body.data-a'                  | '1 &amp; 2'
        'body'                         | 'yes<b>1</b><b>2</b><i>three</i>text 2'
        'head'                         | '<meta charset="UTF-8"/><meta name="layout" content="main"/><meta http-equiv="Content-Type" ' +
                'content="text/html"/><script src="a.js"></script><meta name="viewport" content="wide">'
    }

    void 'a tag that writes its body unchanged keeps the capture reusable'() {
        given:
        String layout = '<r:rewrite from="absent" to="other"><head><title>Title</title></head><body class="a">x</body></r:rewrite>'

        expect:
        read('title', layout) == 'Title'
        reused
    }

    private boolean isReused() {
        decorated.outer instanceof Sitemesh3CapturedPage
    }

    private String read(String property, String layout, boolean parse = false, String page = '<body>page</body>') {
        layouts.inner = layout
        layouts.outer = "<body>[<g:pageProperty name=\"${property}\" default=\"missing\"/>]</body>"
        String output = applyTemplate(CAPTURE + "<g:applyLayout name=\"outer\" parse=\"${parse}\">" +
                "<g:applyLayout name=\"inner\">${page}</g:applyLayout></g:applyLayout>")
        assert output.startsWith('<body>[') && output.endsWith(']</body>')
        output.substring('<body>['.length(), output.length() - ']</body>'.length())
    }
}

@TagLib
class RewritingTagLib implements TagLibrary {

    static String namespace = 'r'

    def rewrite(Map attrs, Closure body) {
        out << body().toString().replace(attrs.from.toString(), attrs.to.toString())
    }

    def discard(Map attrs, Closure body) {
        body()
    }
}
