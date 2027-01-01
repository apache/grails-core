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

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import spock.lang.Specification

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.rest.token.generation.SecureRandomTokenGenerator
import grails.plugin.springsecurity.rest.token.storage.GormTokenStorageService
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Starts applications with the core, REST and GORM token storage plugins through the plugin lifecycle an application
 * starts with, to see which plugin or application defines the token storage beans.
 */
class GormPluginBeanRegistrationSpec extends Specification {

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

        then: 'the GORM token storage plugin defines the token storage service and the token generator'
        definition('tokenStorageService').beanClass == GormTokenStorageService
        definedBy('tokenStorageService') == 'springSecurityRestGorm'
        reference('tokenStorageService', 'userDetailsService') == 'userDetailsService'
        definition('tokenGenerator').beanClass == SecureRandomTokenGenerator
        definedBy('tokenGenerator') == 'springSecurityRestGorm'

        and: 'the REST plugin defines its other beans, and the logout filter is registered'
        definedBy('restAuthenticationProvider') == 'springSecurityRest'
        definition('jwtService').beanClass == JwtService
        SpringSecurityUtils.orderedFilters[SecurityFilterPosition.LOGOUT_FILTER.order - 1] == 'restLogoutFilter'
        SpringSecurityUtils.securityConfig.rest.token.storage.useGorm == true

        where:
        description                     | config
        'signed JWT configured'         | ['rest.token.storage.jwt.secret': SECRET]
        'signed JWT without a secret'   | [:]
        'encrypted JWT configured'      | ['rest.token.storage.jwt.useEncryptedJwt': true]
    }

    void 'the application starts, and the REST provider does not read the tokens as JWTs'() {
        when:
        start([:], [], false, GormTokenStorageApplication)

        then:
        context.getBean('tokenStorageService') instanceof GormTokenStorageService
        context.getBean('tokenGenerator') instanceof SecureRandomTokenGenerator
        !context.getBean(RestAuthenticationProvider).useJwt
    }

    void 'a bean a plugin defines in doWithSpring is the one the application gets when the plugin loads #when the token storage plugin'() {
        when: 'an application that does not allow a bean definition to be replaced starts with the plugin'
        start([:], [pluginClass])

        then:
        definition('tokenStorageService').beanClass == ReplacingGormTokenStorageService
        definedBy('tokenStorageService') == null
        definedBy('tokenGenerator') == 'springSecurityRestGorm'

        where:
        when     | pluginClass
        'before' | BeforeGormReplacingGrailsPlugin
        'after'  | AfterGormReplacingGrailsPlugin
    }

    void 'a bean the application defines replaces the one of the plugin, as one in resources.groovy does'() {
        when:
        start([:], [], true, ReplacingGormTokenStorageApplication)

        then:
        context.getBean('tokenStorageService') instanceof ReplacingGormTokenStorageService
        definedBy('tokenStorageService') == null
    }

    /**
     * Starts an application with the core, REST and GORM token storage plugins, and the given ones between the last
     * two. Without an application class only the bean definitions are registered; with one the application starts and
     * creates its beans.
     */
    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = [], boolean allowBeanDefinitionOverriding = false,
                       Class<? extends GrailsAutoConfiguration> applicationClass = null) {
        context = applicationClass ? new AnnotationConfigApplicationContext() : new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false,
                'grails.plugin.springsecurity.interceptUrlMap'   : [[pattern: '/**', access: ['permitAll']]]]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        List<Class> pluginClasses = [SpringSecurityCoreGrailsPlugin, SpringSecurityRestGrailsPlugin] + extraPlugins + [SpringSecurityRestGormGrailsPlugin]
        def discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass ?: GormPluginBeanRegistrationSpec] as Class<?>[])
        if (applicationClass) {
            context.register(applicationClass)
        }
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.refresh()
    }

    private BeanDefinition definition(String beanName) {
        context.beanFactory.getBeanDefinition(beanName)
    }

    private String definedBy(String beanName) {
        definition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }

    private String reference(String beanName, String propertyName) {
        ((RuntimeBeanReference) definition(beanName).propertyValues.get(propertyName)).beanName
    }

    /** Registers the bean definitions and creates no beans. */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }
    }
}

class GormTokenStorageApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

class ReplacingGormTokenStorageApplication extends GormTokenStorageApplication {

    @Override
    Closure doWithSpring() {
        { ->
            tokenStorageService(ReplacingGormTokenStorageService)
        }
    }
}

class BeforeGormReplacingGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRest']
    def loadBefore = ['springSecurityRestGorm']

    @Override
    Closure doWithSpring() {
        { ->
            tokenStorageService(ReplacingGormTokenStorageService)
        }
    }
}

class AfterGormReplacingGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityRestGorm']

    @Override
    Closure doWithSpring() {
        { ->
            tokenStorageService(ReplacingGormTokenStorageService)
        }
    }
}

class ReplacingGormTokenStorageService extends GormTokenStorageService {
}
