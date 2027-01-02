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
package grails.plugin.springsecurity.acl

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.security.access.intercept.RunAsManagerImpl
import org.springframework.security.acls.AclPermissionEvaluator
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.password.DelegatingPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Registers the beans of the core and ACL plugins through the plugin lifecycle an application starts with.
 */
class AclPluginBeanRegistrationSpec extends Specification {

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the beans the ACL plugin provides in place of core ones are the only definitions of their names'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins'
        start(useRunAs: true, 'runAs.key': 'run-as-key')

        then: 'the ACL plugin defines the permission evaluator and the run-as manager, the core plugin the password encoder, and nothing failed'
        definition('permissionEvaluator').beanClass == AclPermissionEvaluator
        definedBy('permissionEvaluator') == 'springSecurityAcl'
        definedBy('passwordEncoder') == 'springSecurityCore'
        context.getBean('passwordEncoder').matches('secret', context.getBean('passwordEncoder').encode('secret'))
        definition('runAsManager').beanClass == RunAsManagerImpl
        definedBy('runAsManager') == 'springSecurityAcl'

        and: 'the core plugin defined its other beans, and the ACL plugin registered its provider'
        definedBy('userDetailsService') == 'springSecurityCore'
        definedBy('methodSecurityInterceptor') == 'springSecurityAcl'
        SpringSecurityUtils.providerNames.first() == 'runAsAuthenticationProvider'
    }

    void 'an application that encodes passwords with argon2 gets the password encoder of the core plugin'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins and the argon2 algorithm'
        start('password.algorithm': 'argon2')

        then: 'the core plugin defines the password encoder, which is created to encode with its argon2 encoder'
        definedBy('passwordEncoder') == 'springSecurityCore'
        context.getBean('passwordEncoder', PasswordEncoder) instanceof DelegatingPasswordEncoder
        context.getBean('passwordEncoders', Map)['argon2'] instanceof Argon2PasswordEncoder
    }

    void 'without run-as the core plugin keeps its run-as manager'() {
        when:
        start(useRunAs: false)

        then:
        definedBy('runAsManager') == 'springSecurityCore'
        !context.containsBeanDefinition('runAsAuthenticationProvider')
        definedBy('permissionEvaluator') == 'springSecurityAcl'
    }

    private void start(Map<String, Object> securityConfig) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = false
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        def discovery = new DefaultPluginDiscovery([SpringSecurityCoreGrailsPlugin, SpringSecurityAclGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [AclPluginBeanRegistrationSpec] as Class<?>[])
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
