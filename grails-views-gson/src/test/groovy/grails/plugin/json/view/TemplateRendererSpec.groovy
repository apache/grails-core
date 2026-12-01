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
package grails.plugin.json.view

import grails.plugin.json.builder.JsonOutput
import grails.plugin.json.view.api.GrailsJsonViewHelper
import grails.plugin.json.view.api.internal.TemplateRenderer
import grails.plugin.json.view.test.JsonViewTest
import spock.lang.Specification

/**
 * Created by graemerocher on 13/04/16.
 */
class TemplateRendererSpec extends Specification implements JsonViewTest {

    void "Test template renderer calls the correct render method"() {
        given:"A template renderer"

        def mockViewHelper = Mock(GrailsJsonViewHelper)
        def tmpl = new TemplateRenderer(mockViewHelper)

        def o = new Object()
        when:
        tmpl.foo(o)

        then:
        1 * mockViewHelper.render([template:"foo", model:[foo:o, object:o]])

        when:
        tmpl."/foo/foo"(o)

        then:
        1 * mockViewHelper.render([template:"/foo/foo", model:[foo:o, object: o]])

        when:
        tmpl."/foo/foo"(null)

        then:
        0 * mockViewHelper.render([template:"/foo/foo", model:[foo:o]])

        when:
        tmpl.foo(null)

        then:
        0 * mockViewHelper.render([template:"foo", model:[foo:null]])

        when:
        tmpl.foo([o])

        then:
        1 * mockViewHelper.render([template:"foo", var:'foo', collection:[o]])

        when:
        tmpl."/foo/foo"([o])

        then:
        1 * mockViewHelper.render([template:"/foo/foo", var:'foo', collection:[o]])

        when:
        tmpl."/foo/foo"("bar", [o])

        then:
        1 * mockViewHelper.render([template:"/foo/foo", var:'bar', collection:[o]])

        when:
        tmpl."/foo/foo"("bar", [o], [foo:null])

        then:
        1 * mockViewHelper.render([template:"/foo/foo", model:[foo:null], collection:[o], var:'bar'])

        when:
        tmpl."/foo/foo"([o], [foo:null])

        then:
        1 * mockViewHelper.render([template:"/foo/foo", model:[foo:null], collection:[o], var:'foo'])
    }

    void 'every render method of the view helper is delegated'() {
        given:
        val viewHelper = Mock(GrailsJsonViewHelper)
        val renderer = new TemplateRenderer(viewHelper)
        val written = Stub(JsonOutput.JsonWritable)
        val object = new Object()
        val arguments = [includes: ['name']]
        val customizer = { }

        when:
        val results = [
                renderer.render([template: 'foo']),
                renderer.render(object, arguments, customizer),
                renderer.render(object, arguments),
                renderer.render(object),
                renderer.render(object, customizer),
        ]

        then:
        1 * viewHelper.render([template: 'foo']) >> written
        1 * viewHelper.render(object, arguments, customizer) >> written
        1 * viewHelper.render(object, arguments) >> written
        1 * viewHelper.render(object) >> written
        1 * viewHelper.render(object, customizer) >> written
        results.every { it.is(written) }
    }

    void 'a statically compiled view calls the JSON delegate from the closure in #source'() {
        when:
        val result = render("""
            import grails.plugin.json.view.TemplateBook

            model {
                TemplateBook book
            }

            ${source}
        """, [book: new TemplateBook(title: 'Grails')])

        then:
        result.json == [title: 'Grails', extra: true]

        where:
        source << [
                "json tmpl.render(book) { delegate.call('extra', true) }",
                "json tmpl.render(book) { call('extra', true) }",
                "json tmpl.render(book, [includes: ['title']]) { delegate.call('extra', true) }",
                "json tmpl.render(book, [includes: ['title']]) { call('extra', true) }",
                "json { tmpl.inline(book) { delegate.call('extra', true) } }",
                "json { tmpl.inline(book, [includes: ['title']]) { delegate.call('extra', true) } }",
        ]
    }
}

class TemplateBook {

    String title
}
