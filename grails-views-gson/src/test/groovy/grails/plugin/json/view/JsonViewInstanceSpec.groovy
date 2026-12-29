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

import java.lang.management.ManagementFactory

import com.sun.management.ThreadMXBean

import groovy.text.Template

import spock.lang.Requires
import spock.lang.Specification

import grails.plugin.json.view.api.JsonView
import grails.views.json.test.JsonViewUnitTest

/**
 * Each render makes a new view, which creates only what its template uses.
 */
class JsonViewInstanceSpec extends Specification implements JsonViewUnitTest {

    private static final String NUMBERS = '''
        model {
            Iterable<Map> rows
        }
        json rows, { Map row ->
            id row.get('id')
            total row.get('total')
        }
    '''

    void 'a view returns the same helpers each time they are used'() {
        given:
        JsonView view = (JsonView) templateEngine.createTemplate('json(1)').make()

        expect:
        view.g != null
        view.g.is(view.g)
        view.hal.is(view.hal)
        view.jsonapi.is(view.jsonapi)
        view.tmpl.is(view.tmpl)
        view.parentData.is(view.parentData)

        and: 'the helpers build on the helper of the view'
        view.tmpl.jsonViewHelper.is(view.g)
    }

    void 'views of one template share neither helpers nor state'() {
        given:
        Template template = templateEngine.createTemplate('json(1)')
        JsonView first = (JsonView) template.make()
        JsonView second = (JsonView) template.make()

        expect:
        !first.g.is(second.g)
        !first.hal.is(second.hal)
        !first.jsonapi.is(second.jsonapi)
        !first.tmpl.is(second.tmpl)
        !first.parentData.is(second.parentData)
    }

    void 'a helper that is set on a view replaces the default one'() {
        given:
        Template template = templateEngine.createTemplate('json(1)')
        JsonView view = (JsonView) template.make()
        JsonView other = (JsonView) template.make()

        when:
        view.hal = other.hal
        view.jsonapi = other.jsonapi
        view.tmpl = other.tmpl

        then:
        view.hal.is(other.hal)
        view.jsonapi.is(other.jsonapi)
        view.tmpl.is(other.tmpl)
    }

    void 'the default excludes that views share cannot be changed through a view'() {
        given:
        JsonView view = (JsonView) templateEngine.createTemplate('json(1)').make()

        when:
        view.g.simpleIncludeExcludeSupport.defaultExcludes = ['name']

        then:
        thrown(UnsupportedOperationException)

        when:
        view.g.includeExcludeSupport.defaultIncludes = ['name']

        then:
        thrown(UnsupportedOperationException)

        when:
        view.g.validateableIncludeExcludeSupport.defaultExcludes.add('name')

        then:
        thrown(UnsupportedOperationException)
    }

    void 'a template renders each model it is given'() {
        given:
        Template template = templateEngine.createTemplate('''
            model {
                String name = 'none'
                Integer count
            }
            json {
                name name
                count count
            }
        ''')

        expect:
        text(template, [name: 'Ada', count: 42]) == '{"name":"Ada","count":42}'
        text(template, [name: 'Bob']) == '{"name":"Bob","count":null}'
        text(template, [count: 1]) == '{"name":"none","count":1}'
        text(template, [:]) == '{"name":"none","count":null}'
    }

    void 'inline rendering writes numbers of every type'() {
        when:
        def result = render('''
            import grails.plugin.json.view.JsonViewInstanceSpec.Totals
            model {
                Totals totals
            }
            json {
                g.inline(totals)
            }
        ''', [totals: new Totals(amount: 1.50, count: 7, ratio: 0.5d, total: 9_000_000_000L)])

        then:
        result.json == [amount: 1.50, count: 7, ratio: 0.5, total: 9_000_000_000L]
        result.jsonText.contains('"amount":1.50')
    }

    @Requires({ ManagementFactory.threadMXBean instanceof ThreadMXBean })
    void 'writing numbers does not allocate a cache for each of them'() {
        given: 'a view that writes 100 numbers'
        Template template = templateEngine.createTemplate(NUMBERS)
        Map model = [rows: (1..50).collect { [id: it, total: it * 10L] }]
        200.times { text(template, model) }
        ThreadMXBean threads = (ThreadMXBean) ManagementFactory.threadMXBean
        long thread = Thread.currentThread().threadId()

        when:
        long before = threads.getThreadAllocatedBytes(thread)
        100.times { text(template, model) }
        long perRender = (threads.getThreadAllocatedBytes(thread) - before).intdiv(100)

        then: 'far below the 5 MB that a cache of 50 KB for each number takes'
        perRender < 500_000
    }

    private static String text(Template template, Map model) {
        StringWriter writer = new StringWriter()
        template.make(model).writeTo(writer)
        writer.toString()
    }

    static class Totals {
        BigDecimal amount
        Integer count
        Double ratio
        Long total
    }
}
