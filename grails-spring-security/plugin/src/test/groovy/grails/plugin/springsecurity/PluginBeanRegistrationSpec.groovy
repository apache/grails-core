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

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.security.access.expression.DenyAllPermissionEvaluator
import org.springframework.security.authentication.DefaultAuthenticationEventPublisher
import org.springframework.security.authentication.TestingAuthenticationProvider
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.security.crypto.password.NoOpPasswordEncoder
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy
import spock.lang.Specification

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.authentication.NullAuthenticationEventPublisher
import grails.plugin.springsecurity.userdetails.GormUserDetailsService
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Starts applications with the core plugin through the plugin lifecycle an application starts with, to see which plugin
 * or application defines each bean of the plugin.
 */
class PluginBeanRegistrationSpec extends Specification {

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the plugin defines each of its beans once'() {
        when: 'an application that does not allow a bean definition to be replaced starts with the plugin'
        start([SpringSecurityCoreGrailsPlugin], false)

        then: 'it starts, so no name was defined twice, and the defaults are the ones of the plugin'
        context.getBean('userDetailsService') instanceof GormUserDetailsService
        context.getBean('permissionEvaluator') instanceof DenyAllPermissionEvaluator
        context.getBean('authenticationEventPublisher') instanceof NullAuthenticationEventPublisher
        definedBy('passwordEncoder') == 'springSecurityCore'
        context.getBean('springSecurityFilterChain').is(context.getBean('springSecurityFilterChainProxy'))
    }

    void 'a bean a plugin defines in doWithSpring is the one the application gets, and its providers are kept'() {
        when: 'a plugin that loads after the core plugin defines some of its beans in doWithSpring, as the REST plugin does'
        start([SpringSecurityCoreGrailsPlugin, ExtendingSecurityGrailsPlugin], false)

        then: 'the application starts without replacing a definition, and has the beans of that plugin'
        context.getBean('userDetailsService') instanceof ExtendingUserDetailsService
        context.getBean('passwordEncoder').is(NoOpPasswordEncoder.instance)
        context.getBean('authenticationEventPublisher') instanceof ExtendingAuthenticationEventPublisher
        context.getBean('sessionAuthenticationStrategy') instanceof NullAuthenticatedSessionStrategy
        definedBy('userDetailsService') == null

        and: 'the plugin read the security configuration of this application, and the provider it registered is used'
        ExtendingSecurityGrailsPlugin.securityConfigType == 'InterceptUrlMap'
        SpringSecurityUtils.providerNames.first() == 'extendingAuthenticationProvider'
        context.getBean('authenticationManager').providers.first().is(context.getBean('extendingAuthenticationProvider'))
    }

    void 'a bean the application defines replaces the one of the plugin, as one in resources.groovy does'() {
        when: 'the application defines userDetailsService in doWithSpring, which registers where resources.groovy does'
        start([SpringSecurityCoreGrailsPlugin], true, OverridingApplication)

        then:
        context.getBean('userDetailsService') instanceof ExtendingUserDetailsService
        definedBy('userDetailsService') == null
    }

    void 'the classes configured for the security event listener and the authentication event publisher are used each for its own bean'() {
        when:
        start([SpringSecurityCoreGrailsPlugin], false, SecurityApplication, [
                'grails.plugin.springsecurity.useSecurityEventListener'             : true,
                'grails.plugin.springsecurity.securityEventListenerBeanClass'       : CustomSecurityEventListener.name,
                'grails.plugin.springsecurity.authenticationEventPublisherBeanClass': CustomAuthenticationEventPublisher.name])

        then:
        context.getBean('securityEventListener') instanceof CustomSecurityEventListener
        context.getBean('authenticationEventPublisher') instanceof CustomAuthenticationEventPublisher
    }

    private void start(List<Class> pluginClasses, boolean allowBeanDefinitionOverriding,
                       Class<? extends GrailsAutoConfiguration> applicationClass = SecurityApplication,
                       Map<String, Object> extraConfig = [:]) {
        context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = allowBeanDefinitionOverriding
        context.environment.propertySources.addFirst(new MapPropertySource('security', [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false,
                'grails.plugin.springsecurity.interceptUrlMap'   : [[pattern: '/**', access: ['permitAll']]]
        ] + extraConfig))
        def discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [applicationClass] as Class<?>[])
        context.register(applicationClass)
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.refresh()
    }

    private String definedBy(String beanName) {
        context.beanFactory.getBeanDefinition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }
}

class SecurityApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

class OverridingApplication extends SecurityApplication {

    @Override
    Closure doWithSpring() {
        { ->
            userDetailsService(ExtendingUserDetailsService)
        }
    }
}

class ExtendingSecurityGrailsPlugin extends Plugin {

    static String securityConfigType

    def version = '1.0'
    def loadAfter = ['springSecurityCore']

    @Override
    Closure doWithSpring() {
        { ->
            securityConfigType = SpringSecurityUtils.securityConfig.securityConfigType
            SpringSecurityUtils.registerProvider 'extendingAuthenticationProvider'

            extendingAuthenticationProvider(TestingAuthenticationProvider)
            userDetailsService(ExtendingUserDetailsService)
            passwordEncoder(NoOpPasswordEncoder) { bean ->
                bean.factoryMethod = 'getInstance'
            }
            authenticationEventPublisher(ExtendingAuthenticationEventPublisher)
            sessionAuthenticationStrategy(NullAuthenticatedSessionStrategy)
        }
    }
}

class ExtendingUserDetailsService implements UserDetailsService {

    @Override
    UserDetails loadUserByUsername(String username) {
        throw new UsernameNotFoundException(username)
    }
}

class ExtendingAuthenticationEventPublisher extends NullAuthenticationEventPublisher {
}

class CustomSecurityEventListener extends SecurityEventListener {
}

class CustomAuthenticationEventPublisher extends DefaultAuthenticationEventPublisher {
}
