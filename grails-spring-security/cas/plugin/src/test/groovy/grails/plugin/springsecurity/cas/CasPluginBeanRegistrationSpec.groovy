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
package grails.plugin.springsecurity.cas

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.security.cas.web.CasAuthenticationEntryPoint
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy
import org.springframework.security.web.authentication.session.SessionFixationProtectionStrategy
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SecurityFilterPosition
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Registers the beans of the core and CAS plugins through the plugin lifecycle an application starts with.
 */
class CasPluginBeanRegistrationSpec extends Specification {

    private static final Map<String, Object> CAS = [
            'cas.serverUrlPrefix': 'https://cas.example.com/cas',
            'cas.loginUri'       : '/login',
            'cas.serviceUrl'     : 'https://app.example.com/login/cas']

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the beans the CAS plugin provides in place of core ones are the only definitions of their names'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins and single signout'
        start(CAS + ['cas.useSingleSignout': true])

        then: 'the CAS plugin defines the entry point and the session authentication strategy'
        definition('authenticationEntryPoint').beanClass == CasAuthenticationEntryPoint
        definedBy('authenticationEntryPoint') == 'springSecurityCas'
        definition('sessionAuthenticationStrategy').beanClass == NullAuthenticatedSessionStrategy
        definedBy('sessionAuthenticationStrategy') == 'springSecurityCas'
        !SpringSecurityUtils.securityConfig.useSessionFixationPrevention

        and: 'the CAS plugin registered its provider and filter'
        SpringSecurityUtils.providerNames.first() == 'casAuthenticationProvider'
        SpringSecurityUtils.orderedFilters[SecurityFilterPosition.CAS_FILTER.order] == 'casAuthenticationFilter'
        definedBy('singleSignOutFilterRegistrationBean') == 'springSecurityCas'
    }

    void 'without single signout the core plugin keeps its session authentication strategy'() {
        when:
        start(CAS)

        then:
        definition('sessionAuthenticationStrategy').beanClass == SessionFixationProtectionStrategy
        definedBy('sessionAuthenticationStrategy') == 'springSecurityCore'
        definedBy('authenticationEntryPoint') == 'springSecurityCas'
    }

    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = []) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = false
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        def discovery = new DefaultPluginDiscovery(([SpringSecurityCoreGrailsPlugin, SpringSecurityCasGrailsPlugin] + extraPlugins) as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [CasPluginBeanRegistrationSpec] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.refresh()
    }

    private definition(String beanName) {
        context.beanFactory.getBeanDefinition(beanName)
    }

    private String definedBy(String beanName) {
        definition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }

    /** Registers the bean definitions and creates no beans, many of which need GORM or services the plugins have. */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }
    }
}
