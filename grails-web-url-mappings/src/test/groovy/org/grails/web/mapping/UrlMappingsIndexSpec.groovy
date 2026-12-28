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
package org.grails.web.mapping

import java.nio.charset.StandardCharsets

import org.springframework.context.support.GenericApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Specification

import grails.artefact.Artefact
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.plugins.DefaultGrailsPluginManager
import grails.plugins.GrailsPluginManager
import grails.util.GrailsWebMockUtil
import grails.web.Action
import grails.web.mapping.UrlMappingsHolder
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.testing.support.LogCapture
import org.grails.web.mapping.mvc.UrlMappingsHandlerMapping

class UrlMappingsIndexSpec extends Specification {

    private static final String LOCATION = 'META-INF/grails/url-mappings.index'

    private final List<GenericApplicationContext> contexts = []

    void cleanup() {
        contexts.each { it.close() }
    }

    void 'the generated index skips unrelated literal paths for #operation without losing a runtime match'() {
        given:
        UrlMappingsHolder plain = holder([])
        UrlMappingsHolder indexed = holder([generatedIndex()])
        def capture = new LogCapture(DefaultUrlMappingsHolder)

        when: 'neither lookup has been cached'
        def expected = lookup(plain, operation)
        List<String> withoutIndex = attempts(capture)
        capture.events.clear()
        def actual = lookup(indexed, operation)
        List<String> withIndex = attempts(capture)

        then: 'the wildcard still matches, but the unrelated literal matchers were never attempted'
        expected
        actual == expected
        withoutIndex.containsAll(['/tools', '/bücher', '/api/books', '/posts', '/books/search'])
        !withIndex.intersect(['/tools', '/bücher', '/api/books', '/posts', '/books/search'])
        withIndex.contains('/**')
        withIndex.size() < withoutIndex.size()

        cleanup:
        capture?.close()

        where:
        operation << ['match', 'matchAll', 'versioned']
    }

    void 'the generated index preserves the order of every runtime match for #method #uri version #version'() {
        given:
        UrlMappingsHolder plain = holder([])
        UrlMappingsHolder indexed = holder([generatedIndex()])

        when:
        def expected = plain.matchAll(uri, method, version)*.actionName
        def actual = indexed.matchAll(uri, method, version)*.actionName

        then:
        expected.contains(action)
        actual == expected
        indexed.match(uri)?.actionName == plain.match(uri)?.actionName

        where:
        uri         | method | version | action
        '/books'    | 'GET'  | '2.0'   | 'other'
        '/books/'   | 'GET'  | '1.0'   | 'list'
        '/books'        | 'POST'  | '1.0'   | 'show'
        '/books/search' | 'QUERY' | '1.0'   | 'show'
        '/tools/'       | 'GET'   | '1.0'   | 'show'
        '/bücher'   | 'GET'  | '1.0'   | 'list'
        '/choice2'  | 'GET'  | '1.0'   | 'other'
        '/items/42' | 'GET'  | '1.0'   | 'show'
    }

    void 'dispatch still chooses the same action for #method when duplicate and trailing slash routes compete'() {
        given:
        def request = GrailsWebMockUtil.bindMockWebRequest().request
        request.requestURI = '/books'
        request.method = method

        when:
        def plain = new UrlMappingsHandlerMapping(holder([])).getHandler(request)
        def indexed = new UrlMappingsHandlerMapping(holder([generatedIndex()])).getHandler(request)

        then:
        plain.handler.actionName
        indexed.handler.actionName == plain.handler.actionName

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        method << ['GET', 'POST']
    }

    void 'each readable application and plugin index contributes even when another copy fails'() {
        given:
        UrlMappingsHolder mappings = holder([
                memoryUrl(descriptor('/tools', 'show')),
                memoryUrl('format.version=\\uZZZZ\n'),
                unreadableUrl(),
                memoryUrl(descriptor('/bücher', 'list').replace('application', 'plugin'))
        ])
        def capture = new LogCapture(DefaultUrlMappingsHolder)

        when:
        mappings.matchAll('/unknown', 'GET')

        then:
        attempts(capture).contains('/posts')
        !attempts(capture).contains('/tools')
        !attempts(capture).contains('/bücher')
        mappings.match('/tools').actionName == 'show'
        mappings.match('/bücher').actionName == 'list'

        cleanup:
        capture?.close()
    }

    void 'a stale, incomplete or unsupported index leaves its mapping in the fallback scan: #reason'() {
        given:
        def mappings = holder([memoryUrl(body)])
        def capture = new LogCapture(DefaultUrlMappingsHolder)

        when:
        mappings.matchAll('/unknown', 'GET')

        then:
        attempts(capture).contains(path)
        mappings.match(path)?.controllerName == 'book'

        cleanup:
        capture?.close()

        where:
        reason               | path         | body
        'wrong controller'   | '/tools'     | descriptor('/tools', 'show').replace('=book', '=other')
        'missing action'     | '/tools'     | descriptor('/tools', '')
        'closure action'     | '/dynamic'   | descriptor('/dynamic', '')
        'wrong namespace'    | '/api/books' | descriptor('/api/books', 'list') + 'mapping.0.namespace=other\nmapping.0.plugin=books\n'
        'wrong plugin'       | '/api/books' | descriptor('/api/books', 'list') + 'mapping.0.namespace=api\nmapping.0.plugin=other\n'
        'missing method'     | '/posts'     | descriptor('/posts', 'show')
        'unsupported format' | '/tools'     | descriptor('/tools', 'show').replace('format.version=1', 'format.version=2')
        'missing entry'      | '/tools'     | descriptor('/tools', 'show').replace('count=1', 'count=2')
        'missing number'     | '/tools'     | descriptor('/tools', 'show') + 'mapping.pattern=/other\n'
        'unexpected entry'   | '/tools'     | descriptor('/tools', 'show') + 'mapping.2.pattern=/other\n'
    }

    void 'the application class loader takes precedence over an unrelated thread context loader'() {
        given:
        Thread current = Thread.currentThread()
        ClassLoader original = current.contextClassLoader
        current.contextClassLoader = loaderFor([memoryUrl(descriptor('/bücher', 'list'))])
        def mappings = holder([memoryUrl(descriptor('/tools', 'show'))])
        def capture = new LogCapture(DefaultUrlMappingsHolder)

        when:
        mappings.matchAll('/unknown', 'GET')

        then:
        !attempts(capture).contains('/tools')
        attempts(capture).contains('/bücher')

        cleanup:
        current.contextClassLoader = original
        capture?.close()
    }

    void 'a denied enumeration element does not hide a later index'() {
        given:
        def loader = new ClassLoader(UrlMappingsIndexSpec.classLoader) {
            @Override
            Enumeration<URL> getResources(String name) {
                if (name != LOCATION) {
                    return super.getResources(name)
                }
                return new Enumeration<URL>() {
                    private int cursor

                    @Override
                    boolean hasMoreElements() {
                        cursor < 2
                    }

                    @Override
                    URL nextElement() {
                        if (cursor++ == 0) {
                            throw new SecurityException('denied')
                        }
                        generatedIndex()
                    }
                }
            }
        }
        def mappings = createHolder(loader)
        def capture = new LogCapture(DefaultUrlMappingsHolder)

        when:
        mappings.matchAll('/unknown', 'GET')

        then:
        attempts(capture).contains('/**')
        !attempts(capture).contains('/tools')

        cleanup:
        capture?.close()
    }

    void 'an unexpected programming error during index discovery propagates to the caller'() {
        when:
        createHolder(new ClassLoader(UrlMappingsIndexSpec.classLoader) {
            @Override
            Enumeration<URL> getResources(String name) {
                if (name == LOCATION) {
                    throw new NullPointerException('bug')
                }
                super.getResources(name)
            }
        })

        then:
        def error = thrown(NullPointerException)
        error.message == 'bug'
    }

    void 'constructing a holder directly does not trigger a classpath lookup'() {
        given:
        Thread current = Thread.currentThread()
        ClassLoader original = current.contextClassLoader
        def mappings = new DefaultUrlMappingEvaluator(null).evaluateMappings {
            '/tools'(controller: 'book', action: 'show')
        }
        current.contextClassLoader = new ClassLoader(original) {
            @Override
            Enumeration<URL> getResources(String name) {
                assert name != LOCATION
                super.getResources(name)
            }
        }

        expect:
        new DefaultUrlMappingsHolder(mappings).match('/tools').actionName == 'show'

        cleanup:
        current.contextClassLoader = original
    }

    private static List<String> lookup(UrlMappingsHolder mappings, String operation) {
        switch (operation) {
            case 'match':
                return [mappings.match('/unknown').actionName]
            case 'matchAll':
                return mappings.matchAll('/unknown', 'GET')*.actionName
            default:
                return mappings.matchAll('/unknown', 'GET', '2.0')*.actionName
        }
    }

    private static List<String> attempts(LogCapture capture) {
        capture.events.findAll { it.message.startsWith('Attempting to match URI') }
                .collect { it.argumentArray[1] as String }
    }

    private UrlMappingsHolder holder(List<URL> urls) {
        createHolder(loaderFor(urls))
    }

    private UrlMappingsHolder createHolder(ClassLoader loader) {
        def app = new DefaultGrailsApplication([IndexedUrlMappings, BookController] as Class[], loader)
        def context = new GenericApplicationContext()
        contexts.add(context)
        context.refresh()
        def discovery = new DefaultPluginDiscovery()
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, app)
        context.beanFactory.registerSingleton(GrailsPluginManager.BEAN_NAME, new DefaultGrailsPluginManager(app, discovery))
        app.initialise()
        def factory = new UrlMappingsHolderFactoryBean()
        factory.setApplicationContext(context)
        factory.afterPropertiesSet()
        factory.getObject()
    }

    private static URL generatedIndex() {
        URL resource = UrlMappingsIndexSpec.classLoader.getResource("indexed-fixture/${LOCATION}")
        assert resource
        resource
    }

    private static ClassLoader loaderFor(List<URL> urls) {
        new ClassLoader(UrlMappingsIndexSpec.classLoader) {
            @Override
            Enumeration<URL> getResources(String name) {
                name == LOCATION ? Collections.enumeration(urls) : super.getResources(name)
            }
        }
    }

    private static String descriptor(String pattern, String action) {
        'format.version=1\nartifact.type=application\nartifact.name=demo\nmapping.count=1\n' +
                "mapping.0.pattern=${pattern}\nmapping.0.controller=book\nmapping.0.action=${action}\n"
    }

    private static URL memoryUrl(String text) {
        memoryUrl(text.getBytes(StandardCharsets.UTF_8))
    }

    private static URL memoryUrl(byte[] body) {
        streamUrl('memory:' + System.nanoTime(), { new ByteArrayInputStream(body) })
    }

    private static URL unreadableUrl() {
        streamUrl('memory:unreadable-' + System.nanoTime(), { throw new IOException('unreadable index') })
    }

    private static URL streamUrl(String spec, Closure<InputStream> stream) {
        new URL(null, spec, new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                new URLConnection(url) {
                    @Override
                    void connect() {
                    }

                    @Override
                    InputStream getInputStream() {
                        stream.call()
                    }
                }
            }
        })
    }
}

@Artefact('Controller')
class BookController {

    @Action
    def list() {
    }

    @Action
    def show() {
    }

    @Action
    def other() {
    }
}
