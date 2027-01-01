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
package grails.rest.web

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.BeanRegistry
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.env.Environment
import org.springframework.core.type.AnnotationMetadata
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.web.servlet.i18n.SessionLocaleResolver
import spock.lang.Shared
import spock.lang.Specification
import spock.util.EmbeddedSpecRunner
import spock.util.environment.RestoreSystemProperties

import grails.artefact.Artefact
import grails.artefact.Interceptor
import grails.config.Settings
import grails.persistence.Entity
import grails.rest.web.routes.scanned.ScannedRouteUrlMappingsHolder
import grails.testing.gorm.DataTest
import grails.testing.services.ServiceUnitTest
import grails.testing.web.UrlMappingsUnitTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.testing.web.interceptor.InterceptorUnitTest
import grails.web.mapping.LinkGenerator
import grails.web.mapping.UrlMappingsHolder
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.simple.SimpleMapDatastore
import org.grails.datastore.mapping.transactions.DatastoreTransactionManager
import org.grails.web.mapping.CachingLinkGenerator
import org.grails.web.mapping.DefaultLinkGenerator
import org.grails.web.mapping.DefaultUrlMappingsHolder
import org.grails.web.mapping.mvc.GrailsControllerUrlMappings

/**
 * The web and data test traits register each of their beans only under a name nothing has registered, as the stand-ins
 * of a unit test's context are: a bean the test registers under the name is the one it gets, however the test registers
 * it, and the context starts whether or not it allows a bean definition to be overridden. The URL mappings holder and
 * link generator of an included plugin, and the in-memory datastore's beans of the framework, are replaced with the
 * traits' own. A controller, service, interceptor or domain class the test mocks is the mock, whatever the test
 * registered under its name. Each row runs a spec through the traits, with bean definition overriding allowed and
 * disabled; run on its own, each of those specs runs with overriding allowed.
 */
@RestoreSystemProperties
class WebTraitBeanRoutesSpec extends Specification {

    void "the URL mappings holder and link generator that the test's #route registers are kept, with bean definition overriding #mode"() {
        expect:
        runs(spec, overriding)

        where:
        [route, spec, overriding] << [[
                ['@Bean method', BeanMethodRouteSpec],
                ['component class nested in a configuration class', NestedComponentRouteSpec],
                ['@ComponentScan', ComponentScanRouteSpec],
                ['@Import of a configuration class', ImportedConfigurationRouteSpec],
                ['@Import of an ImportBeanDefinitionRegistrar', ImportedRegistrarRouteSpec],
                ['@Import of a BeanRegistrar', ImportedBeanRegistrarRouteSpec],
                ['doWithSpring', DoWithSpringRouteSpec],
                ['beanRegistrar()', BeanRegistrarRouteSpec]
        ], [true, false]].combinations().collect { List row -> row[0] + [row[1]] }
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "the URL mappings holder and link generator of the URL mappings plugin are replaced with the traits' own, with bean definition overriding #mode"() {
        expect:
        runs(PluginBeansReplacedRouteSpec, overriding)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "where the test includes the URL mappings plugin, the link generator of a component class nested in its configuration class is kept, with bean definition overriding #mode"() {
        expect:
        runs(PluginWithNestedComponentRouteSpec, overriding)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "the URL mappings holder and link generator that a bean definition registry post-processor of the test registers, after the test's configuration is read, are replaced as the framework's are"() {
        expect:
        runs(PostProcessorRouteSpec, true)
    }

    void "a test that registers none of these beans gets the traits' own, with bean definition overriding #mode"() {
        expect:
        runs(NothingDeclaredRouteSpec, overriding)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a controller the test uses in each feature is registered once, with bean definition overriding #mode"() {
        expect:
        runs(ControllerInEachFeatureRouteSpec, overriding, 2)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a controller the test mocks in each feature replaces the bean the test registers under its name, with bean definition overriding #mode"() {
        expect:
        runs(ControllerReplaceDeclaredRouteSpec, overriding, 2)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a URL mappings test gets a URL mappings holder of the URL mappings it tests in each feature, with bean definition overriding #mode"() {
        expect:
        runs(UrlMappingsInEachFeatureRouteSpec, overriding, 2)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a URL mappings test replaces the URL mappings holder the test registers, with bean definition overriding #mode"() {
        expect:
        runs(UrlMappingsReplaceDeclaredHolderRouteSpec, overriding)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "an interceptor the test mocks in each feature is a new one in each, with bean definition overriding #mode"() {
        expect:
        runs(InterceptorInEachFeatureRouteSpec, overriding, 2)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a service the test mocks in each feature is a new one in each, with bean definition overriding #mode"() {
        expect:
        runs(ServiceInEachFeatureRouteSpec, overriding, 2)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a service the test mocks replaces the bean the test registers under its name, with bean definition overriding #mode"() {
        expect:
        runs(ServiceReplaceDeclaredRouteSpec, overriding)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "a domain class the test mocks in each feature is mapped and validated anew in each, with bean definition overriding #mode"() {
        expect:
        runs(DomainInEachFeatureRouteSpec, overriding, 2)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "the transactionManager that the test's #route registers is kept by DataTest, with bean definition overriding #mode"() {
        expect:
        runs(spec, overriding)

        where:
        [route, spec, overriding] << [[
                ['@Bean method', DataBeanMethodRouteSpec],
                ['component class nested in a configuration class', DataNestedComponentRouteSpec],
                ['@Import of an ImportBeanDefinitionRegistrar', DataImportedRegistrarRouteSpec],
                ['doWithSpring', DataDoWithSpringRouteSpec],
                ['beanRegistrar()', DataBeanRegistrarRouteSpec]
        ], [true, false]].combinations().collect { List row -> row[0] + [row[1]] }
        mode = overriding ? 'allowed' : 'disabled'
    }

    void "DataTest replaces the domain class plugin's mapping context with the in-memory datastore's, with bean definition overriding #mode"() {
        expect:
        runs(DataNothingDeclaredRouteSpec, overriding)

        where:
        overriding << [true, false]
        mode = overriding ? 'allowed' : 'disabled'
    }

    private static boolean runs(Class<? extends Specification> spec, boolean overriding, int features = 1) {
        System.setProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, overriding as String)
        // rethrows the first failure of the spec
        new EmbeddedSpecRunner().runClass(spec).testsSucceededCount == features
    }
}

/** The assertions of a route, which hold with bean definition overriding allowed and disabled. */
abstract class WebTraitRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    void 'the URL mappings holder and link generator the test registers are the ones it gets'() {
        expect: 'the context started with the setting the run asked for'
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))

        and:
        applicationContext.getBean('grailsUrlMappingsHolder') instanceof RouteUrlMappingsHolder
        applicationContext.getBean('grailsLinkGenerator', LinkGenerator).serverBaseURL == 'https://route.example'
    }
}

class BeanMethodRouteSpec extends WebTraitRouteSpec {

    @Configuration
    static class RouteConfiguration {

        @Bean
        UrlMappingsHolder grailsUrlMappingsHolder() {
            new RouteUrlMappingsHolder()
        }

        @Bean
        LinkGenerator grailsLinkGenerator() {
            new RouteLinkGenerator()
        }
    }
}

class NestedComponentRouteSpec extends WebTraitRouteSpec {

    @Configuration
    static class RouteConfiguration {

        @Component('grailsUrlMappingsHolder')
        static class NestedUrlMappingsHolder extends RouteUrlMappingsHolder {
        }

        @Component('grailsLinkGenerator')
        static class NestedLinkGenerator extends RouteLinkGenerator {
        }
    }
}

class ComponentScanRouteSpec extends WebTraitRouteSpec {

    @Configuration
    @ComponentScan(basePackageClasses = ScannedRouteUrlMappingsHolder)
    static class RouteConfiguration {
    }
}

class ImportedConfigurationRouteSpec extends WebTraitRouteSpec {

    @Configuration
    @Import(ImportedRouteBeans)
    static class RouteConfiguration {
    }
}

class ImportedRegistrarRouteSpec extends WebTraitRouteSpec {

    @Configuration
    @Import(RouteBeanDefinitionRegistrar)
    static class RouteConfiguration {
    }
}

class ImportedBeanRegistrarRouteSpec extends WebTraitRouteSpec {

    @Configuration
    @Import(RouteBeanRegistrar)
    static class RouteConfiguration {
    }
}

class DoWithSpringRouteSpec extends WebTraitRouteSpec {

    Closure doWithSpring() {
        { ->
            grailsUrlMappingsHolder(RouteUrlMappingsHolder)
            grailsLinkGenerator(RouteLinkGenerator)
        }
    }
}

class BeanRegistrarRouteSpec extends WebTraitRouteSpec {

    BeanRegistrar beanRegistrar() {
        new RouteBeanRegistrar()
    }
}

/** With the controllers plugin, which loads the URL mappings plugin, and the URL mappings of the application. */
class PluginBeansReplacedRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    Set<String> getIncludePlugins() {
        ['controllers'] as Set<String>
    }

    Closure doWithConfig() {
        { config -> config['grails.codegen.defaultPackage'] = 'grails.rest.web.routes.app' }
    }

    void "the traits' URL mappings holder, which has the application's URL mappings, and link generator are the ones the test gets"() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))

        and: 'the holder has the application\'s URL mappings, which the plugin\'s, built before the traits added them, lacks'
        applicationContext.getBean('grailsUrlMappingsHolder', UrlMappingsHolder).match('/route-mapped')?.controllerName == 'traitRoute'

        and: 'the link generator is not the plugin\'s caching one, which starts absolute links with the URL of the request'
        LinkGenerator linkGenerator = applicationContext.getBean('grailsLinkGenerator', LinkGenerator)
        !(linkGenerator instanceof CachingLinkGenerator)
        linkGenerator.serverBaseURL == 'http://localhost:8080'
    }
}

class PluginWithNestedComponentRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    Set<String> getIncludePlugins() {
        ['controllers'] as Set<String>
    }

    @Configuration
    static class RouteConfiguration {

        @Component('grailsLinkGenerator')
        static class NestedLinkGenerator extends RouteLinkGenerator {
        }
    }

    void 'the link generator the test registers is the one it gets'() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        applicationContext.getBean('grailsLinkGenerator') instanceof RouteConfiguration.NestedLinkGenerator
    }
}

class PostProcessorRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    @Configuration
    static class RouteConfiguration {

        @Bean
        static BeanDefinitionRegistryPostProcessor linkBeansRegistrar() {
            new LinkBeansPostProcessor()
        }
    }

    static class LinkBeansPostProcessor implements BeanDefinitionRegistryPostProcessor {

        @Override
        void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
            new RouteBeanDefinitionRegistrar().registerBeanDefinitions(null, registry)
        }

        @Override
        void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        }
    }

    void "the traits' URL mappings holder and link generator are the ones the test gets"() {
        expect:
        applicationContext.getBean('grailsUrlMappingsHolder').getClass() == GrailsControllerUrlMappings
        applicationContext.getBean('grailsLinkGenerator').getClass() == DefaultLinkGenerator
    }
}

class NothingDeclaredRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    void "the traits' URL mappings holder and link generator, and the i18n plugin's locale resolver, are the ones the test gets"() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        applicationContext.getBean('grailsUrlMappingsHolder').getClass() == GrailsControllerUrlMappings
        applicationContext.getBean('grailsLinkGenerator').getClass() == DefaultLinkGenerator
        applicationContext.getBean('grailsLinkGenerator', LinkGenerator).serverBaseURL == 'http://localhost:8080'
        applicationContext.getBean('localeResolver') instanceof SessionLocaleResolver
    }
}

class ControllerInEachFeatureRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    void 'the controller is created for the first feature'() {
        expect:
        controller.index() == 'index'
    }

    void 'and for the second, from the definition the first registered'() {
        expect:
        controller.index() == 'index'
    }
}

class ControllerReplaceDeclaredRouteSpec extends Specification implements ControllerUnitTest<TraitRouteController> {

    Closure doWithSpring() {
        { ->
            // a prototype, as a controller is, created once the traits have registered the beans it uses
            "${TraitRouteController.name}"(RouteOwnController) { bean ->
                bean.scope = 'prototype'
            }
        }
    }

    void 'the controller the test mocks is the bean the context has under its name, a new one for each request'() {
        when: 'the test first uses its controller, which mocks it'
        TraitRouteController mocked = controller

        then:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        applicationContext.getBean(TraitRouteController.name).getClass() == TraitRouteController
        !applicationContext.getBean(TraitRouteController.name).is(applicationContext.getBean(TraitRouteController.name))
        mocked.index() == 'index'
    }

    void 'and in the second feature, which mocks it again, from the definition the first registered'() {
        when:
        TraitRouteController mocked = controller

        then:
        applicationContext.getBean(TraitRouteController.name).getClass() == TraitRouteController
        mocked.index() == 'index'
    }
}

class UrlMappingsInEachFeatureRouteSpec extends Specification implements UrlMappingsUnitTest<TraitRouteUrlMappings> {

    @Shared
    UrlMappingsHolder firstHolder

    Class[] getControllersToMock() {
        [TraitRouteController] as Class[]
    }

    void 'the URL mappings are mapped for the first feature'() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        assertUrlMapping('/route-each', controller: 'traitRoute', action: 'index')
        applicationContext.getBean('grailsLinkGenerator', LinkGenerator).link(controller: 'traitRoute', action: 'index') == '/route-each'

        cleanup:
        firstHolder = urlMappingsHolder
    }

    void 'and for the second, by another URL mappings holder, which the link generator links with'() {
        expect:
        !urlMappingsHolder.is(firstHolder)
        assertUrlMapping('/route-each', controller: 'traitRoute', action: 'index')
        applicationContext.getBean('grailsLinkGenerator', LinkGenerator).link(controller: 'traitRoute', action: 'index') == '/route-each'
    }
}

class UrlMappingsReplaceDeclaredHolderRouteSpec extends Specification implements UrlMappingsUnitTest<TraitRouteUrlMappings> {

    Closure doWithSpring() {
        { ->
            grailsUrlMappingsHolder(RouteUrlMappingsHolder)
        }
    }

    Class[] getControllersToMock() {
        [TraitRouteController] as Class[]
    }

    void 'the URL mappings holder the test registers is replaced with one of the URL mappings it tests'() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        !(urlMappingsHolder instanceof RouteUrlMappingsHolder)
        assertForwardUrlMapping('/route-each', controller: 'traitRoute', action: 'index')
    }
}

class InterceptorInEachFeatureRouteSpec extends Specification implements InterceptorUnitTest<TraitRouteInterceptor> {

    @Shared
    TraitRouteInterceptor first

    void 'the interceptor is created for the first feature'() {
        given:
        TraitRouteInterceptor mocked = interceptor

        when:
        withInterceptors(controller: 'traitRoute') { 'index' }

        then:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        mocked.calls == 1

        cleanup:
        first = mocked
    }

    void 'and a new one for the second, which is the one the request runs'() {
        given:
        TraitRouteInterceptor mocked = interceptor

        when:
        withInterceptors(controller: 'traitRoute') { 'index' }

        then:
        !mocked.is(first)
        mocked.calls == 1
    }
}

class ServiceInEachFeatureRouteSpec extends Specification implements ServiceUnitTest<TraitRouteService> {

    @Shared
    TraitRouteService first

    void 'the service is created for the first feature'() {
        when:
        service.count()

        then:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        service.calls == 1
        applicationContext.getBean('traitRouteService').is(service)

        cleanup:
        first = service
    }

    void 'and a new one for the second, which is the bean the context has'() {
        when:
        service.count()

        then:
        !service.is(first)
        service.calls == 1
        applicationContext.getBean('traitRouteService').is(service)
    }
}

class ServiceReplaceDeclaredRouteSpec extends Specification implements ServiceUnitTest<TraitRouteService> {

    Closure doWithSpring() {
        { ->
            traitRouteService(RouteOwnService)
        }
    }

    void 'the service the test mocks is the bean the context has under its name'() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        service.getClass() == TraitRouteService
        applicationContext.getBean('traitRouteService').is(service)
    }
}

class DomainInEachFeatureRouteSpec extends Specification implements DataTest {

    @Shared
    Object firstValidator

    void setup() {
        mockDomain(TraitRouteAuthor)
    }

    void 'the domain class is mocked for the first feature'() {
        when:
        new TraitRouteAuthor(name: 'first').save(flush: true)

        then:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        TraitRouteAuthor.count() == 1
        !new TraitRouteAuthor(name: 'too long').validate()

        cleanup:
        firstValidator = applicationContext.getBean("${TraitRouteAuthor.name}Validator")
    }

    void 'and again for the second, with a new validator'() {
        expect:
        !applicationContext.getBean("${TraitRouteAuthor.name}Validator").is(firstValidator)
        TraitRouteAuthor.count() == 0
        !new TraitRouteAuthor(name: 'too long').validate()
        new TraitRouteAuthor(name: 'second').save(flush: true)
    }
}

/** The assertions of a route of DataTest, which hold with bean definition overriding allowed and disabled. */
abstract class DataTraitRouteSpec extends Specification implements DataTest {

    Class<?>[] getDomainClassesToMock() {
        [TraitRouteBook] as Class<?>[]
    }

    void 'the transaction manager the test registers is the one it gets, and the domain class is mocked'() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        applicationContext.getBean('transactionManager') instanceof RouteTransactionManager
        datastore.mappingContext.getPersistentEntity(TraitRouteBook.name) != null
    }
}

class DataBeanMethodRouteSpec extends DataTraitRouteSpec {

    @Configuration
    static class RouteConfiguration {

        @Bean
        PlatformTransactionManager transactionManager() {
            new RouteTransactionManager()
        }
    }
}

class DataNestedComponentRouteSpec extends DataTraitRouteSpec {

    @Configuration
    static class RouteConfiguration {

        @Component('transactionManager')
        static class NestedTransactionManager extends RouteTransactionManager {
        }
    }
}

class DataImportedRegistrarRouteSpec extends DataTraitRouteSpec {

    @Configuration
    @Import(RouteTransactionManagerRegistrar)
    static class RouteConfiguration {
    }
}

class DataDoWithSpringRouteSpec extends DataTraitRouteSpec {

    Closure doWithSpring() {
        { ->
            // DataTest has a transactionManager property, which the closure would call
            delegate.transactionManager(RouteTransactionManager)
        }
    }
}

class DataBeanRegistrarRouteSpec extends DataTraitRouteSpec {

    BeanRegistrar beanRegistrar() {
        return { BeanRegistry registry, Environment environment ->
            registry.registerBean('transactionManager', RouteTransactionManager)
        } as BeanRegistrar
    }
}

class DataNothingDeclaredRouteSpec extends Specification implements DataTest {

    Class<?>[] getDomainClassesToMock() {
        [TraitRouteBook] as Class<?>[]
    }

    void "DataTest's in-memory datastore, its mapping context and its transaction manager are the ones the test gets"() {
        expect:
        ((DefaultListableBeanFactory) applicationContext.beanFactory).allowBeanDefinitionOverriding ==
                Boolean.parseBoolean(System.getProperty(Settings.SPRING_MAIN_ALLOW_BEAN_DEFINITION_OVERRIDING, 'true'))
        applicationContext.getBean('grailsDatastore') instanceof SimpleMapDatastore
        applicationContext.getBean('grailsDomainClassMappingContext', MappingContext).is(datastore.mappingContext)
        grailsApplication.mappingContext.is(datastore.mappingContext)
        applicationContext.getBean('transactionManager').getClass() == DatastoreTransactionManager
        TraitRouteBook.count() == 0
    }
}

@Artefact('Controller')
class TraitRouteController {

    String index() {
        'index'
    }
}

@Entity
class TraitRouteBook {
    String title
}

@Entity
class TraitRouteAuthor {
    String name

    static constraints = {
        name maxSize: 6
    }
}

class TraitRouteUrlMappings {

    static mappings = {
        '/route-each'(controller: 'traitRoute', action: 'index')
    }
}

class TraitRouteInterceptor implements Interceptor {

    int calls

    TraitRouteInterceptor() {
        match(controller: 'traitRoute')
    }

    boolean before() {
        calls++
        true
    }
}

class TraitRouteService {

    int calls

    int count() {
        ++calls
    }
}

class RouteOwnService {
}

class RouteOwnController extends TraitRouteController {

    @Override
    String index() {
        'own'
    }
}

class RouteUrlMappingsHolder extends DefaultUrlMappingsHolder {

    RouteUrlMappingsHolder() {
        super([])
    }
}

class RouteLinkGenerator extends DefaultLinkGenerator {

    RouteLinkGenerator() {
        super('https://route.example')
    }
}

class RouteTransactionManager extends DatastoreTransactionManager {
}

@Configuration
class ImportedRouteBeans {

    @Bean
    UrlMappingsHolder grailsUrlMappingsHolder() {
        new RouteUrlMappingsHolder()
    }

    @Bean
    LinkGenerator grailsLinkGenerator() {
        new RouteLinkGenerator()
    }
}

class RouteBeanDefinitionRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('grailsUrlMappingsHolder', new RootBeanDefinition(RouteUrlMappingsHolder))
        registry.registerBeanDefinition('grailsLinkGenerator', new RootBeanDefinition(RouteLinkGenerator))
    }
}

class RouteBeanRegistrar implements BeanRegistrar {

    @Override
    void register(BeanRegistry registry, Environment env) {
        registry.registerBean('grailsUrlMappingsHolder', RouteUrlMappingsHolder)
        registry.registerBean('grailsLinkGenerator', RouteLinkGenerator)
    }
}

class RouteTransactionManagerRegistrar implements ImportBeanDefinitionRegistrar {

    @Override
    void registerBeanDefinitions(AnnotationMetadata importingClassMetadata, BeanDefinitionRegistry registry) {
        registry.registerBeanDefinition('transactionManager', new RootBeanDefinition(RouteTransactionManager))
    }
}
