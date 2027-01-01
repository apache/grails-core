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
package grails.plugin.springsecurity.ui

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.GenericBeanDefinition
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.DefaultErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPropertiesStrategy
import grails.plugin.springsecurity.ui.strategy.MailPluginMailStrategy
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery

/**
 * Registers the beans of the core and UI plugins through the plugin lifecycle an application starts with.
 */
class UiPluginBeanRegistrationSpec extends Specification {

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the UI plugin defines its beans once, next to those of the core plugin'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins'
        start([:])

        then:
        definedBy('uiPropertiesStrategy') == 'springSecurityUi'
        definedBy('springSecurityUiInterceptor') == 'springSecurityUi'
        definition('uiMailStrategy').beanClass == MailPluginMailStrategy
        definition('uiMailStrategy').autowireMode == AbstractBeanDefinition.AUTOWIRE_BY_NAME
        definedBy('userDetailsService') == 'springSecurityCore'

        and: 'the UI defaults were loaded into the security configuration'
        SpringSecurityUtils.securityConfig.ui
    }

    void 'the UI service and the strategies it is given start in an application that allows no circular references'() {
        given: 'the UI service, defined as the services plugin defines a service, whose strategies call back into it'
        start([:], [], false) {
            registerBeanDefinition('springSecurityUiService', new GenericBeanDefinition(
                    beanClass: SpringSecurityUiService, autowireMode: AbstractBeanDefinition.AUTOWIRE_BY_NAME))
        }

        when: 'the interceptor, which is given the properties strategy, is created'
        context.getBean('springSecurityUiInterceptor')

        then: 'the service has its strategies'
        SpringSecurityUiService service = context.getBean('springSecurityUiService', SpringSecurityUiService)
        service.uiErrorsStrategy.is(context.getBean('uiErrorsStrategy'))
        service.uiPropertiesStrategy.is(context.getBean('uiPropertiesStrategy'))
        service.uiMailStrategy.is(context.getBean('uiMailStrategy'))

        and: 'the strategies have the service'
        context.getBean('uiErrorsStrategy', DefaultErrorsStrategy).springSecurityUiService.is(service)
        context.getBean('uiPropertiesStrategy', DefaultPropertiesStrategy).springSecurityUiService.is(service)
        context.getBean('uiMailStrategy', MailPluginMailStrategy).uiErrorsStrategy.is(context.getBean('uiErrorsStrategy'))
    }

    void 'a strategy keeps the service it is given'() {
        given:
        def service = new SpringSecurityUiService()

        expect:
        new DefaultErrorsStrategy(springSecurityUiService: service).springSecurityUiService.is(service)
        new DefaultPropertiesStrategy(springSecurityUiService: service).springSecurityUiService.is(service)

        and: 'one built outside the application context has none until it is given one'
        new DefaultErrorsStrategy().springSecurityUiService == null
    }

    private void start(Map<String, Object> securityConfig, List<Class> extraPlugins = [], boolean allowCircularReferences = true,
                       @DelegatesTo(AnnotationConfigApplicationContext) Closure<?> beforeRefresh = null) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = false
        context.allowCircularReferences = allowCircularReferences
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        securityConfig.each { String key, Object value -> properties['grails.plugin.springsecurity.' + key] = value }
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        def discovery = new DefaultPluginDiscovery(([SpringSecurityCoreGrailsPlugin, SpringSecurityUiGrailsPlugin] + extraPlugins) as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [UiPluginBeanRegistrationSpec] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        if (beforeRefresh != null) {
            context.with(beforeRefresh)
        }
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
