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

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.context.request.RequestContextHolder

import grails.plugin.json.view.mvc.JsonViewResolver
import grails.util.GrailsWebMockUtil
import grails.views.WritableScriptTemplate
import grails.views.resolve.GenericGroovyTemplateResolver
import grails.web.http.HttpHeaders
import grails.web.mime.MimeType
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.GrailsApplicationAttributes

class SmartViewResolverLookupSpec extends Specification {

    @TempDir
    File views

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'reassigning templateEngine after a miss finds a view from the new engine'() {
        given:
        def firstViews = new File(views, 'first')
        firstViews.mkdirs()
        def secondViews = new File(views, 'second')
        def templateFile = new File(secondViews, 'dynamic/show.gson')
        templateFile.parentFile.mkdirs()
        templateFile.text = "json { source 'second' }"
        def configuration = new JsonViewConfiguration(cache: true, enableReloading: false)
        def resolver = new JsonViewResolver(configuration)
        resolver.templateResolver = new GenericGroovyTemplateResolver(baseDir: firstViews)
        def webRequest = request()

        expect:
        resolver.resolveView('/dynamic/show', webRequest.request, webRequest.response) == null

        when:
        def newEngine = new JsonViewTemplateEngine(configuration, Thread.currentThread().contextClassLoader)
        newEngine.templateResolver = new GenericGroovyTemplateResolver(baseDir: secondViews)
        resolver.templateEngine = newEngine
        def view = resolver.resolveView('/dynamic/show', webRequest.request, webRequest.response)

        then:
        view != null

        when:
        def response = new MockHttpServletResponse()
        view.render([:], webRequest.request, response)

        then:
        response.contentAsString == '{"source":"second"}'
    }

    void 'a subclass overriding resolveTemplate dynamically finds a view when toggled on'() {
        given:
        template('toggled/show.gson', 'json { toggled true }')
        boolean enabled = false
        def resolver = new JsonViewResolver(new JsonViewConfiguration(cache: true, enableReloading: false)) {
            @Override
            WritableScriptTemplate resolveTemplate(String path, Locale locale, String... qualifiers) {
                enabled ? super.resolveTemplate(path, locale, qualifiers) : null
            }
        }
        resolver.templateResolver = new GenericGroovyTemplateResolver(baseDir: views)
        def webRequest = request()

        expect:
        resolver.resolveView('/toggled/show', webRequest.request, webRequest.response) == null

        when:
        enabled = true
        def view = resolver.resolveView('/toggled/show', webRequest.request, webRequest.response)

        then:
        view != null

        when:
        def response = new MockHttpServletResponse()
        view.render([:], webRequest.request, response)

        then:
        response.contentAsString == '{"toggled":true}'
    }

    void 'clearing engine resolveCache after a miss finds a newly added view'() {
        given:
        def engine = new CacheClearingJsonViewTemplateEngine(new JsonViewConfiguration(cache: true, enableReloading: false))
        engine.templateResolver = new GenericGroovyTemplateResolver(baseDir: views)
        def resolver = new JsonViewResolver(engine)
        def webRequest = request()

        expect:
        resolver.resolveView('/added/show', webRequest.request, webRequest.response) == null

        when:
        template('added/show.gson', 'json { added true }')
        engine.clearCaches()
        def view = resolver.resolveView('/added/show', webRequest.request, webRequest.response)

        then:
        view != null

        when:
        def response = new MockHttpServletResponse()
        view.render([:], webRequest.request, response)

        then:
        response.contentAsString == '{"added":true}'
    }

    void 'a lookup that found no view is made again for another accepted version'() {
        given:
        template('book/show_2.0.gson', "json { version '2.0' }")
        def resolver = resolver(new LookupRecordingViewResolver(new JsonViewConfiguration()))
        def unversioned = request()

        expect:
        resolver.resolveView('/book/show', unversioned.request, unversioned.response) == null

        when:
        def versioned = request(version: '2.0')
        def view = resolver.resolveView('/book/show', versioned.request, versioned.response)

        then:
        view != null
        resolver.lookupsOf('/book/show.gson') == [['en', 'json'], ['en', 'json', '2.0']]

        when: 'the view renders for the request that found it'
        def response = new MockHttpServletResponse()
        view.render([:], versioned.request, response)

        then:
        response.contentAsString == '{"version":"2.0"}'
    }

    void 'a lookup that found no view is made again for another language'() {
        given:
        template('author/show_de.gson', "json { language 'de' }")
        def resolver = resolver(new LookupRecordingViewResolver(new JsonViewConfiguration()))
        def english = request()

        expect:
        resolver.resolveView('/author/show', english.request, english.response) == null

        when:
        def german = request(locale: Locale.GERMAN)

        then:
        resolver.resolveView('/author/show', german.request, german.response) != null
        resolver.lookupsOf('/author/show.gson') == [['en', 'json'], ['de', 'json']]
    }

    void 'a miss does not hide a view for a different language with the same language tag'() {
        given:
        template('catalog_nn.gson', "json { language 'nn' }")
        def configuration = new JsonViewConfiguration(cache: true, enableReloading: false)
        def resolver = resolver(new LookupRecordingViewResolver(configuration))
        def legacy = new Locale('no', 'NO', 'NY')
        def nynorsk = Locale.forLanguageTag('nn-NO')

        expect:
        legacy.toLanguageTag() == nynorsk.toLanguageTag()
        resolver.resolveView('/catalog', legacy) == null
        resolver.resolveView('/catalog', nynorsk) != null
        resolver.lookupsOf('/catalog.gson') == [['no'], ['nn']]
    }

    void 'a US miss does not hide a UK view with the same language when cache is #cacheEnabled'() {
        given:
        template('catalog_GB.gson', "json { country 'GB' }")
        def resolver = new JsonViewResolver(new JsonViewConfiguration(cache: cacheEnabled)) {
            @Override
            WritableScriptTemplate resolveTemplate(String path, Locale locale, String... qualifiers) {
                if (path == '/catalog.gson') {
                    path = "/catalog_${locale.country}.gson"
                }
                super.resolveTemplate(path, locale, qualifiers)
            }
        }
        resolver.templateResolver = new GenericGroovyTemplateResolver(baseDir: views)

        expect:
        resolver.resolveView('/catalog', Locale.US) == null
        resolver.resolveView('/catalog', Locale.UK) != null

        where:
        cacheEnabled << [true, false]
    }

    @Unroll
    void 'a lookup that finds no view is repeated where the engine #description'() {
        given:
        def configuration = new JsonViewConfiguration()
        configure.call(configuration)
        def resolver = resolver(new LookupRecordingViewResolver(configuration))
        def webRequest = request()

        when:
        resolver.resolveView('/missing/show', webRequest.request, webRequest.response)
        resolver.resolveView('/missing/show', webRequest.request, webRequest.response)

        then:
        resolver.lookupsOf('/missing/show.gson').size() == 2

        where:
        description               | configure
        'reloads templates'       | { it.enableReloading = true }
        'does not cache them'     | { it.cache = false }
    }

    void 'a new template resolver is asked for a view that was not found before'() {
        given:
        def resolver = resolver(new LookupRecordingViewResolver(new JsonViewConfiguration()))
        def webRequest = request()
        resolver.resolveView('/missing/show', webRequest.request, webRequest.response)

        when:
        resolver.templateResolver = new GenericGroovyTemplateResolver(baseDir: views)
        resolver.resolveView('/missing/show', webRequest.request, webRequest.response)

        then:
        resolver.lookupsOf('/missing/show.gson').size() == 2
    }

    void 'a request that neither negotiates a type nor accepts a version has no qualifiers'() {
        given:
        def resolver = resolver(new LookupRecordingViewResolver(new JsonViewConfiguration()))
        def webRequest = request(mimeType: MimeType.ALL)

        expect:
        resolver.qualifiersOf(webRequest.request, webRequest.response) == []

        when:
        resolver.resolveView('/missing/show', webRequest.request, webRequest.response)

        then:
        resolver.lookupsOf('/missing/show.gson') == [['en']]
    }

    void 'qualifiers a subclass adds are passed on as names'() {
        given: 'a subclass that adds a GString to the qualifiers'
        def tenant = 'acme'
        def resolver = resolver(new LookupRecordingViewResolver(new JsonViewConfiguration()) {
            @Override
            protected List buildQualifiers(HttpServletRequest request, HttpServletResponse response) {
                ["${tenant}"]
            }
        })
        def webRequest = request()

        when:
        resolver.resolveView('/missing/show', webRequest.request, webRequest.response)

        then:
        resolver.lookupsOf('/missing/show.gson') == [['en', 'acme']]
    }

    void 'a subclass can add to the inherited qualifiers where there are none'() {
        given: 'a view that only exists for the tenant'
        template('book/show_tenant.gson', "json { tenant 'acme' }")
        def resolver = resolver(new LookupRecordingViewResolver(new JsonViewConfiguration()) {
            @Override
            protected List buildQualifiers(HttpServletRequest request, HttpServletResponse response) {
                def qualifiers = super.buildQualifiers(request, response)
                qualifiers.add('tenant')
                qualifiers
            }
        })

        and: 'a request that neither negotiates a type nor accepts a version'
        def webRequest = request(mimeType: MimeType.ALL)

        expect:
        resolver.resolveView('/book/show', webRequest.request, webRequest.response) != null
        resolver.lookupsOf('/book/show.gson') == [['en', 'tenant']]
    }

    private LookupRecordingViewResolver resolver(LookupRecordingViewResolver resolver) {
        resolver.templateResolver = new GenericGroovyTemplateResolver(baseDir: views)
        resolver
    }

    private void template(String path, String source) {
        def file = new File(views, path)
        file.parentFile.mkdirs()
        file.text = source
    }

    private GrailsWebRequest request(Map options = [:]) {
        def webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.request.setAttribute(GrailsApplicationAttributes.RESPONSE_MIME_TYPE, options.mimeType ?: MimeType.JSON)
        webRequest.request.preferredLocales = [options.locale ?: Locale.ENGLISH]
        if (options.version) {
            webRequest.request.addHeader(HttpHeaders.ACCEPT_VERSION, options.version)
        }
        webRequest
    }
}

class LookupRecordingViewResolver extends JsonViewResolver {

    private List<List<String>> lookups

    LookupRecordingViewResolver(JsonViewConfiguration configuration) {
        super(configuration)
    }

    @Override
    WritableScriptTemplate resolveTemplate(String path, Locale locale, String... qualifiers) {
        if (lookups == null) {
            lookups = []
        }
        lookups << ([path, locale?.language] + (qualifiers as List))
        super.resolveTemplate(path, locale, qualifiers)
    }

    List<List<String>> lookupsOf(String path) {
        lookups.findAll { it[0] == path }.collect { it.tail() }
    }

    List qualifiersOf(HttpServletRequest request, HttpServletResponse response) {
        buildQualifiers(request, response)
    }
}

class CacheClearingJsonViewTemplateEngine extends JsonViewTemplateEngine {

    CacheClearingJsonViewTemplateEngine(JsonViewConfiguration configuration) {
        super(configuration, Thread.currentThread().contextClassLoader)
    }

    void clearCaches() {
        resolveCache.invalidateAll()
        cachedTemplates.invalidateAll()
    }
}
