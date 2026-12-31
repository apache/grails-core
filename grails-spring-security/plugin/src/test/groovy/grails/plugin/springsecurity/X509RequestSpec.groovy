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
package grails.plugin.springsecurity

import java.security.KeyStore
import java.security.cert.X509Certificate

import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import jakarta.servlet.FilterChain
import jakarta.servlet.ServletRequest
import jakarta.servlet.ServletResponse
import jakarta.servlet.http.HttpServletResponse

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.security.web.FilterChainProxy

import grails.testing.web.GrailsWebUnitTest

/**
 * What an application answers when X.509 is on, through the filter chain the plugin builds. alice has a user and the role ROLE_USER,
 * mallory has a certificate and no user, bob logs in with the form. {@code /secure/page} needs authentication, {@code /admin/page}
 * needs ROLE_ADMIN, and {@code /login/**} is permitted to all. Each row is one request, or the steps of one session.
 *
 * <pre>
 * continue...  Request                                                       Answer
 * true         no certificate, /secure/page                                  302 to /login/auth
 * true         no certificate, Ajax, /secure/page                            302 to /login/authAjax
 * true         alice's certificate, /secure/page                             200 as alice
 * true         alice's certificate, /admin/page (a role she lacks)           403, forward to /login/denied
 * true         mallory's certificate, /secure/page                           302 to /login/auth
 * true         mallory's certificate, /login/auth                            200 anonymous
 * true         bob, no certificate: /secure/page, POST the form, /secure/page 302 to the form, 302 back, 200 as bob
 * true         bob with mallory's certificate, the same three steps          302 to the form, 302 back, 200 as bob
 * false        no certificate, /secure/page, plain and Ajax                  403 for both
 * false        alice's certificate, /secure/page                             200 as alice
 * false        mallory's certificate, /secure/page or /login/auth            UsernameNotFoundException out of the chain
 * false        bob, no certificate: /login/auth, POST the form, /secure/page 200, 302, 200 as bob
 * </pre>
 *
 * Before this change the answer for the default, true, was 403 for the three rows with no usable certificate on a secured page and
 * for the login steps of bob; every row with false is as it always was, which is why they are here: only the default moves.
 */
@Issue(['https://github.com/apache/grails-core/issues/15863', 'https://github.com/apache/grails-core/issues/15864'])
class X509RequestSpec extends Specification implements GrailsWebUnitTest {

    static class Users implements UserDetailsService {

        @Override
        UserDetails loadUserByUsername(String username) {
            if (username in ['alice', 'bob']) {
                return new User(username, '{noop}secret', [new SimpleGrantedAuthority('ROLE_USER')])
            }
            throw new UsernameNotFoundException(username)
        }
    }

    @Shared
    Map<String, X509Certificate> certificates = [:]

    void setupSpec() {
        File directory = File.createTempDir('x509-request-spec', '')
        try {
            ['alice', 'mallory'].each { String name ->
                File store = new File(directory, name + '.p12')
                Process keytool = new ProcessBuilder(System.getProperty('java.home') + '/bin/keytool', '-genkeypair', '-alias', name,
                        '-dname', 'CN=' + name, '-keyalg', 'RSA', '-keysize', '2048', '-validity', '2', '-keystore', store.path,
                        '-storetype', 'PKCS12', '-storepass', 'changeit').redirectErrorStream(true).start()
                String output = keytool.inputStream.text
                assert keytool.waitFor() == 0, output
                KeyStore keys = KeyStore.getInstance('PKCS12')
                store.withInputStream { InputStream stream -> keys.load(stream, 'changeit'.toCharArray()) }
                certificates[name] = (X509Certificate) keys.getCertificate(name)
            }
        }
        finally {
            directory.deleteDir()
        }
    }

    void setup() {
        ReflectionUtils.application = SpringSecurityUtils.application = grailsApplication
    }

    void cleanup() {
        SecurityContextHolder.clearContext()
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    private FilterChainProxy chain(Object continueFilterChain) {
        ConfigObject conf = new ConfigObject()
        conf.active = true
        conf.useX509 = true
        conf.securityConfigType = 'InterceptUrlMap'
        conf.interceptUrlMap = [
                [pattern: '/login/**', access: ['permitAll']],
                [pattern: '/admin/**', access: ['ROLE_ADMIN']],
                [pattern: '/secure/**', access: ['isAuthenticated()']]]
        conf.x509.continueFilterChainOnUnsuccessfulAuthentication = continueFilterChain
        ReflectionUtils.securityConfig = conf
        SpringSecurityUtils.reloadSecurityConfig()
        SpringSecurityCoreGrailsPlugin plugin = new SpringSecurityCoreGrailsPlugin(grailsApplication: grailsApplication)
        PluginBeanRegistration.register(plugin, applicationContext)
        defineBeans { userDetailsService(Users) }
        // the filters of the chain are put in it when the application context is ready, as they are at startup
        plugin.applicationContext = applicationContext
        plugin.doWithApplicationContext()
        (FilterChainProxy) applicationContext.getBean('springSecurityFilterChain')
    }

    /** one request through the chain, as what an application answers: the status, where it goes, and who is signed in at the end */
    private String answer(FilterChainProxy proxy, Map<String, MockHttpSession> client, Map step) {
        MockHttpServletRequest request = new MockHttpServletRequest(step.method ?: 'GET', step.uri)
        request.session = client.session
        if (step.certificate) {
            request.setAttribute('jakarta.servlet.request.X509Certificate', [certificates[step.certificate]] as X509Certificate[])
        }
        if (step.ajax) {
            request.addHeader('X-Requested-With', 'XMLHttpRequest')
        }
        step.parameters?.each { String name, String value -> request.addParameter(name, value) }
        MockHttpServletResponse response = new MockHttpServletResponse()
        String who = null
        try {
            proxy.doFilter(request, response, { ServletRequest req, ServletResponse res ->
                who = SecurityContextHolder.context.authentication?.name
                ((HttpServletResponse) res).status = 200
            } as FilterChain)
        }
        catch (Exception e) {
            return e.class.simpleName
        }
        finally {
            SecurityContextHolder.clearContext()
            // a login starts a new session, which the client follows with its cookie
            MockHttpSession next = (MockHttpSession) request.getSession(false)
            if (next != null) {
                client.session = next
            }
        }
        if (response.forwardedUrl) {
            return "${response.status}, forward to ${response.forwardedUrl}".toString()
        }
        if (response.redirectedUrl) {
            return "${response.status} to ${response.redirectedUrl.replace('http://localhost', '')}".toString()
        }
        "${response.status} ${who == null || who.contains('anonymous') ? 'anonymous' : 'as ' + who}".toString()
    }

    private static Map page(String uri, String certificate = null, boolean ajax = false) {
        [uri: uri, certificate: certificate, ajax: ajax]
    }

    private static Map form() {
        [method: 'POST', uri: '/login/authenticate', parameters: [username: 'bob', password: 'secret']]
    }

    void 'with the setting #setting, #description is answered #expected'() {
        given:
        FilterChainProxy proxy = chain(setting)
        Map<String, MockHttpSession> client = [session: new MockHttpSession()]

        expect:
        steps.collect { Map step -> answer(proxy, client, step) } == expected

        where:
        setting | description                                                  | steps                                                                  || expected
        true    | 'no certificate on a secured page'                           | [page('/secure/page')]                                                  || ['302 to /login/auth']
        true    | 'no certificate on a secured page, by Ajax'                  | [page('/secure/page', null, true)]                                      || ['302 to /login/authAjax']
        true    | "alice's certificate on a secured page"                      | [page('/secure/page', 'alice')]                                         || ['200 as alice']
        true    | "alice's certificate on a page of a role she lacks"          | [page('/admin/page', 'alice')]                                          || ['403, forward to /login/denied']
        true    | "mallory's certificate on a secured page"                    | [page('/secure/page', 'mallory')]                                       || ['302 to /login/auth']
        true    | "mallory's certificate on the login page"                    | [page('/login/auth', 'mallory')]                                        || ['200 anonymous']
        true    | 'bob, with no certificate, logging in with the form'         | [page('/secure/page'), form(), page('/secure/page')]                     || ['302 to /login/auth', '302 to /secure/page?continue', '200 as bob']
        true    | "bob, with mallory's certificate, logging in with the form"  | [page('/secure/page', 'mallory'), form(), page('/secure/page', 'mallory')] || ['302 to /login/auth', '302 to /secure/page?continue', '200 as bob']
        false   | 'no certificate on a secured page'                           | [page('/secure/page')]                                                  || ['403 anonymous']
        false   | 'no certificate on a secured page, by Ajax'                  | [page('/secure/page', null, true)]                                      || ['403 anonymous']
        false   | "alice's certificate on a secured page"                      | [page('/secure/page', 'alice')]                                         || ['200 as alice']
        false   | "mallory's certificate on a secured page"                    | [page('/secure/page', 'mallory')]                                       || ['UsernameNotFoundException']
        false   | "mallory's certificate on the login page"                    | [page('/login/auth', 'mallory')]                                        || ['UsernameNotFoundException']
        false   | 'bob, with no certificate, logging in with the form'         | [page('/login/auth'), form(), page('/secure/page')]                      || ['200 anonymous', '302 to /', '200 as bob']
    }
}
