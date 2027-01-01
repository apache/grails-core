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

package grails.plugin.springsecurity.rest

import net.spy.memcached.DefaultHashAlgorithm
import net.spy.memcached.spring.MemcachedClientFactoryBean

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.core.env.Environment

import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.rest.token.generation.SecureRandomTokenGenerator
import grails.plugin.springsecurity.rest.token.storage.memcached.CustomSerializingTranscoder
import grails.plugin.springsecurity.rest.token.storage.memcached.MemcachedTokenStorageService
import grails.plugins.Plugin
import grails.spring.BeanBuilder

import static grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor.ref

class SpringSecurityRestMemcachedGrailsPlugin extends Plugin {

    // the version or versions of Grails the plugin is designed for
    String grailsVersion = '7.0.0 > *'
    List loadAfter = ['springSecurityRest']
    List pluginExcludes = [
            'grails-app/views/**'
    ]

    String title = 'Spring Security REST Plugin - Memcached support'
    String author = 'Apache Grails Team'
    String authorEmail = ''
    String description = 'Implements authentication for REST APIs based on Spring Security. It uses a token-based workflow'

    def profiles = ['web']

    // URL to the plugin's documentation
    String documentation = 'https://grails.apache.org/documentation.html'

    // Extra (optional) plugin metadata
    String license = 'APACHE'
    def organization = [name: 'Apache Grails', url: 'https://grails.apache.org']

    def issueManagement = [system: 'GitHub', url: 'https://github.com/apache/grails-core/issues']
    def scm = [url: 'https://github.com/apache/grails-spring-security-rest']

    private static final String PLUGIN_NAME = 'springSecurityRestMemcached'
    private static final String BEAN_DEFINITIONS_POST_PROCESSOR = 'springSecurityRestMemcachedBeanDefinitionsPostProcessor'

    private boolean defaultSettingsLoaded

    /**
     * Defines no beans. Loads the default settings of the plugin into the security configuration while the plugins
     * run their {@code doWithSpring}, so the {@code doWithSpring} of a plugin loaded after this one, every
     * {@link #beanRegistrar() bean registrar} and the application read them. The application's own settings take
     * precedence over them.
     */
    @Override
    void doWithSpring(BeanBuilder beans) {
        loadDefaultSettings()
    }

    /**
     * Registers the beans ahead of the REST plugin's, so the {@code tokenStorageService} and {@code tokenGenerator} of
     * this plugin are the only definitions of those names.
     */
    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, Environment env ->
            SpringSecurityBeanDefinitionsPostProcessor definitions = buildBeanDefinitions()
            definitions?.registerWith(registry, BEAN_DEFINITIONS_POST_PROCESSOR)
        } as BeanRegistrar
    }

    private void loadDefaultSettings() {
        defaultSettingsLoaded = true
        def conf = SpringSecurityUtils.securityConfig
        if (conf && conf.active && conf.rest.active) {
            SpringSecurityUtils.loadSecondaryConfig 'DefaultRestMemcachedSecurityConfig'
        }
    }

    private SpringSecurityBeanDefinitionsPostProcessor buildBeanDefinitions() {
        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active || !conf.rest.active) {
            return null
        }

        boolean printStatusMessages = (conf.printStatusMessages instanceof Boolean) ? conf.printStatusMessages : true

        if (printStatusMessages) {
            println '\t... with Memcached support'
        }

        if (!defaultSettingsLoaded) {
            // the plugin was applied without its doWithSpring
            loadDefaultSettings()
        }
        conf = SpringSecurityUtils.securityConfig

        Properties systemProperties = System.properties
        systemProperties.put('net.spy.log.LoggerImpl', 'net.spy.memcached.compat.log.SLF4JLogger')
        System.setProperties(systemProperties)

        SpringSecurityUtils.registerFilter 'restLogoutFilter', SecurityFilterPosition.LOGOUT_FILTER.order - 1

        def beans = new SpringSecurityBeanDefinitionsPostProcessor(PLUGIN_NAME, SpringSecurityBeanDefinitionsPostProcessor.EXTENSION_ORDER)

        beans.bean('memcachedClient', MemcachedClientFactoryBean)
                .property('servers', conf.rest.token.storage.memcached.hosts)
                .property('protocol', 'BINARY')
                .property('transcoder', new CustomSerializingTranscoder())
                .property('opTimeout', 1000)
                .property('timeoutExceptionThreshold', 1998)
                .property('hashAlg', DefaultHashAlgorithm.KETAMA_HASH)
                .property('locatorType', 'CONSISTENT')
                .property('failureMode', 'Redistribute')
                .property('useNagleAlgorithm', false)

        beans.bean('tokenStorageService', MemcachedTokenStorageService)
                .property('memcachedClient', ref('memcachedClient'))
                .property('expiration', conf.rest.token.storage.memcached.expiration)

        beans.bean('tokenGenerator', SecureRandomTokenGenerator)

        beans
    }

    void doWithApplicationContext() {
        def conf = SpringSecurityUtils.securityConfig
        if (!conf || !conf.active || !conf.rest.active) {
            return
        }

        applicationContext.getBean(RestAuthenticationProvider).useJwt = false
    }
}
