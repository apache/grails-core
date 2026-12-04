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

import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse

import org.springframework.beans.BeansException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint

import grails.plugin.springsecurity.web.authentication.AjaxAwareAuthenticationEntryPoint
import grails.testing.web.GrailsWebUnitTest

@Issue(['https://github.com/apache/grails-core/issues/15863', 'https://github.com/apache/grails-core/issues/15864'])
class X509EntryPointSpec extends Specification implements GrailsWebUnitTest {

    void setup() {
        ReflectionUtils.application = SpringSecurityUtils.application = grailsApplication
    }

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    private Object entryPoint(Object continueFilterChain, Object loginFormUrl = '/login/auth', Class entryPointType = null) {
        ConfigObject conf = new ConfigObject()
        conf.active = true
        conf.useX509 = true
        conf.auth.loginFormUrl = loginFormUrl
        if (entryPointType != null) {
            conf.authenticationEntryPointBeanClass = entryPointType
        }
        conf.x509.continueFilterChainOnUnsuccessfulAuthentication = continueFilterChain
        ReflectionUtils.securityConfig = conf
        defineBeans(new SpringSecurityCoreGrailsPlugin(grailsApplication: grailsApplication).doWithSpring())
        assert applicationContext.containsBean('x509ProcessingFilter'), 'the X.509 beans are defined'
        applicationContext.getBean('authenticationEntryPoint')
    }

    void 'a request without a usable certificate goes to the form or gets a 403 by the setting #value'() {
        expect: 'true, the default, keeps the entry point that redirects to the login form; false makes it a bare 403'
        entryPoint(value).class == type

        where:
        value     || type
        true      || AjaxAwareAuthenticationEntryPoint
        'true'    || AjaxAwareAuthenticationEntryPoint
        'TRUE'    || AjaxAwareAuthenticationEntryPoint
        ' true '  || AjaxAwareAuthenticationEntryPoint
        'yes'     || AjaxAwareAuthenticationEntryPoint
        'on'      || AjaxAwareAuthenticationEntryPoint
        '1'       || AjaxAwareAuthenticationEntryPoint
        false     || Http403ForbiddenEntryPoint
        'false'   || Http403ForbiddenEntryPoint
        'FALSE'   || Http403ForbiddenEntryPoint
        ' false ' || Http403ForbiddenEntryPoint
        'no'      || Http403ForbiddenEntryPoint
        'off'     || Http403ForbiddenEntryPoint
        '0'       || Http403ForbiddenEntryPoint
    }

    void 'the setting never set takes the default of DefaultSecurityConfig, which continues the chain'() {
        given: 'a configuration that does not mention the setting, with the defaults of the plugin merged in as they are at startup'
        ConfigObject conf = new ConfigObject()
        conf.active = true
        conf.useX509 = true
        ReflectionUtils.securityConfig = conf
        SpringSecurityUtils.reloadSecurityConfig()
        assert ReflectionUtils.securityConfig.x509.continueFilterChainOnUnsuccessfulAuthentication == true

        when:
        defineBeans(new SpringSecurityCoreGrailsPlugin(grailsApplication: grailsApplication).doWithSpring())

        then: 'the request without a certificate goes to the form, as the issues ask'
        applicationContext.getBean('authenticationEntryPoint').class == AjaxAwareAuthenticationEntryPoint
    }

    void 'the setting set to null means true'() {
        expect:
        entryPoint(null).class == AjaxAwareAuthenticationEntryPoint
    }

    @Unroll
    void "a value that is no boolean, '#value', fails at startup, as it did when the filter converted it"() {
        when:
        entryPoint(value)

        then: 'the conversion error says the value is not a boolean, so the setting that is wrong can be found'
        BeansException e = thrown()
        e.message.contains('Invalid boolean value')

        where:
        value << ['maybe', '', '   ']
    }

    private static List entryPointRows() {
        List rows = []
        [true, 'true', false, 'false'].each { Object flag ->
            [null, Http403ForbiddenEntryPoint, X509NoArgEntryPoint, X509AjaxEntryPoint].each { Class configured ->
                ['/login/auth', '', '   ', null].each { Object url ->
                    boolean continues = flag in [true, 'true']
                    boolean urlGiven = url != null && url.toString().trim()
                    Class resolved = configured ?: AjaxAwareAuthenticationEntryPoint
                    boolean takesUrl = resolved.constructors.any { it.parameterTypes == [String] as Class[] }
                    boolean noArgBefore = resolved.constructors.any { it.parameterCount == 0 }
                    // the login entry point stays when X.509 continues and there is a URL for a class that takes one, and else the
                    // class that is configured, or Http403ForbiddenEntryPoint by default, is built with no arguments, as it always was
                    boolean keepsLogin = continues && urlGiven && takesUrl
                    Class expectedType = keepsLogin ? resolved : (configured ?: Http403ForbiddenEntryPoint)
                    boolean starts = keepsLogin || (configured ?: Http403ForbiddenEntryPoint).constructors.any { it.parameterCount == 0 }
                    rows << [flag, configured, url, expectedType, starts]
                }
            }
        }
        rows
    }

    @Unroll
    void 'the entry point with X.509 for the continue setting #flag, the class #configured and the login URL #url starts as #expected: #starts'() {
        when:
        Object bean = null
        Throwable failure = null
        try {
            bean = entryPoint(flag, url, configured)
        } catch (BeansException e) {
            failure = e
        }

        then: 'an application that started with X.509 before still starts, and the entry point is the one the table says'
        (failure == null) == starts
        !starts || bean.class == expected

        where:
        [flag, configured, url, expected, starts] << entryPointRows()
    }

    void 'the filter is told the setting as one boolean, also when it is the string #value'() {
        when:
        entryPoint(value)

        then: 'a request without a certificate is refused rather than passed down the chain when it is false'
        applicationContext.getBeanDefinition('x509ProcessingFilter').propertyValues
                .get('continueFilterChainOnUnsuccessfulAuthentication') == expected

        where:
        value     || expected
        'true'    || true
        'false'   || false
        'yes'     || true
        'on'      || true
        '1'       || true
        ' true '  || true
        'no'      || false
        'off'     || false
        '0'       || false
    }
}

class X509NoArgEntryPoint implements AuthenticationEntryPoint {
    @Override
    void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) {
        response.sendError(403)
    }
}

class X509AjaxEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509AjaxEntryPoint(String loginUrl) {
        super(loginUrl)
    }
}
