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

import groovy.transform.PackageScope

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.util.GrailsWebMockUtil
import grails.web.CamelCaseUrlConverter
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.support.MockApplicationContext
import org.grails.web.mapping.CachingLinkGenerator
import org.grails.web.servlet.mvc.DefaultRequestStateLookupStrategy
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Shared
import spock.lang.Specification

/**
 * Tests for the {@link org.grails.web.mapping.CachingLinkGenerator} class
 */
class CachingLinkGeneratorSpec extends Specification {

    @Shared
    MyCachingLinkGenerator linkGenerator

    @Shared
    GrailsWebRequest request

    void setup() {
        linkGenerator = new MyCachingLinkGenerator("https://grails.apache.org/")
        request = GrailsWebMockUtil.bindMockWebRequest()
        linkGenerator.requestStateLookupStrategy = new DefaultRequestStateLookupStrategy(request)
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void "test controller"() {
        given:
        String key

        when: "its in the request"
        request.setControllerName("foo")
        key = linkGenerator.linkKey([action: "bar"])

        then: "the controller the link resolves to is in the key"
        key == "link[action:bar]target[controller:foo, namespace:null, action:bar, method:*]"

        when: "its in the params"
        key = linkGenerator.linkKey([controller: "foo", action: "bar"])

        then: "its in the key"
        key == "link[controller:foo, action:bar]target[controller:foo, namespace:null, action:bar, method:*]"
    }

    void "test namespace"() {
        given:
        String key

        when: "not in the request or params"
        key = linkGenerator.linkKey([controller: "foo", action: "bar"])

        then: "no namespace is resolved"
        key == "link[controller:foo, action:bar]target[controller:foo, namespace:null, action:bar, method:*]"

        when: "its in the params"
        key = linkGenerator.linkKey([controller: "foo", action: "bar", namespace: "foo"])

        then: "its in the key"
        key == "link[controller:foo, action:bar, namespace:foo]target[controller:foo, namespace:foo, action:bar, method:*]"

        when: "its in the request and the target is a controller the application does not define"
        request.setControllerNamespace("fooReq")
        request.setControllerName("x")
        key = linkGenerator.linkKey([controller: "foo", action: "bar"])

        then: "the request namespace is resolved"
        key == "link[controller:foo, action:bar]target[controller:foo, namespace:fooReq, action:bar, method:*]"

        when: "its in the request and the controller matches"
        request.setControllerNamespace("fooReq")
        request.setControllerName("foo")
        key = linkGenerator.linkKey([controller: "foo", action: "bar"])

        then: "the resolved namespace is in the key"
        key == "link[controller:foo, action:bar]target[controller:foo, namespace:fooReq, action:bar, method:*]"

        when: "its in the request and the params"
        request.setControllerNamespace("fooReq")
        key = linkGenerator.linkKey([controller: "foo", action: "bar", namespace: "fooParam"])

        then: "params wins"
        key == "link[controller:foo, action:bar, namespace:fooParam]target[controller:foo, namespace:fooParam, action:bar, method:*]"
    }

    void "test resource with action"() {
        given:
        String key

        when: "the args are a resource and action"
        request.setControllerNamespace("fooReq")
        request.setControllerName("foo")
        key = linkGenerator.linkKey([resource: new Resource(id: 1), action: "bar"])

        then: "the key holds the controller the resource resolves to, never the one handling the request"
        key == "link[resource:org.grails.web.mapping.CachingLinkGeneratorSpec\$Resource->1, action:bar]target[controller:widget, namespace:fooReq, action:bar, method:GET]"
    }


    void "a link is cached separately for each encoding it is generated in"() {
        given: 'a caching link generator over a real URL mapping'
        def ctx = new MockApplicationContext()
        ctx.registerMockBean(GrailsApplication.APPLICATION_ID, new DefaultGrailsApplication())
        def generator = new CachingLinkGenerator('http://localhost', '')
        generator.grailsUrlConverter = new CamelCaseUrlConverter()
        generator.urlMappingsHolder = new DefaultUrlMappingsHolder(new DefaultUrlMappingEvaluator(ctx).evaluateMappings {
            "/$controller/$action?/$id?"()
        })
        def attrs = [controller: 'book', action: 'list', params: [q: '\u00e9']]

        expect: 'the same link generated in two encodings encodes its parameters in each'
        generator.link(attrs, 'UTF-8') == '/book/list?q=%C3%A9'
        generator.link(attrs, 'ISO-8859-1') == '/book/list?q=%E9'
    }

    void "a cached link is keyed on what it resolves to when a subclass overrides makeKey"() {
        given: 'a generator whose makeKey renders only the attributes, as the asset pipeline plugin overrides it'
        def ctx = new MockApplicationContext()
        ctx.registerMockBean(GrailsApplication.APPLICATION_ID, new DefaultGrailsApplication())
        def generator = new AttributesOnlyKeyLinkGenerator('http://localhost', '')
        generator.grailsUrlConverter = new CamelCaseUrlConverter()
        generator.urlMappingsHolder = new DefaultUrlMappingsHolder(new DefaultUrlMappingEvaluator(ctx).evaluateMappings {
            "/$controller/$action?/$id?"()
        })

        when: 'the same action-only link is generated while two controllers handle the request'
        request.setControllerName('author')
        def fromAuthor = generator.link(action: 'create')
        request.setControllerName('book')
        def fromBook = generator.link(action: 'create')

        then: 'each targets the controller handling its request, not the one cached first'
        fromAuthor == '/author/create'
        fromBook == '/book/create'
    }

    void "the key renders a value of each type as its text"() {
        expect:
        linkGenerator.linkKey([controller: 'book', action: 'show', id: value]) ==
                "link[controller:book, action:show, id:${rendered}]target[controller:book, namespace:null, action:show, method:*]"

        where:
        value                     || rendered
        'text'                    || 'text'
        "text ${1}"               || 'text 1'
        1                         || '1'
        -1L                       || '-1'
        1.50G                     || '1.50'
        1.5d                      || '1.5'
        true                      || 'true'
        'c' as char               || 'c'
        [1, 'two', null]          || '[1, two, null]'
        [q: 'x', nested: [a: 1]]  || '[q:x, nested:[a:1]]'
        [1, 2] as int[]           || '[1, 2]'
        [q: null]                 || '[q:null]'
    }

    void "the key leaves out attributes that are null"() {
        expect:
        linkGenerator.linkKey([controller: 'book', action: 'show', id: null, params: [:]]) ==
                'link[controller:book, action:show, params:[:]]target[controller:book, namespace:null, action:show, method:*]'
    }

    void "the key of a link to a URI holds no target"() {
        expect:
        linkGenerator.linkKey([uri: '/books']) == 'link[uri:/books]'
        linkGenerator.linkKey([url: 'https://example.org']) == 'link[url:https://example.org]'
    }

    void "the key identifies a resource by its ident, and otherwise by its text"() {
        expect:
        linkGenerator.linkKey([resource: resource, action: 'show']).startsWith("link[resource:${rendered}, action:show]")

        where:
        resource                        || rendered
        new Resource(id: 5)             || "${Resource.name}->5"
        new Resource()                  || "${Resource.name}->widget"
        new ResourceSubclass(id: 5)     || "${ResourceSubclass.name}->5"
        new HiddenResource()            || "${HiddenResource.name}->7"
        new UnidentifiedResource()      || "${UnidentifiedResource.name}->unidentified"
        'widget'                        || 'java.lang.String->widget'
        Resource                        || "java.lang.Class->class ${Resource.name}"
    }

    void 'cached and uncached resource links use the same overridden ident method'() {
        given:
        def mapping = new KeyValueMappingContext('')
        mapping.addPersistentEntity(ReviewResource)
        def uncached = configured(new DefaultLinkGenerator('http://localhost', ''))
        def cached = configured(new CachingLinkGenerator('http://localhost', ''))
        uncached.mappingContext = mapping
        cached.mappingContext = mapping
        assert cached.link(controller: 'book', action: 'show', resource: new ReviewResource(id: 1)) == '/book/show/1'
        ReviewResource.metaClass.ident = { -> delegate.externalId }
        def resources = [new ReviewResource(id: 1, externalId: 41), new ReviewResource(id: 1, externalId: 42)]

        when:
        def expected = resources.collect { uncached.link(controller: 'book', action: 'show', resource: it) }
        def actual = resources.collect { cached.link(controller: 'book', action: 'show', resource: it) }

        then:
        expected == ['/book/show/41', '/book/show/42']
        actual == expected

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(ReviewResource)
    }

    void 'cached and uncached resource links honor active Groovy categories in both orders'() {
        given:
        def mapping = new KeyValueMappingContext('')
        mapping.addPersistentEntity(CategoryResource)
        def resource = new CategoryResource(id: 1)

        when: 'plain is called before use(SlugCategory)'
        def uncachedPlainFirst = configured(new DefaultLinkGenerator('http://localhost', ''))
        def cachedPlainFirst = configured(new CachingLinkGenerator('http://localhost', ''))
        uncachedPlainFirst.mappingContext = mapping
        cachedPlainFirst.mappingContext = mapping

        def plain1 = cachedPlainFirst.link(controller: 'book', action: 'show', resource: resource)
        def expectedPlain1 = uncachedPlainFirst.link(controller: 'book', action: 'show', resource: resource)
        def cat1
        def expectedCat1
        use(SlugCategory) {
            cat1 = cachedPlainFirst.link(controller: 'book', action: 'show', resource: resource)
            expectedCat1 = uncachedPlainFirst.link(controller: 'book', action: 'show', resource: resource)
        }
        def plain1Again = cachedPlainFirst.link(controller: 'book', action: 'show', resource: resource)

        then:
        expectedPlain1 == '/book/show/1'
        expectedCat1 == '/book/show/slug'
        plain1 == expectedPlain1
        cat1 == expectedCat1
        plain1Again == expectedPlain1

        when: 'use(SlugCategory) is called before plain'
        def uncachedCatFirst = configured(new DefaultLinkGenerator('http://localhost', ''))
        def cachedCatFirst = configured(new CachingLinkGenerator('http://localhost', ''))
        uncachedCatFirst.mappingContext = mapping
        cachedCatFirst.mappingContext = mapping

        def cat2
        def expectedCat2
        use(SlugCategory) {
            cat2 = cachedCatFirst.link(controller: 'book', action: 'show', resource: resource)
            expectedCat2 = uncachedCatFirst.link(controller: 'book', action: 'show', resource: resource)
        }
        def plain2 = cachedCatFirst.link(controller: 'book', action: 'show', resource: resource)
        def expectedPlain2 = uncachedCatFirst.link(controller: 'book', action: 'show', resource: resource)
        def cat2Again
        use(SlugCategory) {
            cat2Again = cachedCatFirst.link(controller: 'book', action: 'show', resource: resource)
        }

        then:
        expectedCat2 == '/book/show/slug'
        expectedPlain2 == '/book/show/1'
        cat2 == expectedCat2
        plain2 == expectedPlain2
        cat2Again == expectedCat2
    }

    void "links to two instances of a resource are cached apart"() {
        given:
        def generator = configured(new CachingLinkGenerator('http://localhost', ''))

        expect:
        generator.link(resource: 'book', action: 'show', id: 1) == '/book/show/1'
        generator.link(resource: 'book', action: 'show', id: 2) == '/book/show/2'
        generator.link(resource: 'book', action: 'show', id: 1) == '/book/show/1'
    }

    void "a subclass that adds to the key of the superclass has its links cached by it"() {
        given: 'a generator whose key and links depend on a tenant'
        def generator = (TenantLinkGenerator) configured(new TenantLinkGenerator('http://localhost', ''))

        when:
        generator.tenant = 'one'
        def key = generator.linkKey(controller: 'book', action: 'list')
        def one = generator.link(controller: 'book', action: 'list')
        generator.tenant = 'two'
        def two = generator.link(controller: 'book', action: 'list')

        then:
        key == 'link[controller:book, action:list]tenant:onetarget[controller:book, namespace:null, action:list, method:*]'
        one == '/book/list'
        two == '/book/list'
        generator.renderedKeys == ['one', 'one', 'two']
    }

    void "a subclass that renders the values of the key itself is called for each"() {
        given:
        def generator = new UpperCaseKeyLinkGenerator('http://localhost')
        generator.requestStateLookupStrategy = new DefaultRequestStateLookupStrategy(request)

        expect:
        generator.linkKey(controller: 'book', action: 'list') ==
                'link[controller=BOOK, action=LIST]target[controller:book, namespace:null, action:list, method:*]'
    }

    private DefaultLinkGenerator configured(DefaultLinkGenerator generator) {
        def ctx = new MockApplicationContext()
        ctx.registerMockBean(GrailsApplication.APPLICATION_ID, new DefaultGrailsApplication())
        generator.grailsUrlConverter = new CamelCaseUrlConverter()
        generator.urlMappingsHolder = new DefaultUrlMappingsHolder(new DefaultUrlMappingEvaluator(ctx).evaluateMappings {
            "/$controller/$action?/$id?"()
        })
        generator
    }

    static class TenantLinkGenerator extends CachingLinkGenerator {

        String tenant
        List<String> renderedKeys = []

        TenantLinkGenerator(String serverBaseURL, String contextPath) {
            super(serverBaseURL, contextPath)
        }

        @Override
        protected String makeKey(String prefix, Map attrs) {
            renderedKeys << tenant
            super.makeKey(prefix, attrs) + 'tenant:' + tenant
        }
    }

    static class UpperCaseKeyLinkGenerator extends CachingLinkGenerator {

        UpperCaseKeyLinkGenerator(String serverBaseURL) {
            super(serverBaseURL)
        }

        @Override
        protected void appendKeyValue(StringBuilder buffer, Map map, Object key, Object value) {
            buffer.append(key).append('=').append(value.toString().toUpperCase())
        }
    }

    class MyCachingLinkGenerator extends CachingLinkGenerator {
        public MyCachingLinkGenerator(String serverBaseURL) {
            super(serverBaseURL)
        }
    }

    /**
     * Renders a key from the attributes alone, without calling the superclass, as the asset pipeline
     * plugin's {@code AssetSupportingCachingLinkGenerator} overrides {@code makeKey}.
     */
    static class AttributesOnlyKeyLinkGenerator extends CachingLinkGenerator {
        AttributesOnlyKeyLinkGenerator(String serverBaseURL, String contextPath) {
            super(serverBaseURL, contextPath)
        }

        @Override
        protected String makeKey(String prefix, Map attrs) {
            StringBuilder sb = new StringBuilder(prefix)
            appendMapKey(sb, attrs)
            sb.toString()
        }
    }

    static class ReviewResource {
        Long id
        Long externalId

        Long ident() {
            id
        }
    }

    static class CategoryResource {
        Long id

        Long ident() {
            id
        }
    }

    static class SlugCategory {
        static String ident(CategoryResource resource) {
            'slug'
        }
    }

    static class Resource {
        Long id

        Long ident() {
            id
        }

        String toString() {
            'widget'
        }
    }

    static class ResourceSubclass extends Resource {
    }

    // Not a public class, so that its method cannot be called directly
    @PackageScope
    static class HiddenResource {

        Long ident() {
            7
        }
    }

    static class UnidentifiedResource {

        String toString() {
            'unidentified'
        }
    }
}
