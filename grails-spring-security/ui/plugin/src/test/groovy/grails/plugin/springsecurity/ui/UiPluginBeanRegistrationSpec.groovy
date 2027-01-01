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

import org.springframework.beans.BeansException
import org.springframework.beans.MutablePropertyValues
import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionOverrideException
import org.springframework.beans.factory.support.GenericBeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment as SpringEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.core.type.AnnotationMetadata
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.util.ClassUtils
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.compiler.beans.GrailsBeans
import grails.plugin.springsecurity.ReflectionUtils
import grails.plugin.springsecurity.SpringSecurityBeanDefinitionsPostProcessor
import grails.plugin.springsecurity.SpringSecurityCoreGrailsPlugin
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.DefaultAclStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPersistentLoginStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultPropertiesStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultQueryStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultRegistrationCodeStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultRequestmapStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultRoleStrategy
import grails.plugin.springsecurity.ui.strategy.DefaultUserStrategy
import grails.plugin.springsecurity.ui.strategy.ErrorsStrategy
import grails.plugin.springsecurity.ui.strategy.MailPluginMailStrategy
import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
import grails.plugins.Plugin
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.spring.RuntimeSpringConfigUtilities

/**
 * Registers the beans of the core and UI plugins through the plugin lifecycle an application starts with, and reads
 * the auto-configuration the UI plugin's {@code beans} block compiles to as Spring Boot reads it, after the
 * application's own configuration classes.
 */
class UiPluginBeanRegistrationSpec extends Specification {

    static final String UI_AUTO_CONFIGURATION = 'grails.plugin.springsecurity.ui.SpringSecurityUiAutoConfiguration'

    static final Map<String, Class> UI_BEANS = [
            uiAclStrategy              : DefaultAclStrategy,
            uiErrorsStrategy           : DefaultErrorsStrategy,
            uiMailStrategy             : MailPluginMailStrategy,
            uiPersistentLoginStrategy  : DefaultPersistentLoginStrategy,
            uiPropertiesStrategy       : DefaultPropertiesStrategy,
            uiQueryStrategy            : DefaultQueryStrategy,
            uiRegistrationCodeStrategy : DefaultRegistrationCodeStrategy,
            uiRequestmapStrategy       : DefaultRequestmapStrategy,
            uiRoleStrategy             : DefaultRoleStrategy,
            uiUserStrategy             : DefaultUserStrategy,
            springSecurityUiInterceptor: SpringSecurityUiInterceptor]

    @TempDir
    File tempDir

    AnnotationConfigApplicationContext context
    AnnotationConfigApplicationContext parent

    void cleanup() {
        context?.close()
        parent?.close()
        Holders.clear()
        Environment.setInitializing(false)
        SpringSecurityUtils.resetSecurityConfig()
        ReflectionUtils.application = null
        SpringSecurityUtils.application = null
    }

    void 'the UI plugin defines its beans once, next to those of the core plugin'() {
        when: 'an application that does not allow a bean definition to be replaced starts with both plugins'
        start()

        then: 'the beans block declares each bean, with the class the plugin registered it with'
        UI_BEANS.every { String name, Class type -> declaredBy(name) == UI_AUTO_CONFIGURATION && context.getType(name) == type }

        and:
        definedBy('userDetailsService') == 'springSecurityCore'

        and: 'the UI defaults were loaded into the security configuration'
        SpringSecurityUtils.securityConfig.ui
    }

    void 'the UI service and the strategies it is given start in an application that allows no circular references'() {
        given: 'the UI service, defined as the services plugin defines a service'
        start(circular: false) {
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
        context.getBean('springSecurityUiInterceptor', SpringSecurityUiInterceptor).uiPropertiesStrategy.is(propertiesStrategy)
    }

    void 'the strategies that call the service are given the springSecurityUiService bean'() {
        given:
        start {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
        }
        def service = context.getBean('springSecurityUiService')

        expect:
        ['uiAclStrategy', 'uiPersistentLoginStrategy', 'uiQueryStrategy', 'uiRegistrationCodeStrategy', 'uiRequestmapStrategy',
         'uiRoleStrategy', 'uiUserStrategy'].every { context.getBean(it).springSecurityUiService.is(service) }
    }

    void "the mail strategy is given the mail plugin's mailService by name, where there is one"() {
        when:
        start {
            if (withMailService) {
                registerBeanDefinition('mailService', new GenericBeanDefinition(beanClass: RecordingMailService))
            }
        }
        MailPluginMailStrategy strategy = context.getBean('uiMailStrategy', MailPluginMailStrategy)

        then:
        withMailService ? strategy.mailService.is(context.getBean('mailService')) : strategy.mailService == null
        strategy.uiErrorsStrategy.is(context.getBean('uiErrorsStrategy'))

        where:
        withMailService << [true, false]
    }

    void 'the error and property strategies work in an application without the UI service'() {
        given:
        start(circular: false)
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
        start {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
            registerBeanDefinition('uiErrorsStrategy', new GenericBeanDefinition(beanClass: RecordingErrorsStrategy))
            registerBeanDefinition('uiPropertiesStrategy', new GenericBeanDefinition(beanClass: ApplicationPropertiesStrategy))
        }
        SpringSecurityUiService service = context.getBean('springSecurityUiService', SpringSecurityUiService)
        RecordingErrorsStrategy errorsStrategy = context.getBean('uiErrorsStrategy', RecordingErrorsStrategy)
        ApplicationPropertiesStrategy propertiesStrategy = context.getBean('uiPropertiesStrategy', ApplicationPropertiesStrategy)

        expect:
        declaredBy('uiErrorsStrategy') == null
        declaredBy('uiPropertiesStrategy') == null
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
        start(circular: true) {
            registerBeanDefinition('springSecurityUiService', serviceDefinition())
            registerAlias('springSecurityUiService', 'uiErrorsStrategy')
            registerAlias('springSecurityUiService', 'uiPropertiesStrategy')
        }
        SpringSecurityUiService service = context.getBean('springSecurityUiService', SpringSecurityUiService)
        def status = new SimpleTransactionStatus()

        expect: 'the plugin defines neither name, which the aliases have'
        !context.beanFactory.containsBeanDefinition('uiErrorsStrategy')
        !context.beanFactory.containsBeanDefinition('uiPropertiesStrategy')

        and:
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
        start(circular: true) {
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

    @Unroll
    void "an application's uiErrorsStrategy registered #route is the one the application gets, with bean definition overriding #overridingState"() {
        when:
        Throwable failure = null
        try {
            start(application: application, plugins: plugins, overriding: overriding,
                    resourcesGroovy: resourcesGroovy ? "beans = { uiErrorsStrategy(${RecordingErrorsStrategy.canonicalName}) }" : null)
        }
        catch (BeansException e) {
            failure = e
        }


        then:
        starts ? failure == null : rootCause(failure) instanceof BeanDefinitionOverrideException
        !starts || context.getType('uiErrorsStrategy') == RecordingErrorsStrategy

        where:
        route                                       | application               | plugins                         | resourcesGroovy | overriding || starts
        'by an @Bean method'                        | BeanMethodUiApplication   | []                              | false           | false      || true
        'by an @Bean method'                        | BeanMethodUiApplication   | []                              | false           | true       || true
        "in the application's beans block"          | BeansBlockUiApplication   | []                              | false           | false      || true
        "in the application's beans block"          | BeansBlockUiApplication   | []                              | false           | true       || true
        'in resources.groovy'                       | UiTestApplication         | []                              | true            | false      || false
        'in resources.groovy'                       | UiTestApplication         | []                              | true            | true       || true
        "in the application's doWithSpring"         | DoWithSpringUiApplication | []                              | false           | false      || false
        "in the application's doWithSpring"         | DoWithSpringUiApplication | []                              | false           | true       || true
        "by the application's beanRegistrar()"      | RegistrarUiApplication    | []                              | false           | false      || false
        "by the application's beanRegistrar()"      | RegistrarUiApplication    | []                              | false           | true       || true
        "in another plugin's doWithSpring"          | UiTestApplication         | [DoWithSpringUiStrategyGrailsPlugin]  | false           | false      || true
        "in another plugin's doWithSpring"          | UiTestApplication         | [DoWithSpringUiStrategyGrailsPlugin]  | false           | true       || true
        "by another plugin's beanRegistrar()"       | UiTestApplication         | [RegistrarUiStrategyGrailsPlugin]     | false           | false      || true
        "by another plugin's beanRegistrar()"       | UiTestApplication         | [RegistrarUiStrategyGrailsPlugin]     | false           | true       || true

        overridingState = overriding ? 'allowed' : 'disabled'
    }

    void "every bean of the plugin gives way to a bean of the application's beans block, with bean definition overriding disabled"() {
        when:
        start(application: AllBeansBlockUiApplication, overriding: false)

        then:
        UI_BEANS.keySet().every { context.getType(it) == ApplicationUiBean }
        UI_BEANS.keySet().every { declaredBy(it) == AllBeansBlockUiApplication.name }
    }

    @Unroll
    void 'the plugin registers none of its beans when #reason, and the application starts'() {
        when:
        start(config: config)

        then:
        UI_BEANS.keySet().every { !context.containsBeanDefinition(it) }

        and:
        conditionMessages().any { it.contains(because) }

        where:
        reason                                 | config                                                     || because
        'grails.plugin.excludes leaves it out' | ['grails.plugin.excludes': 'springSecurityUi']            || "@ConditionalOnGrailsPlugin 'springSecurityUi' no plugin of that name is loaded"
        'Spring Security is not active'        | ['grails.plugin.springsecurity.active': false]              || 'Spring Security is not active'
    }

    void "the string 'false', which leaves Spring Security active, leaves the UI plugin's beans registered too"() {
        when: 'a system property gives the setting as a string'
        start(config: ['grails.plugin.springsecurity.active': 'false'])

        then: 'the core plugin is active, as Groovy truth makes it'
        definedBy('userDetailsService') == 'springSecurityCore'

        and:
        UI_BEANS.keySet().every { declaredBy(it) == UI_AUTO_CONFIGURATION }
    }

    void 'a bean of the same name in a parent context does not keep the plugin from registering its own'() {
        given:
        parent = new AnnotationConfigApplicationContext()
        parent.registerBean('uiErrorsStrategy', RecordingErrorsStrategy)
        parent.refresh()

        when:
        start(parent: parent)

        then:
        declaredBy('uiErrorsStrategy') == UI_AUTO_CONFIGURATION
        context.getBean('uiErrorsStrategy') instanceof DefaultErrorsStrategy
    }

    private static GenericBeanDefinition serviceDefinition() {
        new GenericBeanDefinition(beanClass: SpringSecurityUiService, autowireMode: AbstractBeanDefinition.AUTOWIRE_BY_NAME)
    }

    private void start(@DelegatesTo(AnnotationConfigApplicationContext) Closure<?> beforeRefresh) {
        start([:], beforeRefresh)
    }

    /**
     * Starts an application with the core and UI plugins the way a Grails application starts, reading the UI plugin's
     * auto-configuration after the application's configuration class. Creates no singletons beyond those the
     * post-processors need: many beans of the plugins need GORM.
     */
    private void start(Map options = [:], @DelegatesTo(AnnotationConfigApplicationContext) Closure<?> beforeRefresh = null) {
        context = new DefinitionsOnlyApplicationContext()
        context.allowBeanDefinitionOverriding = options.get('overriding') ?: false
        context.allowCircularReferences = options.containsKey('circular') ? options.get('circular') : true
        if (options.get('parent')) {
            context.parent = (AnnotationConfigApplicationContext) options.get('parent')
        }
        Map<String, Object> properties = [
                'grails.plugin.springsecurity.securityConfigType': 'InterceptUrlMap',
                'grails.plugin.springsecurity.printStatusMessages': false]
        properties.putAll((Map<String, Object>) (options.get('config') ?: [:]))
        context.environment.propertySources.addFirst(new MapPropertySource('security', properties))
        if (options.get('resourcesGroovy')) {
            File resources = new File(tempDir, 'resources.groovy')
            resources.text = options.get('resourcesGroovy')
            context.resourceLoader = new DefaultResourceLoader() {
                @Override
                Resource getResource(String location) {
                    location == RuntimeSpringConfigUtilities.SPRING_RESOURCES_GROOVY ? new FileSystemResource(resources) : super.getResource(location)
                }
            }
        }
        Class application = (Class) (options.get('application') ?: UiTestApplication)
        def discovery = new DefaultPluginDiscovery(([SpringSecurityCoreGrailsPlugin, SpringSecurityUiGrailsPlugin] + (options.get('plugins') ?: [])) as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [application] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context.register(application)
        if (beforeRefresh != null) {
            context.with(beforeRefresh)
        }
        try {
            context.refresh()
        }
        catch (BeansException e) {
            Holders.clear()
            Environment.setInitializing(false)
            throw e
        }
    }

    private definition(String beanName) {
        context.beanFactory.getBeanDefinition(beanName)
    }

    private String definedBy(String beanName) {
        definition(beanName).getAttribute(SpringSecurityBeanDefinitionsPostProcessor.DEFINED_BY_ATTRIBUTE)
    }

    /** The configuration class whose {@code @Bean} method declares the bean, or {@code null} for another definition. */
    private String declaredBy(String beanName) {
        def definition = context.beanFactory.getBeanDefinition(beanName)
        definition instanceof AnnotatedBeanDefinition ? definition.factoryMethodMetadata?.declaringClassName : null
    }

    private List<String> conditionMessages() {
        ConditionEvaluationReport.get(context.beanFactory).conditionAndOutcomesBySource[UI_AUTO_CONFIGURATION]
                .collect { it.outcome.message }
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause?.cause != null && !cause.cause.is(cause)) {
            cause = cause.cause
        }
        cause
    }

    /**
     * Registers the bean definitions and creates no beans, many of which need GORM or services the plugins have, and
     * publishes no refresh event, on which the plugins would create them.
     */
    static class DefinitionsOnlyApplicationContext extends AnnotationConfigApplicationContext {

        @Override
        protected void finishBeanFactoryInitialization(ConfigurableListableBeanFactory beanFactory) {
            beanFactory.freezeConfiguration()
        }

        @Override
        protected void finishRefresh() {
            initLifecycleProcessor()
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

    /** Stands in for the mail plugin's service. */
    static class RecordingMailService {
    }
}

/** A bean an application registers under the name of a bean of the UI plugin. */
class ApplicationUiBean {
}

/**
 * Reads the UI plugin's auto-configuration as Spring Boot reads it: deferred, after the application's own classes. It
 * is named rather than referenced, so the same features run against a build of the plugin that has none.
 */
class UiAutoConfigurations implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        ClassUtils.isPresent(UiPluginBeanRegistrationSpec.UI_AUTO_CONFIGURATION, UiAutoConfigurations.classLoader) ?
                [UiPluginBeanRegistrationSpec.UI_AUTO_CONFIGURATION] as String[] : new String[0]
    }
}

@Import(UiAutoConfigurations)
class UiTestApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        []
    }
}

class BeanMethodUiApplication extends UiTestApplication {

    @Bean
    UiPluginBeanRegistrationSpec.RecordingErrorsStrategy uiErrorsStrategy() {
        new UiPluginBeanRegistrationSpec.RecordingErrorsStrategy()
    }
}

@GrailsBeans
class BeansBlockUiApplication extends UiTestApplication {

    def beans = {
        bean('uiErrorsStrategy', UiPluginBeanRegistrationSpec.RecordingErrorsStrategy)
    }
}

@GrailsBeans
class AllBeansBlockUiApplication extends UiTestApplication {

    def beans = {
        bean('uiAclStrategy', ApplicationUiBean)
        bean('uiErrorsStrategy', ApplicationUiBean)
        bean('uiMailStrategy', ApplicationUiBean)
        bean('uiPersistentLoginStrategy', ApplicationUiBean)
        bean('uiPropertiesStrategy', ApplicationUiBean)
        bean('uiQueryStrategy', ApplicationUiBean)
        bean('uiRegistrationCodeStrategy', ApplicationUiBean)
        bean('uiRequestmapStrategy', ApplicationUiBean)
        bean('uiRoleStrategy', ApplicationUiBean)
        bean('uiUserStrategy', ApplicationUiBean)
        bean('springSecurityUiInterceptor', ApplicationUiBean)
    }
}

class DoWithSpringUiApplication extends UiTestApplication {

    @Override
    Closure doWithSpring() {
        { ->
            uiErrorsStrategy(UiPluginBeanRegistrationSpec.RecordingErrorsStrategy)
        }
    }
}

class RegistrarUiApplication extends UiTestApplication {

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, SpringEnvironment environment ->
            registry.registerBean('uiErrorsStrategy', UiPluginBeanRegistrationSpec.RecordingErrorsStrategy)
        } as BeanRegistrar
    }
}

/** A plugin that loads after the UI plugin and defines its own uiErrorsStrategy in doWithSpring. */
class DoWithSpringUiStrategyGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityUi']

    @Override
    Closure doWithSpring() {
        { ->
            uiErrorsStrategy(UiPluginBeanRegistrationSpec.RecordingErrorsStrategy)
        }
    }
}

/** A plugin that loads after the UI plugin and registers its own uiErrorsStrategy from its bean registrar. */
class RegistrarUiStrategyGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadAfter = ['springSecurityUi']

    @Override
    BeanRegistrar beanRegistrar() {
        { BeanRegistry registry, SpringEnvironment environment ->
            registry.registerBean('uiErrorsStrategy', UiPluginBeanRegistrationSpec.RecordingErrorsStrategy)
        } as BeanRegistrar
    }
}
