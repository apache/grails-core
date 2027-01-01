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

import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import spock.lang.Specification

import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.DefaultErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPropertiesStrategy
import grails.plugin.springsecurity.ui.strategy.ErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.MailPluginMailStrategy
import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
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
        given: 'the UI service, defined as the services plugin defines a service'
        start([:], [], false) {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
        }

        when: 'the interceptor, which is given the properties strategy, is created'
        context.getBean('springSecurityUiInterceptor')

        then: 'the service has its strategies'
        SpringSecurityUiService service = context.getBean('springSecurityUiService', SpringSecurityUiService)
        service.uiErrorsStrategy.is(context.getBean('uiErrorsStrategy'))
        service.uiPropertiesStrategy.is(context.getBean('uiPropertiesStrategy'))
        service.uiMailStrategy.is(context.getBean('uiMailStrategy'))

        and: 'the strategies have the beans they need, which do not include the service'
        DefaultErrorsStrategy errorsStrategy = context.getBean('uiErrorsStrategy', DefaultErrorsStrategy)
        errorsStrategy.messageSource.is(context.getBean('messageSource'))
        errorsStrategy.springSecurityUiService == null
        DefaultPropertiesStrategy propertiesStrategy = context.getBean('uiPropertiesStrategy', DefaultPropertiesStrategy)
        propertiesStrategy.grailsApplication.is(context.getBean('grailsApplication'))
        propertiesStrategy.uiErrorsStrategy.is(errorsStrategy)
        propertiesStrategy.springSecurityUiService == null
        context.getBean('uiMailStrategy', MailPluginMailStrategy).uiErrorsStrategy.is(errorsStrategy)
    }

    void 'the error and property strategies work in an application without the UI service'() {
        given:
        start([:], [], false)
        def status = new SimpleTransactionStatus()

        when:
        context.getBean('uiErrorsStrategy', ErrorsStrategy).handleException(
                new IllegalStateException('boom'), null, null, this, 'test', status)

        then:
        status.rollbackOnly

        and: 'no user domain class is configured, so the params name is the property name'
        context.getBean('uiPropertiesStrategy', PropertiesStrategy).paramNameToPropertyName('username', 'user') == 'username'
        context.getBean('uiPropertiesStrategy', PropertiesStrategy).findClassMappings()
    }

    void "the application's own error and property strategies replace the plugin's and are given what they need"() {
        given:
        start([:], [], false) {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
            registerBeanDefinition('uiErrorsStrategy', new GenericBeanDefinition(beanClass: RecordingErrorsStrategy))
            registerBeanDefinition('uiPropertiesStrategy', new GenericBeanDefinition(beanClass: ApplicationPropertiesStrategy))
        }
        SpringSecurityUiService service = context.getBean('springSecurityUiService', SpringSecurityUiService)
        RecordingErrorsStrategy errorsStrategy = context.getBean('uiErrorsStrategy', RecordingErrorsStrategy)
        ApplicationPropertiesStrategy propertiesStrategy = context.getBean('uiPropertiesStrategy', ApplicationPropertiesStrategy)

        expect:
        definedBy('uiErrorsStrategy') == null
        definedBy('uiPropertiesStrategy') == null
        service.uiErrorsStrategy.is(errorsStrategy)
        service.uiPropertiesStrategy.is(propertiesStrategy)

        and: 'the subclass of the default properties strategy is given the beans it needs without wiring'
        propertiesStrategy.uiErrorsStrategy.is(errorsStrategy)
        propertiesStrategy.grailsApplication.is(context.getBean('grailsApplication'))

        when: 'the service sets a property that does not exist'
        service.setProperties([nickname: 'eve'], RegisterCommand, new SimpleTransactionStatus())

        then: "the application's errors strategy handles it"
        errorsStrategy.operations == ['setProperties']
    }

    void 'the service can be its own error and property strategy'() {
        given: 'an application that makes the strategy names aliases of the service, which needs circular references'
        start([:], [], true) {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
            registerAlias('springSecurityUiService', 'uiErrorsStrategy')
            registerAlias('springSecurityUiService', 'uiPropertiesStrategy')
        }
        SpringSecurityUiService service = context.getBean('springSecurityUiService', SpringSecurityUiService)
        def status = new SimpleTransactionStatus()

        expect:
        service.uiErrorsStrategy.is(service)
        service.uiPropertiesStrategy.is(service)
        context.getBean('uiMailStrategy', MailPluginMailStrategy).uiErrorsStrategy.is(service)

        when:
        service.initialize()
        def command = service.setProperties([nickname: 'eve'], RegisterCommand, status)

        then: 'the failure is handled the default way, once'
        command == null
        status.rollbackOnly
        service.paramNameToPropertyName('username', 'user') == 'username'
    }

    void 'an application strategy that is still given the service starts and handles errors without it'() {
        given:
        start([:], [], true) {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
            registerBeanDefinition('uiErrorsStrategy', new GenericBeanDefinition(beanClass: ServiceAwareErrorsStrategy,
                    propertyValues: new MutablePropertyValues(springSecurityUiService: new RuntimeBeanReference('springSecurityUiService'))))
        }
        ServiceAwareErrorsStrategy strategy = context.getBean('uiErrorsStrategy', ServiceAwareErrorsStrategy)
        def status = new SimpleTransactionStatus()

        expect:
        strategy.service.is(context.getBean('springSecurityUiService'))
        strategy.messageSource.is(context.getBean('messageSource'))

        when:
        strategy.handleException(new IllegalStateException('boom'), null, null, this, 'test', status)

        then:
        status.rollbackOnly
    }

    private static GenericBeanDefinition serviceDefinition() {
        new GenericBeanDefinition(beanClass: SpringSecurityUiService, autowireMode: AbstractBeanDefinition.AUTOWIRE_BY_NAME)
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

    /** An application's own errors strategy, which records the operations it is given. */
    static class RecordingErrorsStrategy implements ErrorsStrategy {

        List<String> operations = []

        void handleException(Throwable t, bean, Map properties, source, String operation, TransactionStatus transactionStatus) {
            operations << operation
        }

        void handleValidationErrors(bean, source, String operation, TransactionStatus transactionStatus) {
            operations << operation
        }
    }

    /** An application's own subclass of the default properties strategy, declared without wiring. */
    static class ApplicationPropertiesStrategy extends DefaultPropertiesStrategy {
    }

    /** An application's own subclass of the default errors strategy, which is still given the service and reads it. */
    static class ServiceAwareErrorsStrategy extends DefaultErrorsStrategy {

        SpringSecurityUiService getService() {
            springSecurityUiService
        }
    }
}
