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
import org.springframework.security.web.PortMapper
import org.springframework.security.web.PortResolver
import org.springframework.security.web.RedirectStrategy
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

    private Object entryPoint(Object continueFilterChain, Object loginFormUrl = '/login/auth', Class entryPointType = null,
                              Object ajaxLoginFormUrl = '/login/authAjax') {
        ConfigObject conf = new ConfigObject()
        conf.active = true
        conf.useX509 = true
        conf.auth.loginFormUrl = loginFormUrl
        conf.auth.ajaxLoginFormUrl = ajaxLoginFormUrl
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
            [null, Http403ForbiddenEntryPoint, X509NoArgEntryPoint, X509AjaxEntryPoint, X509BothConstructorsEntryPoint,
             X509AjaxBothConstructorsEntryPoint].each { Class configured ->
                ['/login/auth', 'https://idp.example.com/login', 'login/auth', ' /login/auth', '', '   ', null].each { Object url ->
                    ['/login/authAjax', 'login/authAjax', '', null].each { Object ajaxUrl ->
                        boolean continues = flag in [true, 'true']
                        Class resolved = configured ?: AjaxAwareAuthenticationEntryPoint
                        // what the definition of the login form sets and gives: a class takes it with a login URL constructor and the
                        // setters of the form login, a login URL is one that Spring Security redirects to, an Ajax URL starts with a slash
                        boolean urlOk = url != null && (url.startsWith('/') || url.startsWith('http://') || url.startsWith('https://'))
                        boolean ajaxOk = ajaxUrl == null || ajaxUrl.startsWith('/')
                        boolean classOk = resolved in [AjaxAwareAuthenticationEntryPoint, X509AjaxEntryPoint, X509AjaxBothConstructorsEntryPoint]
                        boolean keepsLogin = continues && urlOk && ajaxOk && classOk
                        // else the class that is configured, or Http403ForbiddenEntryPoint by default, is built with no arguments, as it
                        // always was with X.509, so that what started before still starts
                        Class fallback = configured ?: Http403ForbiddenEntryPoint
                        Class expectedType = keepsLogin ? resolved : fallback
                        boolean starts = keepsLogin || fallback.constructors.any { it.parameterCount == 0 }
                        rows << [flag, configured, url, ajaxUrl, expectedType, starts]
                    }
                }
            }
        }
        rows
    }

    @Unroll
    void 'the entry point with X.509 for the continue setting #flag, the class #configured, the login URL #url and the Ajax URL #ajaxUrl is #expected and starts: #starts'() {
        when:
        Object bean = null
        Throwable failure = null
        try {
            bean = entryPoint(flag, url, configured, ajaxUrl)
        } catch (BeansException e) {
            failure = e
        }

        then: 'an application that started with X.509 before still starts, and the entry point is the one the table says'
        (failure == null) == starts
        !starts || bean.class == expected

        where:
        [flag, configured, url, ajaxUrl, expected, starts] << entryPointRows()
    }

    private static List failurePointRows() {
        List rows = []
        // each class fails at one point of building the definition of the login form, or at none; the table says where
        [[X509AjaxBothConstructorsEntryPoint, 'nowhere', true], [X509ProtectedConstructorEntryPoint, 'nowhere, with a protected constructor', true],
         [X509ThrowingConstructorEntryPoint, 'the constructor', false], [X509ThrowingAjaxUrlEntryPoint, 'the Ajax login URL setter', false],
         [X509ThrowingForceHttpsEntryPoint, 'the force HTTPS setter', false], [X509ThrowingUseForwardEntryPoint, 'the use forward setter', false],
         [X509ThrowingPortMapperEntryPoint, 'the port mapper setter', false], [X509ThrowingPortResolverEntryPoint, 'the port resolver setter', false],
         [X509ThrowingRedirectStrategyEntryPoint, 'the redirect strategy setter', false], [X509ThrowingInitEntryPoint, 'the initialization', false],
        ].each { List kind ->
            [true, 'true', false].each { Object flag ->
                ['/login/auth', 'https://idp.example.com/login'].each { Object url ->
                    ['/login/authAjax', null].each { Object ajaxUrl ->
                        rows << [kind[0], kind[1], flag, url, ajaxUrl, kind[2] && flag in [true, 'true']]
                    }
                }
            }
        }
        rows
    }

    @Unroll
    void 'a class that fails at #failsAt, with the continue setting #flag, the login URL #url and the Ajax URL #ajaxUrl, keeps the login form entry point: #keeps'() {
        when:
        Object bean = entryPoint(flag, url, configured, ajaxUrl)

        then: 'the application starts, and the entry point goes to the login form only when its whole definition was built'
        bean.class == configured
        // the bean that Spring created from the login form definition is given the port mapper of the application; the fallback is not
        bean.portMapper.is(applicationContext.getBean('portMapper')) == keeps

        where:
        [configured, failsAt, flag, url, ajaxUrl, keeps] << failurePointRows()
    }

    void 'the login form definition is created on demand and is not a candidate for injection by type, so injection by type finds one entry point'() {
        when:
        Object bean = entryPoint(true)

        then: 'the login form bean is the one the entry point is made from, and there is no second entry point to choose from'
        applicationContext.getBeanDefinition('loginFormAuthenticationEntryPoint').lazyInit
        !applicationContext.getBeanDefinition('loginFormAuthenticationEntryPoint').autowireCandidate
        applicationContext.getBean(AuthenticationEntryPoint).is(bean)
        bean.is(applicationContext.getBean('loginFormAuthenticationEntryPoint'))
    }

    void 'with false the entry point is the 403 one'() {
        when:
        Object bean = entryPoint(false)

        then:
        bean.class == Http403ForbiddenEntryPoint
    }

    void 'an application that defines authenticationEntryPoint itself keeps its definition'() {
        given:
        entryPoint(true)

        when: 'the application redefines the bean after the plugin, as resources.groovy does'
        defineBeans {
            authenticationEntryPoint(Http403ForbiddenEntryPoint)
        }

        then:
        applicationContext.getBean('authenticationEntryPoint').class == Http403ForbiddenEntryPoint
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

class X509BothConstructorsEntryPoint implements AuthenticationEntryPoint {
    X509BothConstructorsEntryPoint() {
    }

    X509BothConstructorsEntryPoint(String loginUrl) {
        throw new IllegalStateException('a login URL given to a class that has no property of the form login')
    }

    @Override
    void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) {
        response.sendError(403)
    }
}

class X509AjaxBothConstructorsEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509AjaxBothConstructorsEntryPoint() {
        super('/login/auth')
    }

    X509AjaxBothConstructorsEntryPoint(String loginUrl) {
        super(loginUrl)
    }
}

class X509ProtectedConstructorEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    protected X509ProtectedConstructorEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    X509ProtectedConstructorEntryPoint() {
        super('/login/auth')
    }
}

class X509ThrowingConstructorEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingConstructorEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingConstructorEntryPoint(String loginUrl) {
        super('/login/auth')
        throw new IllegalStateException('the constructor of the login form fails')
    }
}

class X509ThrowingAjaxUrlEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingAjaxUrlEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingAjaxUrlEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    @Override
    void setAjaxLoginFormUrl(String url) {
        throw new IllegalStateException('the Ajax login URL setter fails')
    }
}

class X509ThrowingForceHttpsEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingForceHttpsEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingForceHttpsEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    @Override
    void setForceHttps(boolean forceHttps) {
        throw new IllegalStateException('the force HTTPS setter fails')
    }
}

class X509ThrowingUseForwardEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingUseForwardEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingUseForwardEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    @Override
    void setUseForward(boolean useForward) {
        throw new IllegalStateException('the use forward setter fails')
    }
}

class X509ThrowingPortMapperEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingPortMapperEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingPortMapperEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    @Override
    void setPortMapper(PortMapper portMapper) {
        throw new IllegalStateException('the port mapper setter fails')
    }
}

class X509ThrowingPortResolverEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingPortResolverEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingPortResolverEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    @Override
    void setPortResolver(PortResolver portResolver) {
        throw new IllegalStateException('the port resolver setter fails')
    }
}

class X509ThrowingRedirectStrategyEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingRedirectStrategyEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingRedirectStrategyEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    @Override
    void setRedirectStrategy(RedirectStrategy redirectStrategy) {
        throw new IllegalStateException('the redirect strategy setter fails')
    }
}

class X509ThrowingInitEntryPoint extends AjaxAwareAuthenticationEntryPoint {
    X509ThrowingInitEntryPoint() {
        super('/login/auth')
    }

    X509ThrowingInitEntryPoint(String loginUrl) {
        super(loginUrl)
    }

    private boolean formProperties

    @Override
    void setUseForward(boolean useForward) {
        formProperties = true
        super.setUseForward(useForward)
    }

    @Override
    void afterPropertiesSet() {
        if (formProperties) {
            throw new IllegalStateException('the initialization of the login form fails')
        }
        super.afterPropertiesSet()
    }
}
