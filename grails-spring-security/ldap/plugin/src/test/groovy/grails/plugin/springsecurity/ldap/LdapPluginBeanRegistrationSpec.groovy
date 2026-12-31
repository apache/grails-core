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
package grails.plugin.springsecurity.ldap

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.security.ldap.authentication.LdapAuthenticationProvider
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ldap.userdetails.GrailsLdapUserDetailsManager
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Registers the beans of the core and LDAP plugins through the plugin lifecycle an application starts with.
 */
class LdapPluginBeanRegistrationSpec extends Specification {

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'with LDAP remember-me the user details service of the LDAP plugin is the only definition of its name'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins'
        start('ldap.useRememberMe': true, 'rememberMe.persistent': true)

        then:
        definition('userDetailsService').beanClass == GrailsLdapUserDetailsManager
        definedBy('userDetailsService') == 'springSecurityLdap'
        definedBy('ldapUsernameMapper') == 'springSecurityLdap'

        and: 'the LDAP plugin registered its provider ahead of those of the core plugin'
        definition('ldapAuthProvider').beanClass == LdapAuthenticationProvider
        SpringSecurityUtils.providerNames.first() == 'ldapAuthProvider'
        definedBy('passwordEncoder') == 'springSecurityCore'
    }

    void 'without LDAP remember-me the core plugin keeps its user details service'() {
        when:
        start([:])

        then:
        definedBy('userDetailsService') == 'springSecurityCore'
        definedBy('ldapAuthProvider') == 'springSecurityLdap'
        !context.containsBeanDefinition('ldapUsernameMapper')
    }

    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = []) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = false
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        def discovery = new DefaultPluginDiscovery(([SpringSecurityCoreGrailsPlugin, SpringSecurityLdapGrailsPlugin] + extraPlugins) as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [LdapPluginBeanRegistrationSpec] as Class<?>[])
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
