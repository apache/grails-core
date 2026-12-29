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

import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.web.authentication.RememberMeServices
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter
import org.springframework.security.web.savedrequest.RequestCache

import grails.plugin.springsecurity.web.filter.GrailsRememberMeAuthenticationFilter
import grails.testing.web.GrailsWebUnitTest

@Issue('https://github.com/apache/grails-core/issues/15879')
class RememberMeFilterBeanSpec extends Specification implements GrailsWebUnitTest {

    void setup() {
        ReflectionUtils.application = SpringSecurityUtils.application = grailsApplication
    }

    void cleanup() {
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    private Object rememberMeFilter(Class filterClass) {
        ConfigObject conf = new ConfigObject()
        conf.active = true
        conf.auth.loginFormUrl = '/my/login'
        if (filterClass != null) {
            conf.rememberMeAuthenticationFilterBeanClass = filterClass
        }
        ReflectionUtils.securityConfig = conf
        SpringSecurityUtils.reloadSecurityConfig()
        defineBeans(new SpringSecurityCoreGrailsPlugin(grailsApplication: grailsApplication).doWithSpring())
        applicationContext.getBean('rememberMeAuthenticationFilter')
    }

    void 'the filter of the plugin, and a subclass of it, get the login form URL: #filterClass.simpleName'() {
        when:
        def filter = rememberMeFilter(filterClass)

        then:
        filter.loginFormUrl == '/my/login'

        where:
        filterClass << [GrailsRememberMeAuthenticationFilter, SubclassedRememberMeFilter]
    }

    void 'a filter of the application that does not extend the one of the plugin starts without a login form URL'() {
        when:
        def filter = rememberMeFilter(ReplacementRememberMeFilter)

        then:
        filter instanceof ReplacementRememberMeFilter
    }
}

class SubclassedRememberMeFilter extends GrailsRememberMeAuthenticationFilter {

    SubclassedRememberMeFilter(AuthenticationManager authenticationManager, RememberMeServices rememberMeServices,
                               RequestCache requestCache) {
        super(authenticationManager, rememberMeServices, requestCache)
    }
}

class ReplacementRememberMeFilter extends RememberMeAuthenticationFilter {

    boolean createSessionOnSuccess

    ReplacementRememberMeFilter(AuthenticationManager authenticationManager, RememberMeServices rememberMeServices,
                                RequestCache requestCache) {
        super(authenticationManager, rememberMeServices)
    }
}
