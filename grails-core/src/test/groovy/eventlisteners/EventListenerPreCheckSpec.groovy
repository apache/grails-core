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
package eventlisteners

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent

import org.springframework.aot.AotDetector
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.AbstractBeanDefinition
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.SpringApplication
import org.springframework.boot.WebApplicationType
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent
import org.springframework.boot.bootstrap.BootstrapRegistry
import org.springframework.boot.bootstrap.BootstrapRegistryInitializer
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.aot.AbstractAotProcessor
import org.springframework.context.event.ApplicationListenerMethodAdapter
import org.springframework.context.event.EventListenerMethodProcessor
import org.springframework.core.SpringProperties
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource

import spock.lang.Specification
import spock.lang.Unroll

import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.apache.grails.core.testing.support.LogCapture
import org.grails.plugins.CoreGrailsPlugin

/**
 * Verifies {@code grails.spring.eventListeners.preCheck}: off by default; with it on and no artefact type left out,
 * the same listeners as Spring's own processor registers, over a corpus with a listener in each place Spring finds
 * one, while Spring's search is skipped for the beans whose classes declare none; by default the listeners of a
 * Grails controller left out with a warning; the artefact types listed and the filters declared deciding which
 * beans are searched; and Spring's own processor kept, with a line saying why, while the application is processed
 * ahead of time or runs on what that generated.
 */
class EventListenerPreCheckSpec extends Specification {

    static final String PRE_CHECK = 'grails.spring.eventListeners.preCheck'
    static final String EXCLUDED = 'grails.spring.eventListeners.excludedArtefactTypes'
    static final String PROCESSOR = AnnotationConfigUtils.EVENT_LISTENER_PROCESSOR_BEAN_NAME
    static final String BY_HAND = 'a context assembled from the application'
    static final String SPRING_APPLICATION = 'an application SpringApplication starts'
    static final String PROCESSOR_LOGGER = 'org.grails.spring.context.event.GrailsEventListenerMethodProcessor'
    static final String CONTROLLER_LISTENER = 'eventlisteners.ListeningController.onPingInController(eventlisteners.Ping)'
    static final String SERVICE_LISTENER = 'eventlisteners.ListeningService.onPingInService(eventlisteners.Ping)'
    static final String SPRING_CONTROLLER_LISTENER =
            'eventlisteners.SpringAnnotatedController.onPingInSpringController(eventlisteners.Ping)'

    ConfigurableApplicationContext context
    LogCapture log

    void setup() {
        Calls.reset()
        log = new LogCapture(PROCESSOR_LOGGER, Level.DEBUG)
    }

    void cleanup() {
        log?.close()
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        Calls.reset()
    }

    @Unroll
    void 'without the setting, Spring registers the listeners with its own processor (#settings)'() {
        when:
        startByHand(settings)

        then:
        context.getBean(PROCESSOR).getClass() == EventListenerMethodProcessor
        listenersOf(context).ids.contains(CONTROLLER_LISTENER)
        log.events.empty

        where:
        settings << [[:], [(PRE_CHECK): 'false'], [(EXCLUDED): 'Service']]
    }

    @Unroll
    void 'with the setting and no artefact type left out, the same listeners as Spring registers, in #how'() {
        given: 'what Spring registers with its own processor'
        Map<String, Object> spring = listenersOf(start(how, [:]))
        context.close()
        Calls.reset()

        when:
        Map<String, Object> checked = listenersOf(start(how, [(PRE_CHECK): 'true', (EXCLUDED): '']))

        then: 'the processor is a Spring processor of another class'
        EventListenerMethodProcessor.isInstance(context.getBean(PROCESSOR))
        context.getBean(PROCESSOR).getClass() != EventListenerMethodProcessor

        and: 'the same listeners, called for the same events on the same beans, which are created alike'
        checked == spring

        and: 'a listener in each place Spring finds one'
        spring.ids.containsAll([
                'eventlisteners.DirectListener.onPing(eventlisteners.Ping)',
                'eventlisteners.InterfaceListener.onPingFromInterface(eventlisteners.Ping)',
                'eventlisteners.DefaultMethodListening.onPingFromDefaultMethod(eventlisteners.Ping)',
                'eventlisteners.ListeningBase.onPingFromSuperclass(eventlisteners.Ping)',
                'eventlisteners.OverridingListener.onPingFromSuperclass(eventlisteners.Ping)',
                'eventlisteners.TraitListener.onPingFromTrait(eventlisteners.Ping)',
                'eventlisteners.ComposedListener.whenPinged()',
                'eventlisteners.DeepComposedListener.whenPingedDeeply()',
                'eventlisteners.TransactionalListener.afterCommit(eventlisteners.Ping)',
                'eventlisteners.RepeatedListener.once(eventlisteners.Ping)',
                'eventlisteners.BridgedListener.handle(eventlisteners.Ping)',
                'eventlisteners.TypedListening.onTypedEvent(java.lang.Object)',
                'eventlisteners.StaticListener.onPingStatically(eventlisteners.Ping)',
                'eventlisteners.PrivateListener.onPingPrivately(eventlisteners.Ping)',
                'eventlisteners.ConditionalListener.onPingWhenOn(eventlisteners.Ping)',
                'eventlisteners.ScopedListener.onPingFromScope(eventlisteners.Ping)',
                'eventlisteners.PrototypeListener.onPingFromPrototype(eventlisteners.Ping)',
                'eventlisteners.LazyListener.onPingLazily(eventlisteners.Ping)',
                'eventlisteners.Product.onPingFromProduct(eventlisteners.Ping)',
                'eventlisteners.ProxiedInterfaceListener.onPingFromInterface(eventlisteners.Ping)',
                'eventlisteners.ProxiedClassListener.onPingThroughProxy(eventlisteners.Ping)',
                'eventlisteners.ListenerCorpus.onPingFromConfiguration(eventlisteners.Ping)',
                CONTROLLER_LISTENER, SERVICE_LISTENER, SPRING_CONTROLLER_LISTENER])
        spring.calls.containsAll(['manualListener.onPing', 'scopedTarget.scopedListener.onPingFromScope',
                                  'conditionalListener.onPingWhenOn', 'product.onPingFromProduct'])

        and: 'none where Spring finds none'
        !spring.calls.any { it.endsWith('.twice') || it.startsWith('productFactory.') || it.startsWith('quiet') ||
                it.startsWith('listenerNamingMissingType.') || it.endsWith('onPingWhenOff') }

        and: 'Spring searched fewer beans, and left out none'
        LookedFor lookedFor = lookedFor()
        lookedFor.withoutListeners > 0
        lookedFor.excluded == 0
        lookedFor.searched + lookedFor.withoutListeners == lookedFor.beans
        log.events.every { it.level != Level.WARN }

        where:
        how << [BY_HAND, SPRING_APPLICATION]
    }

    void 'with the setting, only the class of the definition Spring registered changes'() {
        given:
        AnnotationConfigApplicationContext prepared = prepareByHand([(PRE_CHECK): 'true'])
        AbstractBeanDefinition definition = (AbstractBeanDefinition) prepared.getBeanDefinition(PROCESSOR)
        definition.source = 'the source'
        definition.setAttribute('an attribute', 'its value')
        int place = prepared.beanDefinitionNames.toList().indexOf(PROCESSOR)

        when:
        prepared.refresh()

        then:
        BeanDefinition refreshed = prepared.beanFactory.getBeanDefinition(PROCESSOR)
        refreshed.is(definition)
        refreshed.beanClassName != EventListenerMethodProcessor.name
        refreshed.role == BeanDefinition.ROLE_INFRASTRUCTURE
        refreshed.source == 'the source'
        refreshed.getAttribute('an attribute') == 'its value'
        prepared.beanDefinitionNames.toList().indexOf(PROCESSOR) == place
        prepared.getBean(PROCESSOR).getClass().name == refreshed.beanClassName
    }

    @Unroll
    void 'with the setting, a processor declared in place of Spring\'s is kept: #how'() {
        given:
        AnnotationConfigApplicationContext prepared = prepareByHand([(PRE_CHECK): 'true'])
        prepared.removeBeanDefinition(PROCESSOR)
        prepared.registerBeanDefinition(PROCESSOR, declared)

        when:
        prepared.refresh()

        then:
        prepared.getBean(PROCESSOR).getClass() == processorClass
        listenersOf(prepared).ids.contains(CONTROLLER_LISTENER)
        !log.events.any { it.level == Level.WARN }

        where:
        how                                              | declared                                                                    | processorClass
        'a processor of another class'                   | new RootBeanDefinition(CustomEventListenerMethodProcessor)                  | CustomEventListenerMethodProcessor
        'Spring\'s processor, created by a supplier'     | new RootBeanDefinition(EventListenerMethodProcessor, { -> new EventListenerMethodProcessor() }) | EventListenerMethodProcessor
    }

    void 'with the setting, by default the listeners of a Grails controller are left out, with a warning naming them'() {
        when:
        Map<String, Object> checked = listenersOf(startByHand([(PRE_CHECK): 'true']))

        then: 'no listener of the controller is registered, so the event does not create it'
        !checked.ids.contains(CONTROLLER_LISTENER)
        !checked.calls.any { it.startsWith('listeningController.') }
        !Calls.CREATED.contains('listeningController')

        and: 'those of a service, and of a Spring MVC controller, which is no Grails artefact, are'
        checked.ids.containsAll([SERVICE_LISTENER, SPRING_CONTROLLER_LISTENER])

        and: 'one warning names the bean, the method and the setting that registers it'
        List<ILoggingEvent> warnings = log.events.findAll { it.level == Level.WARN }
        warnings.size() == 1
        warnings[0].formattedMessage == "The @EventListener methods ${CONTROLLER_LISTENER.replace('eventlisteners.Ping', 'Ping')} " +
                "of bean 'listeningController' are not registered: it is a Grails Controller artefact, and " +
                'grails.spring.eventListeners.excludedArtefactTypes lists Controller. Handle these events in a service or ' +
                'another bean, or remove Controller from grails.spring.eventListeners.excludedArtefactTypes to register them.'

        and: 'the controller without a listener is skipped as any class that declares none, without a warning'
        lookedFor().excluded == 1
    }

    @Unroll
    void 'with the setting, the artefact types listed are left out: #how'() {
        when:
        Map<String, Object> checked = listenersOf(startByHand([(PRE_CHECK): 'true'] + listed))

        then:
        checked.ids.contains(SERVICE_LISTENER) == !serviceLeftOut
        checked.ids.contains(CONTROLLER_LISTENER) == !controllerLeftOut
        checked.ids.contains(SPRING_CONTROLLER_LISTENER)
        log.events.findAll { it.level == Level.WARN }*.formattedMessage.collect { it.find(/Grails (\w+) artefact/) { all, type -> type } } ==
                [controllerLeftOut ? 'Controller' : null, serviceLeftOut ? 'Service' : null].findAll().sort()

        where:
        how                                        | listed                                                                   | serviceLeftOut | controllerLeftOut
        'one, replacing the default'               | [(EXCLUDED): 'Service']                                                  | true           | false
        'whatever the case of its name'            | [(EXCLUDED): 'service']                                                  | true           | false
        'separated by commas'                      | [(EXCLUDED): 'Service, Controller']                                      | true           | true
        'as a list'                                | [("${EXCLUDED}[0]".toString()): 'Service', ("${EXCLUDED}[1]".toString()): 'Controller'] | true | true
        'one the application has no artefact of'   | [(EXCLUDED): 'TagLib']                                                   | false          | false
        'none'                                     | [(EXCLUDED): '']                                                         | false          | false
    }

    void 'with the setting, the filters decide after the setting, each given what the one before it decided'() {
        when:
        Map<String, Object> checked = listenersOf(startByHand([(PRE_CHECK): 'true'], ExcludingFilters))

        then: 'a filter leaves out the beans of a class the setting searches, with a warning naming the filter'
        !checked.ids.contains('eventlisteners.DirectListener.onPing(eventlisteners.Ping)')
        !checked.calls.any { it.endsWith('.onPing') }
        log.events.findAll { it.level == Level.WARN }*.formattedMessage.sort() == [
                "The @EventListener methods eventlisteners.DirectListener.onPing(Ping) of bean 'directListener' are not " +
                        'registered: the EventListenerBeanFilter eventlisteners.DirectListenerExcludingFilter excludes it.']

        and: 'a filter registers the listeners of a controller the setting leaves out'
        checked.ids.contains(CONTROLLER_LISTENER)

        and: 'the filters are asked only about beans whose classes declare a listener'
        Calls.ASKED.containsAll(['directListener', 'manualListener', 'listeningController', 'traitListener'])
        !Calls.ASKED.any { it.startsWith('quiet') || it.startsWith('grails') }
    }

    void 'with the setting, what the last filter returns is final'() {
        when:
        Map<String, Object> checked = listenersOf(startByHand([(PRE_CHECK): 'true'], ExcludingFilters, ReincludingFilter))

        then:
        checked.ids.count('eventlisteners.DirectListener.onPing(eventlisteners.Ping)') == 2
        checked.calls.containsAll(['directListener.onPing', 'manualListener.onPing'])
        !log.events.any { it.level == Level.WARN }
    }

    @Unroll
    void 'with the setting, Spring\'s own processor is kept, with the listeners of controllers, and a line says why, when the application #how'() {
        given:
        SpringProperties.setProperty(flag, 'true')

        when:
        Map<String, Object> checked = listenersOf(startByHand([(PRE_CHECK): 'true']))

        then:
        context.getBean(PROCESSOR).getClass() == EventListenerMethodProcessor
        checked.ids.containsAll([CONTROLLER_LISTENER, SERVICE_LISTENER, SPRING_CONTROLLER_LISTENER])
        log.events.findAll { it.level == Level.INFO }*.formattedMessage == [
                "${PRE_CHECK} is on, but Spring's own processor looks for the @EventListener methods of every bean and registers " +
                        "them all, those of the artefact types ${EXCLUDED} lists included: ${why}".toString()]
        !log.events.any { it.level == Level.WARN }

        cleanup:
        SpringProperties.setProperty(flag, null)

        where:
        how                                                    | flag                                | why
        'is processed ahead of time'                           | AbstractAotProcessor.AOT_PROCESSING | 'the application is being processed ahead of time'
        'runs on the bean definitions generated ahead of time' | AotDetector.AOT_ENABLED             | 'the application runs on the bean definitions generated ahead of time'
    }

    void 'without the setting, the filters are not asked'() {
        when:
        Map<String, Object> stock = listenersOf(startByHand([:], ExcludingFilters))

        then:
        stock.ids.contains('eventlisteners.DirectListener.onPing(eventlisteners.Ping)')
        Calls.ASKED.empty
    }

    private AnnotationConfigApplicationContext prepareByHand(Map<String, Object> settings, Class<?>... configurations) {
        AnnotationConfigApplicationContext prepared = new AnnotationConfigApplicationContext()
        context = prepared
        prepared.allowBeanDefinitionOverriding = false
        prepared.environment.propertySources.addFirst(new MapPropertySource('eventListenerSettings', settings))
        prepared.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery(prepared.environment))
        prepared.beanFactory.registerSingleton('manualListener', new DirectListener(beanName: 'manualListener'))
        prepared.register(ListenerApplication)
        configurations.each { prepared.register(it) }
        prepared
    }

    private ConfigurableApplicationContext start(String how, Map<String, Object> settings) {
        how == BY_HAND ? startByHand(settings) : startSpringApplication(settings)
    }

    private ConfigurableApplicationContext startByHand(Map<String, Object> settings, Class<?>... configurations) {
        AnnotationConfigApplicationContext prepared = prepareByHand(settings, configurations)
        prepared.refresh()
        prepared
    }

    private ConfigurableApplicationContext startSpringApplication(Map<String, Object> settings) {
        SpringApplication application = new SpringApplication(ListenerApplication)
        application.webApplicationType = WebApplicationType.NONE
        DefaultPluginDiscovery discovery = discovery(null)
        application.addBootstrapRegistryInitializer({ BootstrapRegistry registry ->
            registry.register(PluginDiscovery, BootstrapRegistry.InstanceSupplier.of(discovery))
        } as BootstrapRegistryInitializer)
        // Spring Boot sets up logging again when it starts its first application in the JVM, taking the capture away
        application.addListeners({ ApplicationEvent event ->
            if (event instanceof ApplicationEnvironmentPreparedEvent) {
                log.close()
                log = new LogCapture(PROCESSOR_LOGGER, Level.DEBUG)
            }
        } as ApplicationListener<ApplicationEvent>)
        application.addInitializers({ ConfigurableApplicationContext initialized ->
            initialized.beanFactory.registerSingleton('manualListener', new DirectListener(beanName: 'manualListener'))
        } as ApplicationContextInitializer)
        context = application.run(settings.collect { key, value -> "--${key}=${value}".toString() } as String[])
        context
    }

    private static Map<String, Object> listenersOf(ConfigurableApplicationContext started) {
        List<String> ids = started.applicationListeners.findAll { it instanceof ApplicationListenerMethodAdapter }
                .collect { ((ApplicationListenerMethodAdapter) it).listenerId }.sort()
        Calls.RECORDED.clear()
        started.publishEvent(new Ping())
        started.publishEvent(new Ping())
        [ids: ids, calls: new ArrayList<String>(Calls.RECORDED).sort(), created: new ArrayList<String>(Calls.CREATED)]
    }

    private LookedFor lookedFor() {
        String message = log.events.find { it.formattedMessage.startsWith('Left ') }.formattedMessage
        List<Integer> counts = (message =~ /\d+/).collect { it as int }
        new LookedFor(searched: counts[0], beans: counts[1], withoutListeners: counts[2], excluded: counts[3])
    }

    private static DefaultPluginDiscovery discovery(ConfigurableEnvironment environment) {
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery([CoreGrailsPlugin] as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        if (environment != null) {
            discovery.init(environment)
        }
        discovery
    }

    /** What the processor reports of its search at debug level. */
    static class LookedFor {
        int searched
        int beans
        int withoutListeners
        int excluded
    }
}
