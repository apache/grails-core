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

import org.grails.buffer.FastStringWriter
import org.grails.buffer.StreamCharBuffer
import org.sitemesh.content.memory.InMemoryContent

import spock.lang.Specification

class Sitemesh3CapturedPageSpec extends Specification {

    void "strips the captured title element from the head"() {
        given:
        Sitemesh3CapturedPage page = pageWithHead('<meta charset="UTF-8"><title>My Page</title><link rel="x">')

        expect:
        headOf(page) == '<meta charset="UTF-8"><link rel="x">'
    }

    void "strips a title element that carries attributes"() {
        given:
        Sitemesh3CapturedPage page = pageWithHead('<title data-x="1">My Page</title><meta charset="UTF-8">')

        expect:
        headOf(page) == '<meta charset="UTF-8">'
    }

    void "elements whose names merely start with title are not treated as the title"() {
        given: 'a custom element before the real title'
        Sitemesh3CapturedPage page = pageWithHead('<titlebar>tools</titlebar><title>My Page</title><meta charset="UTF-8">')

        expect: 'only the real title is removed'
        headOf(page) == '<titlebar>tools</titlebar><meta charset="UTF-8">'
    }

    void "a head with only title-prefixed custom elements is left untouched"() {
        given:
        Sitemesh3CapturedPage page = pageWithHead('<title-x>tools</title-x><meta charset="UTF-8">')

        expect:
        headOf(page) == '<title-x>tools</title-x><meta charset="UTF-8">'
    }

    void 'a self-closing element does not start the captured title block'() {
        expect:
        headOf(pageWithHead('<title/><link><title>My Page</title>')) == '<title/><link>'
    }

    void 'the inner title stays separate from its wrapper and the remaining head'() {
        given:
        def page = new Sitemesh3CapturedPage()
        def wrapper = bufferOf('<title lang="en">Title</title>')
        page.captureTitle(bufferOf('Title'))
        page.setTitleBuffer(wrapper)
        page.setHeadBuffer(bufferOf('<link><title lang="en">Title</title>'))

        expect:
        page.titleBuffer.is(wrapper)
        page.extractedProperties.getChild('title').value == 'Title'
        headOf(page) == '<link>'
    }

    void 'forwarding a captured head carries only its meta tags in render order'() {
        given:
        def source = new Sitemesh3CapturedPage()
        source.addProperty('meta.author', 'Ada')
        source.addProperty('meta.description', 'original')
        source.addProperty('body.class', 'inner')
        source.extractedProperties.getChild('meta').getChild('author').setValue('param')
        def layout = new Sitemesh3CapturedPage()
        layout.addProperty('meta.author', 'before')

        when:
        layout.copyHeadMetadata(source)
        layout.addProperty('meta.description', 'after')

        then:
        layout.extractedProperties.getChild('meta').getChild('author').value == 'Ada'
        layout.extractedProperties.getChild('meta').getChild('description').value == 'after'
        !layout.extractedProperties.hasChild('body')
    }

    void 'forwarding a parsed head leaves its properties to the parser: #head'() {
        given: 'a parsed page, where nothing tells a tag of the head from an applyLayout param'
        def source = new InMemoryContent()
        source.extractedProperties.getChild('head').setValue(head)
        source.extractedProperties.getChild('meta').getChild('author').setValue('Ada')
        def layout = new Sitemesh3CapturedPage()
        def parent = new Sitemesh3CapturedPage()
        String output = '<head>' + head + '</head><body>text</body>'

        when:
        layout.copyHeadMetadata(source)
        layout.setHeadBuffer(bufferOf(head))
        layout.setBodyBuffer(bufferOf('text'))
        layout.setRenderedContent(output)
        parent.rememberLayout(layout)

        then:
        parent.captureFor(output) == (reuse ? layout : null)
        !layout.extractedProperties.hasChild('meta')

        where:
        head                                 | reuse
        '<meta name="author" content="Ada">' | false
        '<META charset="utf-8">'             | false
        '<link>'                             | true
    }

    void 'only reuse a nested layout when it accounts for the whole output'() {
        given:
        def parent = new Sitemesh3CapturedPage()
        def nested = new Sitemesh3CapturedPage()
        nested.setBodyBuffer(bufferOf('one'))
        nested.setRenderedContent('\n<body>one</body>')
        parent.rememberLayout(nested)

        expect:
        !parent.used
        parent.captureFor(bufferOf(output)) == (matches ? nested : null)

        where:
        output                                  | matches
        '\n<body>one</body>'                    | true
        '  \n<body>one</body>\r\n'              | true
        '\n<body>two</body>'                    | false
        '\n<body>one</body><body>two</body>'    | false
        'before\n<body>one</body>'              | false
        ''                                      | false
    }

    void 'nested reuse checks generated sections and named content at tag boundaries'() {
        given:
        def parent = new Sitemesh3CapturedPage()
        def nested = new Sitemesh3CapturedPage()
        nested.setBodyBuffer(bufferOf(body))
        String output = before + '<body>' + body + '</body>'
        nested.setRenderedContent(output)
        parent.rememberLayout(nested)

        expect:
        parent.captureFor(output) == (reuse ? nested : null)

        where:
        before                   | body                                 | reuse
        '<head><link></head>'    | 'text'                               | false
        '<body id="one"></body>' | 'text'                               | false
        ''                       | '<content tag="nav">links</content>' | false
        ''                       | '<parameter name="x" value="y"/>'    | false
        ''                       | '<metadata/><title-x/><contentbox/>' | true
        '<html>'                 | '<framesets/><sitemesh-x/>'          | true
        '<html lang="en">'       | 'text'                               | false
        '<HTML\nlang="en">'      | 'text'                               | false
        ''                       | '<title/>'                           | false
        '<head/>'                | 'text'                               | false
        ''                       | '<body/>'                            | false
        ''                       | '<meta/>'                            | false
        ''                       | '<sitemesh:write property="x"/>'     | false
        ''                       | '<SiteMesh:decorate decorator="x"/>' | false
        ''                       | '<frameset>'                         | false
        ''                       | '<frameset/>'                        | false
        ''                       | '<FRAMESET rows="1">'                | false
        ''                       | 'text<'                              | true
    }

    void 'nested reuse parses #tag even when the section was captured'() {
        given:
        def parent = new Sitemesh3CapturedPage()
        def nested = new Sitemesh3CapturedPage()
        nested.captureTitle(bufferOf('Title'))
        nested.setHeadBuffer(bufferOf('<title>Title</title>'))
        nested.setBodyBuffer(bufferOf('text'))
        String output = head + title + 'Title</title></head><body>text</body>'
        nested.setRenderedContent(output)
        parent.rememberLayout(nested)

        expect:
        parent.captureFor(output) == (reuse ? nested : null)

        where:
        head                 | title               | reuse
        '<head>'             | '<title>'           | true
        '<head profile="p">' | '<title>'           | false
        '<head>'             | '<title lang="en">' | false
        tag = head + title
    }

    void 'a reused page forwards the meta names and values that its markup has'() {
        given:
        def parent = new Sitemesh3CapturedPage()
        def nested = new Sitemesh3CapturedPage()
        nested.addProperty('meta.Author', 'A & B')
        nested.addProperty('meta.author', 'A & B')
        nested.recordMetaTag('<meta name="Author" content="A &amp; B"', 'Author', null, 'A &amp; B')
        nested.setBodyBuffer(bufferOf('text'))
        String output = '<meta name="Author" content="A &amp; B"><body>text</body>'
        nested.setRenderedContent(output)
        parent.rememberLayout(nested)
        def layout = new Sitemesh3CapturedPage()

        when:
        layout.copyHeadMetadata(parent.captureFor(output))

        then:
        layout.extractedProperties.getChild('meta').getChild('Author').value == 'A &amp; B'
        !layout.extractedProperties.getChild('meta').hasChild('author')
    }

    void 'an earlier body tag that was not written needs a parse'() {
        given:
        def parent = new Sitemesh3CapturedPage()
        def nested = new Sitemesh3CapturedPage()
        nested.recordBodyTag('<body class="unwritten"')
        nested.addProperty('body.class', 'unwritten')
        nested.recordBodyTag('<body')
        nested.setBodyBuffer(bufferOf('text'))
        nested.setRenderedContent('<body>text</body>')
        parent.rememberLayout(nested)

        expect:
        parent.captureFor('<body>text</body>') == null
    }

    void 'outer captures take precedence over an embedded layout'() {
        given:
        def parent = new Sitemesh3CapturedPage()
        def nested = new Sitemesh3CapturedPage()
        nested.setBodyBuffer(bufferOf('inner'))
        nested.setRenderedContent('<body>inner</body>')
        parent.rememberLayout(nested)
        parent.setBodyBuffer(bufferOf('outer'))

        expect:
        parent.captureFor('<body>inner</body>').is(parent)
        parent.extractedProperties.getChild('body').value == 'outer'
    }

    private Sitemesh3CapturedPage pageWithHead(String head) {
        Sitemesh3CapturedPage page = new Sitemesh3CapturedPage()
        page.setHeadBuffer(bufferOf(head))
        page.setTitleBuffer(bufferOf('My Page'))
        page.setTitleCaptured(true)
        page
    }

    private String headOf(Sitemesh3CapturedPage page) {
        page.getExtractedProperties().getChild('head').value
    }

    private StreamCharBuffer bufferOf(String value) {
        FastStringWriter writer = new FastStringWriter()
        writer.print(value)
        writer.buffer
    }
}
