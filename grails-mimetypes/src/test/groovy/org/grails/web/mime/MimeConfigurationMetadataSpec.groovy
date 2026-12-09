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
package org.grails.web.mime

import groovy.json.JsonSlurper
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.context.ApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.MutablePropertySources
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.support.GenericWebApplicationContext

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.spring.BeanBuilder
import grails.util.GrailsWebMockUtil
import grails.web.mime.MimeType
import org.grails.config.PropertySourcesConfig
import org.grails.core.lifecycle.ShutdownOperations
import org.grails.plugins.web.mime.MimeTypesConfiguration
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * The configuration metadata published for the settings that ignore the {@code Accept} header of some user agents is
 * what an IDE and the configReport command show as each setting's default, so it has to state the default an
 * application gets when the setting is not configured.
 */
class MimeConfigurationMetadataSpec extends Specification {

    private static final String METADATA = 'META-INF/spring-configuration-metadata.json'

    private static final String USER_AGENTS = 'grails.mime.disable.accept.header.userAgents'

    private static final String USER_AGENTS_XHR = 'grails.mime.disable.accept.header.userAgentsXhr'

    private static final String FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0'

    @Shared
    Map<String, Map> publishedProperties

    void setupSpec() {
        List<Map> metadata = getClass().classLoader.getResources(METADATA).toList().collect { URL resource ->
            (Map) new JsonSlurper().parse(resource)
        }.unique()
        List<Map> acceptHeaderProperties = metadata.collectMany { Map published ->
            (List<Map>) published.get('properties') ?: []
        }.findAll { Map property ->
            property.get('name') in [USER_AGENTS, USER_AGENTS_XHR]
        }
        assert acceptHeaderProperties*.get('name').sort() == [USER_AGENTS, USER_AGENTS_XHR]
        publishedProperties = acceptHeaderProperties.collectEntries { Map property ->
            [(property.get('name')): property]
        }
    }

    void setup() {
        ShutdownOperations.runOperations()
    }

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
        ShutdownOperations.runOperations()
    }

    @Unroll
    void 'test the metadata states no default for the user agents, so the Accept header of #browser is honored when they are not configured'() {
        expect: 'the metadata gives no default list'
        !publishedProperties[USER_AGENTS].containsKey('defaultValue')

        and: 'an application that does not configure them answers the browser in the format its Accept header asks for'
        responseFormat([:], userAgent, false) == 'json'

        and: 'the list Grails 7 defaulted to would have ignored it'
        responseFormat([(USER_AGENTS): ['Gecko', 'WebKit', 'Presto', 'Trident']], userAgent, false) == 'html'

        where:
        browser             | userAgent
        'Firefox (Gecko)'   | FIREFOX
        'Chrome (WebKit)'   | 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
        'Opera (Presto)'    | 'Opera/9.80 (Windows NT 6.1; WOW64) Presto/2.12.388 Version/12.18'
        'Internet Explorer' | 'Mozilla/5.0 (Windows NT 10.0; Trident/7.0; rv:11.0) like Gecko'
    }

    void 'test the metadata states the default for XHR requests that an application gets when it does not configure it'() {
        given: 'an application that ignores the Accept header of Firefox'
        Map<String, Object> userAgents = [(USER_AGENTS): ['Gecko']]
        Object publishedDefault = publishedProperties[USER_AGENTS_XHR].defaultValue

        expect: 'an XHR request is answered the same with the published default as without the setting'
        publishedDefault == false
        responseFormat(userAgents, FIREFOX, true) == 'json'
        responseFormat(userAgents + [(USER_AGENTS_XHR): publishedDefault], FIREFOX, true) == 'json'

        and: 'the other value subjects it to the user agents'
        responseFormat(userAgents + [(USER_AGENTS_XHR): !publishedDefault], FIREFOX, true) == 'html'
    }

    /**
     * The format the response of a request asking for JSON, from a client with the given user agent, is written in
     * by an application with the given settings.
     */
    private String responseFormat(Map<String, Object> settings, String userAgent, boolean xhr) {
        ShutdownOperations.runOperations()
        GrailsApplication application = new DefaultGrailsApplication()
        MutablePropertySources propertySources = new MutablePropertySources()
        propertySources.addLast(new MapPropertySource('grails', [
                'grails.mime.types': [html: ['text/html', 'application/xhtml+xml'], json: ['application/json', 'text/json']]
        ] + settings))
        application.config = new PropertySourcesConfig(propertySources)

        GrailsWebRequest webRequest = boundRequest(application)
        MockHttpServletRequest request = (MockHttpServletRequest) webRequest.currentRequest
        request.addHeader('Accept', 'application/json')
        request.addHeader('User-Agent', userAgent)
        if (xhr) {
            request.addHeader('X-Requested-With', 'XMLHttpRequest')
        }
        webRequest.currentResponse.withFormat {
            html { 'html' }
            json { 'json' }
        }
    }

    private static GrailsWebRequest boundRequest(GrailsApplication application) {
        MockServletContext servletContext = new MockServletContext()
        GenericWebApplicationContext context = new GenericWebApplicationContext(servletContext)
        servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context)
        context.beanFactory.registerSingleton('mimeUtility', new DefaultMimeUtility(mimeTypes(application)))
        context.beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, application)
        context.refresh()
        GrailsWebMockUtil.bindMockWebRequest(context)
    }

    private static MimeType[] mimeTypes(GrailsApplication application) {
        GenericApplicationContext mainContext = new GenericApplicationContext()
        mainContext.refresh()
        application.applicationContext = mainContext
        BeanBuilder beanBuilder = new BeanBuilder()
        beanBuilder.beans {
            grailsApplication = application
            mimeConfiguration(MimeTypesConfiguration, application, [])
        }
        ApplicationContext context = beanBuilder.createApplicationContext()
        context.getBean(MimeTypesConfiguration).mimeTypes()
    }
}
