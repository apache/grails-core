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
package grails.plugin.springsecurity.web.access.intercept

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import groovy.util.logging.Slf4j

import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockFilterChain
import org.springframework.security.access.SecurityConfig
import org.springframework.security.access.vote.AuthenticatedVoter
import org.springframework.security.access.vote.RoleVoter
import org.springframework.security.web.FilterInvocation
import org.springframework.util.AntPathMatcher

import grails.plugin.springsecurity.AbstractUnitSpec
import grails.plugin.springsecurity.ReflectionUtils
import grails.web.mapping.UrlMappingInfo
import org.grails.web.servlet.mvc.GrailsWebRequest
import org.grails.web.util.WebUtils

/**
 * @author Burt Beckwith
 */
class InterceptUrlMapFilterInvocationDefinitionSpec extends AbstractUnitSpec {

    private InterceptUrlMapFilterInvocationDefinition fid = new InterceptUrlMapFilterInvocationDefinition()

    void 'cached matches preserve first rule order, method restrictions and the current no-rule policy'() {
        given:
        ReflectionUtils.setConfigProperty('interceptUrlMap',
                [[pattern: '/secure/**', access: 'ROLE_FIRST', httpMethod: 'GET'],
                 [pattern: '/secure/item', access: 'ROLE_EXACT', httpMethod: 'GET'],
                 [pattern: '/secure/item', access: 'ROLE_WRITE', httpMethod: 'POST']])
        def invocation = new FilterInvocation(request, response, new MockFilterChain())
        request.requestURI = '/Secure/Item?x=1'
        request.method = 'GET'

        expect:
        fid.getAttributes(invocation)*.attribute == ['ROLE_FIRST']
        fid.getAttributes(invocation)*.attribute == ['ROLE_FIRST']

        when:
        request.method = 'POST'

        then:
        fid.getAttributes(invocation)*.attribute == ['ROLE_WRITE']

        when:
        request.method = 'PATCH'

        then:
        fid.getAttributes(invocation) == null

        when:
        fid.rejectIfNoRule = true

        then:
        fid.getAttributes(invocation)*.attribute == ['_DENY_']

        when:
        ReflectionUtils.setConfigProperty('interceptUrlMap', [[pattern: '/secure/item', access: 'ROLE_NEW']])
        fid.reset()

        then:
        fid.getAttributes(invocation)*.attribute == ['ROLE_NEW']

        when:
        request.method = 'GET'

        then:
        fid.getAttributes(invocation)*.attribute == ['ROLE_NEW']
    }

    void 'the request method #method resolves to #expected like HttpMethod.valueOf'() {
        given:
        ReflectionUtils.setConfigProperty('interceptUrlMap',
                [[pattern: '/secure/**', access: 'ROLE_ADMIN', httpMethod: 'POST'],
                 [pattern: '/secure/**', access: 'ROLE_CUSTOM', httpMethod: 'CUSTOM'],
                 [pattern: '/**', access: 'permitAll']])
        request.requestURI = '/secure/item'
        request.method = method
        def invocation = new FilterInvocation(request, response, new MockFilterChain())

        expect:
        fid.getAttributes(invocation)*.toString() == [expected]

        where:
        method     || expected
        'POST'     || 'ROLE_ADMIN'
        'post'     || 'ROLE_ADMIN'
        'Post'     || 'ROLE_ADMIN'
        'PO\uFB06' || 'ROLE_ADMIN'
        'get'      || 'permitAll'
        'CUSTOM'   || 'ROLE_CUSTOM'
        'custom'   || 'permitAll'
        'Custom'   || 'permitAll'
    }

    void 'cached results are kept apart for request methods that differ only in case, starting with #methods'() {
        given:
        ReflectionUtils.setConfigProperty('interceptUrlMap',
                [[pattern: '/secure/**', access: 'ROLE_ADMIN', httpMethod: 'POST'],
                 [pattern: '/secure/**', access: 'ROLE_CUSTOM', httpMethod: 'CUSTOM'],
                 [pattern: '/**', access: 'permitAll']])
        request.requestURI = '/secure/item'
        def invocation = new FilterInvocation(request, response, new MockFilterChain())
        def expected = [POST: 'ROLE_ADMIN', post: 'ROLE_ADMIN', CUSTOM: 'ROLE_CUSTOM', custom: 'permitAll']

        when:
        def resolved = (methods + methods).collect { String method ->
            request.method = method
            fid.getAttributes(invocation)*.toString()
        }

        then:
        resolved == (methods + methods).collect { String method -> [expected[method]] }

        when:
        ReflectionUtils.setConfigProperty('interceptUrlMap', [[pattern: '/**', access: 'ROLE_NEW']])
        fid.reset()

        then:
        methods.every { String method ->
            request.method = method
            fid.getAttributes(invocation)*.attribute == ['ROLE_NEW']
        }

        where:
        methods << [['POST', 'post', 'CUSTOM', 'custom'], ['custom', 'CUSTOM', 'post', 'POST']]
    }

    void 'an in-flight lookup cannot restore a stale rule after reset'() {
        given:
        def started = new CountDownLatch(1)
        def resume = new CountDownLatch(1)
        def matcher = new AntPathMatcher() {
            @Override
            boolean match(String pattern, String path) {
                if (pattern == '/old/**') {
                    started.countDown()
                    assert resume.await(10, TimeUnit.SECONDS)
                }
                super.match(pattern, path)
            }
        }
        def source = new MatchingUrlMap(matcher)
        ReflectionUtils.setConfigProperty('interceptUrlMap', [[pattern: '/old/**', access: 'ROLE_OLD']])
        source.reset()
        request.requestURI = '/old/path'
        def invocation = new FilterInvocation(request, response, new MockFilterChain())

        when:
        def pending = CompletableFuture.supplyAsync { source.getAttributes(invocation) }
        assert started.await(10, TimeUnit.SECONDS)
        ReflectionUtils.setConfigProperty('interceptUrlMap', [[pattern: '/**', access: 'ROLE_NEW']])
        source.reset()
        resume.countDown()

        then:
        pending.get(10, TimeUnit.SECONDS)*.attribute == ['ROLE_OLD']
        source.getAttributes(invocation)*.attribute == ['ROLE_NEW']

        cleanup:
        resume.countDown()
    }

    void 'repeated positive and negative lookups skip pattern matching until the cache evicts them'() {
        given:
        def matcher = new CountingMatcher()
        def source = new MatchingUrlMap(matcher)
        ReflectionUtils.setConfigProperty('interceptUrlMap', [[pattern: '/secure/**', access: 'ROLE_USER']])
        def invocation = new FilterInvocation(request, response, new MockFilterChain())

        when:
        2.times {
            request.requestURI = '/secure/item'
            assert source.getAttributes(invocation)*.attribute == ['ROLE_USER']
            request.requestURI = '/missing'
            assert source.getAttributes(invocation) == null
        }

        then:
        matcher.calls == 2

        when:
        4200.times { int id ->
            request.requestURI = "/other/$id"
            source.getAttributes(invocation)
        }
        request.requestURI = '/missing'

        then:
        source.getAttributes(invocation) == null
        matcher.calls == 4203
    }

    void 'store mapping'() {
        expect:
        !fid.configAttributeMap

        when:
        fid.storeMapping '/foo/bar', null, ['ROLE_ADMIN']

        then:
        1 == fid.configAttributeMap.size()

        when:
        fid.storeMapping '/foo/bar', null, ['ROLE_USER']

        then:
        1 == fid.configAttributeMap.size()

        when:
        fid.storeMapping '/other/path', null, ['ROLE_SUPERUSER']

        then:
        2 == fid.configAttributeMap.size()
    }

    void 'initialize'() {
        when:
        ReflectionUtils.setConfigProperty('interceptUrlMap',
                [[pattern: '/foo/**', access: 'ROLE_ADMIN'],
                 [pattern: '/bar/**', access: ['ROLE_BAR', 'ROLE_BAZ']]])

        fid.roleVoter = applicationContext.getBean('roleVoter')
        fid.authenticatedVoter = applicationContext.getBean('authenticatedVoter')

        then:
        !fid.configAttributeMap

        when:
        fid.initialize()

        then:
        2 == fid.configAttributeMap.size()

        when:
        fid.resetConfigs()

        fid.initialize()

        then:
        !fid.configAttributeMap
    }

    void 'initialize with new syntax'() {
        when:
        ReflectionUtils.setConfigProperty('interceptUrlMap',
                [[pattern: '/foo/**', access: 'ROLE_ADMIN', httpMethod: HttpMethod.POST],
                 [pattern: '/bar/**', access: ['ROLE_BAR', 'ROLE_BAZ']]])

        fid.roleVoter = new RoleVoter()
        fid.authenticatedVoter = new AuthenticatedVoter()

        then:
        !fid.configAttributeMap

        when:
        fid.initialize()

        then:
        2 == fid.configAttributeMap.size()

        when:
        def interceptedUrls = ([] + fid.configAttributeMap).sort { it.pattern }

        then:
        interceptedUrls[0].pattern == '/bar/**'
        !interceptedUrls[0].httpMethod
        null == interceptedUrls[0].https
        interceptedUrls[0].configAttributes*.attribute.sort() == ['ROLE_BAR', 'ROLE_BAZ']

        interceptedUrls[1].pattern == '/foo/**'
        interceptedUrls[1].httpMethod == HttpMethod.POST
        null == interceptedUrls[1].https
        interceptedUrls[1].configAttributes*.attribute == ['ROLE_ADMIN']
    }

    void 'determineUrl'() {
        when:
        def chain = new MockFilterChain()
        request.contextPath = '/context'

        request.requestURI = '/context/foo'

        then:
        '/foo' == fid.determineUrl(new FilterInvocation(request, response, chain))

        when:
        request.requestURI = '/context/fOo/Bar?x=1&y=2'

        then:
        '/foo/bar' == fid.determineUrl(new FilterInvocation(request, response, chain))
    }

    void 'supports'() {
        expect:
        fid.supports FilterInvocation
    }

    void 'getAttributes'() {
        when:
        def chain = new MockFilterChain()
        FilterInvocation filterInvocation = new FilterInvocation(request, response, chain)

        MockInterceptUrlMapFilterInvocationDefinition fid

        def initializeFid = {
            fid = new MockInterceptUrlMapFilterInvocationDefinition()
            fid.initialize()
            WebUtils.storeGrailsWebRequest new GrailsWebRequest(request, response, servletContext)
            fid
        }

        def checkConfigAttributeForUrl = { config, String url ->
            request.requestURI = url
            fid.url = url
            assert config == fid.getAttributes(filterInvocation), "Checking config for $url"
            true
        }

        def configAttribute = [new SecurityConfig('ROLE_ADMIN'), new SecurityConfig('ROLE_SUPERUSER')]
        def moreSpecificConfigAttribute = [new SecurityConfig('ROLE_SUPERUSER')]
        fid = initializeFid()
        fid.storeMapping '/secure/**', null, configAttribute
        fid.storeMapping '/secure/reallysecure/**', null, moreSpecificConfigAttribute

        then:
        checkConfigAttributeForUrl(configAttribute, '/secure/reallysecure/list')
        checkConfigAttributeForUrl(configAttribute, '/secure/list')

        when:
        fid = initializeFid()
        fid.storeMapping '/secure/reallysecure/**', null, moreSpecificConfigAttribute
        fid.storeMapping '/secure/**', null, configAttribute

        then:
        checkConfigAttributeForUrl(moreSpecificConfigAttribute, '/secure/reallysecure/list')
        checkConfigAttributeForUrl(configAttribute, '/secure/list')

        when:
        fid = initializeFid()
        configAttribute = [new SecurityConfig('IS_AUTHENTICATED_FULLY')]
        moreSpecificConfigAttribute = [new SecurityConfig('IS_AUTHENTICATED_ANONYMOUSLY')]
        fid.storeMapping '/unprotected/**', null, moreSpecificConfigAttribute
        fid.storeMapping '/**/*.jsp', null, configAttribute

        then:
        checkConfigAttributeForUrl(moreSpecificConfigAttribute, '/unprotected/b.jsp')
        checkConfigAttributeForUrl(moreSpecificConfigAttribute, '/unprotected/path')
        checkConfigAttributeForUrl(moreSpecificConfigAttribute, '/unprotected/path/x.jsp')
        checkConfigAttributeForUrl(configAttribute, '/b.jsp')
        checkConfigAttributeForUrl(null, '/path')
    }
}

@Slf4j
class MockInterceptUrlMapFilterInvocationDefinition extends InterceptUrlMapFilterInvocationDefinition {

    String url

    protected String findGrailsUrl(UrlMappingInfo mapping) { url }
}

class MatchingUrlMap extends InterceptUrlMapFilterInvocationDefinition {
    MatchingUrlMap(AntPathMatcher matcher) {
        urlMatcher = matcher
    }
}

class CountingMatcher extends AntPathMatcher {
    int calls

    @Override
    boolean match(String pattern, String path) {
        calls++
        super.match(pattern, path)
    }
}
