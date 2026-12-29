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

package org.grails.gsp

import java.util.concurrent.Callable
import java.util.concurrent.Executors

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.grails.taglib.encoder.OutputContextLookupHelper

/**
 * Which page instance renders a GSP, and what a render may leave behind on it.
 */
class GroovyPageInstanceSpec extends Specification {

    @AutoCleanup('shutdownNow')
    def otherThread = Executors.newSingleThreadExecutor()

    GroovyPagesTemplateEngine engine = new GroovyPagesTemplateEngine()

    def setup() {
        engine.afterPropertiesSet()
    }

    def cleanup() {
        def outputContext = OutputContextLookupHelper.lookupOutputContext()
        outputContext.binding = null
        outputContext.currentOutputEncodingStack = null
    }

    void 'a page without model fields is instantiated once per thread'() {
        given:
        GroovyPageMetaInfo metaInfo = compile('<p>${name}</p>', 'untyped').metaInfo

        when:
        GroovyPage first = metaInfo.pageClassInstance
        GroovyPage elsewhere = otherThread.submit({ metaInfo.pageClassInstance } as Callable<GroovyPage>).get()

        then:
        metaInfo.pageClassInstance.is(first)
        !elsewhere.is(first)
    }

    void 'a page with model fields is instantiated for every render'() {
        given:
        GroovyPageMetaInfo metaInfo = compile('@{ model="String name" }<p>${name}</p>', 'typed').metaInfo

        expect:
        !metaInfo.pageClassInstance.is(metaInfo.pageClassInstance)
    }

    void 'a render leaves no model on the cached page instance'() {
        given:
        GroovyPageTemplate template = compile('<p>${name}</p>', 'released')

        when:
        String first = render(template, [name: 'first'])
        String second = render(template, [:])

        then:
        first == '<p>first</p>'
        second == '<p></p>'
        !template.metaInfo.pageClassInstance.getBinding().variables.containsKey('name')
    }

    void 'a model field missing from a later model does not keep the earlier value'() {
        given:
        GroovyPageTemplate template = compile('@{ model="String name" }<p>${name}</p>', 'isolated')

        expect:
        render(template, [name: 'first']) == '<p>first</p>'
        render(template, [:]) == '<p>null</p>'
    }

    void 'a #kind page can render itself while it is rendering'() {
        given:
        GroovyPageTemplate template = compile(source, "recursive${kind}")
        Closure recurse
        recurse = { int depth -> render(template, [depth: depth, recurse: recurse]) }

        expect:
        recurse(3) == '[3[2[1[0]0]1]2]3'

        where:
        kind      | source
        'untyped' | '[${depth}<% if (depth > 0) { out << recurse.call(depth - 1) } %>]${depth}'
        'typed'   | '@{ model="Integer depth; Closure recurse" }[${depth}<% if (depth > 0) { out << recurse.call(depth - 1) } %>]${depth}'
    }

    private GroovyPageTemplate compile(String source, String name) {
        (GroovyPageTemplate) engine.createTemplate(source, name)
    }

    private static String render(GroovyPageTemplate template, Map<String, Object> model) {
        StringWriter out = new StringWriter()
        template.make(model).writeTo(out)
        out.toString()
    }
}
