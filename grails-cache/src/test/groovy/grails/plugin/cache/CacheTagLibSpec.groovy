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

package grails.plugin.cache

import grails.testing.web.taglib.TagLibUnitTest
import org.grails.buffer.GrailsPrintWriter
import org.grails.core.artefact.ControllerArtefactHandler
import org.grails.core.exceptions.GrailsRuntimeException
import org.grails.gsp.GroovyPagesTemplateEngine
import org.grails.taglib.TagBodyClosure
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.plugin.cache.GrailsCacheManager
import org.grails.web.gsp.GroovyPagesTemplateRenderer
import org.springframework.cache.Cache
import spock.lang.Specification

import jakarta.servlet.ServletException


class CacheTagLibSpec extends Specification implements TagLibUnitTest<CacheTagLib> {

    GrailsCacheManager grailsCacheManager
    GroovyPagesTemplateRenderer groovyPagesTemplateRenderer

    def setup(){
        grailsCacheManager = Mock(GrailsCacheManager)
        groovyPagesTemplateRenderer = Mock(GroovyPagesTemplateRenderer)
        tagLib.grailsCacheManager = grailsCacheManager
        tagLib.groovyPagesTemplateRenderer = groovyPagesTemplateRenderer
    }

    def "test ServletException thrown from cache manager"(){
        when:
        String output = tagLib.block()

        then:
        1 * grailsCacheManager.getCache(_) >> {throw new ServletException("i hate caches")}
        !output
    }

    def "test ServletException thrown from cache manager where body has value"(){
        when:
        String output = tagLib.block(null, { return "not cached" } as Closure)

        then:
        1 * grailsCacheManager.getCache(_) >> {throw new ServletException("i hate caches")}
        output == "not cached"
    }

    def "test GrailsRuntimeException thrown from cache manager"(){
        when:
        String output = tagLib.block()

        then:
        1 * grailsCacheManager.getCache(_) >> {throw new GrailsRuntimeException("i hate caches")}
        !output
    }

    def "test GrailsRuntimeException thrown from cache manager where body has value"(){
        when:
        String output = tagLib.block(null, { return "not cached" } as Closure)

        then:
        1 * grailsCacheManager.getCache(_) >> {throw new GrailsRuntimeException("i hate caches")}
        output == "not cached"
    }

    def "test block method"(){
        given:
        Cache mockCache = Mock(Cache)
        Cache.ValueWrapper mockValue = Mock(Cache.ValueWrapper)

        when:
        String output = tagLib.block()

        then:
        1 * grailsCacheManager.getCache(_) >> mockCache
        1 * mockCache.get(_) >> mockValue
        1 * mockValue.get() >> "CACHED"
        output == "CACHED"
    }

    def "test block method where value returns empty"(){
        given:
        Cache mockCache = Mock(Cache)
        Cache.ValueWrapper mockValue = Mock(Cache.ValueWrapper)

        when:
        String output = tagLib.block()

        then:
        1 * grailsCacheManager.getCache(_) >> mockCache
        1 * mockCache.get(_) >> mockValue
        1 * mockValue.get() >> null
        !output
    }

    def "test block method where cache returns null"(){
        given:
        Cache mockCache = Mock(Cache)

        when:
        String output = tagLib.block()

        then:
        1 * grailsCacheManager.getCache(_) >> mockCache
        1 * mockCache.get(_) >> null
        !output
    }

    def "a cache:block body is evaluated once for each key"() {
        given:
        tagLib.grailsCacheManager = new GrailsConcurrentMapCacheManager()
        def counter = new BlockCounter()
        def page = compilePage('<cache:block key="${key}">count ${counter.next()}</cache:block>')

        when:
        def outputs = ['a', 'a', 'b', 'a'].collect { page([key: it, counter: counter]) }

        then:
        outputs == ['count 1', 'count 1', 'count 2', 'count 1']
        tagLib.grailsCacheManager.getCache('grailsBlocksCache').allKeys.size() == 2
    }

    def "cache:block tags with different bodies are cached separately, in the named cache"() {
        given:
        tagLib.grailsCacheManager = new GrailsConcurrentMapCacheManager()
        def page = compilePage('<cache:block cache="pages">first ${value}</cache:block>,' +
                '<cache:block cache="pages">second ${value}</cache:block>')

        expect:
        page([value: 1]) == 'first 1,second 1'
        page([value: 2]) == 'first 1,second 1'
        tagLib.grailsCacheManager.getCache('pages').allKeys.size() == 2
    }

    def "a cache:block body passed as a tag body closure is keyed on the class of the closure it wraps"() {
        given:
        tagLib.grailsCacheManager = new GrailsConcurrentMapCacheManager()
        def bodyClosure = { -> 'wrapped' }
        def body = new TagBodyClosure(tagLib, OutputContextLookupHelper.lookupOutputContext(), bodyClosure)

        when:
        tagLib.block([key: 'k'], body)

        then:
        tagLib.grailsCacheManager.getCache('grailsBlocksCache').allKeys == [bodyClosure.getClass().name + ':k'] as Set
    }

    def "a cache:block whose ttl has passed is evaluated again (ttl as #ttl.class.simpleName)"() {
        given:
        tagLib.grailsCacheManager = new GrailsConcurrentMapCacheManager()
        def counter = new BlockCounter()
        def page = compilePage('<cache:block ttl="${ttl}">count ${counter.next()}</cache:block>')

        when:
        def first = page([ttl: ttl, counter: counter])
        def second = page([ttl: ttl, counter: counter])
        def ttlCache = tagLib.grailsCacheManager.getCache('TagLibTTLCache')
        ttlCache.allKeys.each { ttlCache.put(it, System.currentTimeMillis() - 61_000) }
        def third = page([ttl: ttl, counter: counter])

        then:
        first == 'count 1'
        second == 'count 1'
        third == 'count 2'

        where:
        ttl << ['60', 60, 60L]
    }

    def "cache:render renders a template once for each key"() {
        given:
        tagLib.grailsCacheManager = new GrailsConcurrentMapCacheManager()
        tagLib.groovyPagesTemplateRenderer = applicationContext.getBean('groovyPagesTemplateRenderer', GroovyPagesTemplateRenderer)
        grailsApplication.addArtefact(ControllerArtefactHandler.TYPE, CachedTemplateController)
        defineBeans {
            "${CachedTemplateController.name}"(CachedTemplateController)
        }
        webRequest.controllerName = 'cachedTemplate'
        views['/cachedTemplate/_greeting.gsp'] = 'Hello ${name}'
        String template = '<cache:render template="greeting" key="${key}" model="[name: name]" />'

        when:
        def outputs = [[key: 'a', name: 'Fred'], [key: 'a', name: 'Bob'], [key: 'b', name: 'Bob']].collect {
            applyTemplate(template, it)
        }

        then:
        outputs == ['Hello Fred', 'Hello Fred', 'Hello Bob']
        tagLib.grailsCacheManager.getCache('grailsTemplatesCache').allKeys.every { it.endsWith(':a') || it.endsWith(':b') }
        tagLib.grailsCacheManager.getCache('grailsTemplatesCache').allKeys.size() == 2
    }

    def "cache:block and cache:render output their content uncached without a cache manager"() {
        given:
        tagLib.grailsCacheManager = null
        tagLib.groovyPagesTemplateRenderer = applicationContext.getBean('groovyPagesTemplateRenderer', GroovyPagesTemplateRenderer)
        views['/_plain.gsp'] = 'plain ${value}'
        String template = '<cache:block>block ${value}</cache:block>,<cache:render template="/plain" model="[value: value]" />'

        expect:
        applyTemplate(template, [value: 1]) == 'block 1,plain 1'
        applyTemplate(template, [value: 2]) == 'block 2,plain 2'
    }

    // applyTemplate() compiles a new page on every call, and a block's body is keyed on its compiled class
    private Closure<String> compilePage(String contents) {
        def engine = applicationContext.getBean(GroovyPagesTemplateEngine)
        def template = engine.createTemplate(contents, "cached_page_${UUID.randomUUID()}", false)
        return { Map model ->
            def out = new StringWriter()
            def previousOut = webRequest.out
            try {
                webRequest.out = new GrailsPrintWriter(out)
                template.make(model).writeTo(webRequest.out)
            } finally {
                webRequest.out = previousOut
            }
            out.toString()
        }
    }
}

class BlockCounter {
    private int count

    int next() {
        ++count
    }
}

class CachedTemplateController {
}
