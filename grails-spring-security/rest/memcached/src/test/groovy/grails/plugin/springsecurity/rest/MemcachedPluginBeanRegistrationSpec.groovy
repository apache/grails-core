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

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.rest.token.generation.SecureRandomTokenGenerator
import grails.plugin.springsecurity.rest.token.storage.memcached.CustomSerializingTranscoder
import grails.plugin.springsecurity.rest.token.storage.memcached.MemcachedTokenStorageService
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Registers the beans of the core, REST and Memcached token storage plugins through the plugin lifecycle an
 * application starts with, to see which plugin defines the token storage beans.
 */
class MemcachedPluginBeanRegistrationSpec extends Specification {

    private static final String SECRET = 'a-jwt-secret-that-is-long-enough-for-hs256'

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the token storage beans of the plugin are the only definitions of their names: #description'() {
        when: 'an application that does not allow a bean definition to be replaced starts with the plugins'
        start(config)

        then: 'the Memcached token storage plugin defines the token storage service and the token generator'
        definition('tokenStorageService').beanClass == MemcachedTokenStorageService
        definedBy('tokenStorageService') == 'springSecurityRestMemcached'
        property('tokenStorageService', 'memcachedClient') == 'memcachedClient'
        property('tokenStorageService', 'expiration') == 3600
        definition('memcachedClient').beanClass == MemcachedClientFactoryBean
        definedBy('memcachedClient') == 'springSecurityRestMemcached'
        property('memcachedClient', 'servers') == 'localhost:11211'
        property('memcachedClient', 'protocol') == 'BINARY'
        property('memcachedClient', 'transcoder') instanceof CustomSerializingTranscoder
        property('memcachedClient', 'opTimeout') == 1000
        property('memcachedClient', 'timeoutExceptionThreshold') == 1998
        property('memcachedClient', 'hashAlg') == DefaultHashAlgorithm.KETAMA_HASH
        property('memcachedClient', 'locatorType') == 'CONSISTENT'
        property('memcachedClient', 'failureMode') == 'Redistribute'
        property('memcachedClient', 'useNagleAlgorithm') == false
        System.getProperty('net.spy.log.LoggerImpl') == 'net.spy.memcached.compat.log.SLF4JLogger'
        definition('tokenGenerator').beanClass == SecureRandomTokenGenerator
        definedBy('tokenGenerator') == 'springSecurityRestMemcached'

        and: 'the REST plugin defines its other beans, and the logout filter is registered'
        definedBy('restAuthenticationProvider') == 'springSecurityRest'
        definition('jwtService').beanClass == JwtService
        SpringSecurityUtils.orderedFilters[SecurityFilterPosition.LOGOUT_FILTER.order - 1] == 'restLogoutFilter'
        SpringSecurityUtils.securityConfig.rest.token.storage.useMemcached == true

        where:
        description                   | config
        'signed JWT configured'       | ['rest.token.storage.jwt.secret': SECRET]
        'signed JWT without a secret' | [:]
        'encrypted JWT configured'    | ['rest.token.storage.jwt.useEncryptedJwt': true]
    }

    void 'the token storage beans follow the configuration'() {
        when:
        start(['rest.token.storage.memcached.hosts': 'cache:11211', 'rest.token.storage.memcached.expiration': 60])

        then:
        property('memcachedClient', 'servers') == 'cache:11211'
        property('tokenStorageService', 'expiration') == 60
    }

    void 'a bean a plugin defines in doWithSpring is the one the application gets when the plugin loads #when the token storage plugin'() {
        when: 'an application that does not allow a bean definition to be replaced starts with the plugin'
        start([:], [pluginClass])

        then:
        definition('tokenStorageService').beanClass == ReplacingMemcachedTokenStorageService
        definedBy('tokenStorageService') == null
        definedBy('tokenGenerator') == 'springSecurityRestMemcached'

        where:
        when     | pluginClass
        'before' | BeforeMemcachedReplacingGrailsPlugin
        'after'  | AfterMemcachedReplacingGrailsPlugin
    }

    /**
     * Registers the bean definitions of the core, REST and Memcached token storage plugins, and of the given ones
     * between the last two.
     */
    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = []) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = false
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        List<Class> pluginClasses = [SpringSecurityCoreGrailsPlugin, SpringSecurityRestGrailsPlugin] + extraPlugins + [SpringSecurityRestMemcachedGrailsPlugin]
        def discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [MemcachedPluginBeanRegistrationSpec] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.refresh()
    }

    private BeanDefinition definition(String beanName) {
        context.beanFactory.getBeanDefinition(beanName)
    }

    private String definedBy(String beanName) {
        definition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }

    private Object property(String beanName, String propertyName) {
        Object value = definition(beanName).propertyValues.get(propertyName)
        value instanceof RuntimeBeanReference ? ((RuntimeBeanReference) value).beanName : value
    }

    /** Registers the bean definitions and creates no beans, which need a Memcached server. */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }
    }
}

class BeforeMemcachedReplacingGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRest']
    def loadBefore = ['springSecurityRestMemcached']

    @Override
    Closure doWithSpring() {
        { ->
            tokenStorageService(ReplacingMemcachedTokenStorageService)
        }
    }
}

class AfterMemcachedReplacingGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRestMemcached']

    @Override
    Closure doWithSpring() {
        { ->
            tokenStorageService(ReplacingMemcachedTokenStorageService)
        }
    }
}

class ReplacingMemcachedTokenStorageService extends MemcachedTokenStorageService {
}
