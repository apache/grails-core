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
package org.grails.datastore.gorm.events

import java.util.function.Supplier

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.aop.scope.ScopedObject
import org.springframework.aop.scope.ScopedProxyUtils
import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.beans.factory.config.BeanDefinitionHolder
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.PayloadApplicationEvent
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.context.event.EventListener
import org.springframework.context.event.GenericApplicationListener
import org.springframework.context.event.SimpleApplicationEventMulticaster
import org.springframework.context.event.SmartApplicationListener
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.ResolvableType
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.RequestScope
import org.springframework.web.context.request.ServletRequestAttributes

class GormApplicationEventMulticasterSpec extends Specification {

    GormApplicationEventMulticaster multicaster = new GormApplicationEventMulticaster()

    def event = new PayloadApplicationEvent<>(this, 'payload')

    @AutoCleanup
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()

    int constructed = 0

    int delivered = 0

    void "it delivers events like the Spring multicaster"() {
        given:
        def received = []
        multicaster.addApplicationListener({ received << it } as ApplicationListener)

        when:
        multicaster.multicastEvent(event)

        then:
        received == [event]
    }

    void "a listener of another event type is not one of an event"() {
        given:
        multicaster.addApplicationListener(new ClosedListener())

        expect:
        !multicaster.hasListener(event, { true })
    }

    void "the listeners are unknown until it delivers an event, as the context may not be using it"() {
        expect:
        multicaster.listenerState == null

        when:
        multicaster.multicastEvent(event)

        then:
        multicaster.listenerState != null
    }

    void "every way of changing the listeners replaces the listener state"() {
        given:
        ApplicationListener listener = new ClosedListener()
        multicaster.multicastEvent(event)
        def states = [multicaster.listenerState]

        when:
        multicaster.addApplicationListener(listener)
        states << multicaster.listenerState
        multicaster.addApplicationListenerBean('closedListener')
        states << multicaster.listenerState
        multicaster.removeApplicationListenerBean('closedListener')
        states << multicaster.listenerState
        multicaster.removeApplicationListenerBeans({ false })
        states << multicaster.listenerState
        multicaster.removeApplicationListener(listener)
        states << multicaster.listenerState
        multicaster.removeApplicationListeners({ false })
        states << multicaster.listenerState
        multicaster.removeAllListeners()
        states << multicaster.listenerState

        then:
        states.toSet().size() == states.size()
    }

    void "it knows the listeners a context declares as beans and with annotations"() {
        given:
        context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster)
        context.registerBean('lazyListener', ClosedListener, { it.lazyInit = true } as BeanDefinitionCustomizer)
        context.registerBean(AnnotatedListener)
        context.refresh()
        def contextMulticaster = context.getBean('applicationEventMulticaster', GormApplicationEventMulticaster)

        expect:
        contextMulticaster.hasListener(new ContextClosedEvent(context), { it instanceof ClosedListener })
        contextMulticaster.hasListener(new ContextRefreshedEvent(context), { true })
        !contextMulticaster.hasListener(event, { true })
    }

    void "a prototype listener is created once for each event with #multicasterType.simpleName, across listener changes"() {
        given:
        registerPrototype('prototypeListener', PayloadListener) { new PayloadListener(onDelivery) }
        def used = startWith(multicasterType)
        def other = new ClosedListener()

        when: 'the listeners of the event are looked up, reused, and looked up again after each change'
        def constructions = []
        def deliveries = []
        [{ }, { }, { used.addApplicationListener(other) }, { used.removeApplicationListener(other) }].each { change ->
            change()
            publishIfReceived(used)
            constructions << constructed
            deliveries << delivered
        }

        then:
        constructions == [1, 2, 3, 4]
        deliveries == [1, 2, 3, 4]

        where:
        multicasterType << [SimpleApplicationEventMulticaster, GormApplicationEventMulticaster]
    }

    void "asking for listeners does not create a prototype #type.simpleName, which may receive the event"() {
        given:
        registerPrototype('prototypeListener', type) { type.newInstance(onDelivery) }
        def used = startWith(GormApplicationEventMulticaster)

        and: 'a smart listener was already created to ask whether it supports the events of the context starting'
        int before = constructed

        expect: 'the answer does not depend on the predicate, as there is no listener to test'
        used.hasListener(event, { false })
        used.hasListener(event, { false })
        constructed == before

        when:
        used.multicastEvent(event)

        then:
        constructed == before + 1
        delivered == 1

        where:
        type << [PayloadListener, SmartPayloadListener]
    }

    void "a prototype listener of another event type is not created and does not count as a listener"() {
        given:
        registerPrototype('prototypeListener', ClosedListener) { new ClosedListener() }
        def used = startWith(GormApplicationEventMulticaster)

        expect:
        !used.hasListener(event, { true })
        used.hasListener(new ContextClosedEvent(context), { false })
        constructed == 0
    }

    void "a listener from a #description is created once for each event"() {
        given:
        context.registerBean('factoryListener', factoryType, { factoryType.newInstance(newListener) } as Supplier,
                { it.scope = scope } as BeanDefinitionCustomizer)
        def used = startWith(GormApplicationEventMulticaster)
        used.addApplicationListenerBean('factoryListener')

        and: 'one of an unknown type was already created for the events of the context starting'
        int before = constructed

        when:
        def constructions = (1..3).collect {
            int beforeAsking = constructed
            assert used.hasListener(event, { false })
            assert constructed == beforeAsking
            used.multicastEvent(event)
            constructed - before
        }

        then:
        constructions == [1, 2, 3]
        delivered == 3

        where:
        description                                   | factoryType            | scope
        'factory bean that is not a singleton'        | ListenerFactory        | 'singleton'
        'prototype factory bean'                      | ListenerFactory        | 'prototype'
        'factory bean that does not declare its type' | UntypedListenerFactory | 'singleton'
    }

    void "a listener bean that is a singleton is created once and tested"() {
        given:
        context.registerBean('singletonListener', PayloadListener, {
            constructed++
            new PayloadListener(onDelivery)
        } as Supplier, { it.lazyInit = true } as BeanDefinitionCustomizer)
        def used = startWith(GormApplicationEventMulticaster)

        expect:
        used.hasListener(event, { it instanceof PayloadListener })
        !used.hasListener(event, { false })

        when:
        2.times { used.multicastEvent(event) }

        then:
        constructed == 1
        delivered == 2
    }

    void "a prototype listener added while the context runs is no longer expected after #removal"() {
        given:
        def used = startWith(GormApplicationEventMulticaster)
        registerPrototype('addedListener', PayloadListener) { new PayloadListener(onDelivery) }

        when:
        publishIfReceived(used)

        then:
        constructed == 0
        delivered == 0

        when:
        used.addApplicationListenerBean('addedListener')
        2.times { publishIfReceived(used) }

        then:
        constructed == 2
        delivered == 2

        when: 'another listener bean is removed'
        used.addApplicationListenerBean('undefinedListener')
        used.removeApplicationListenerBeans { it == 'undefinedListener' }
        publishIfReceived(used)

        then:
        constructed == 3
        delivered == 3

        when:
        remove(used)

        then:
        !used.hasListener(event, { true })

        when:
        used.multicastEvent(event)

        then:
        constructed == 3
        delivered == 3

        when: 'it is added again'
        used.addApplicationListenerBean('addedListener')
        publishIfReceived(used)

        then:
        constructed == 4
        delivered == 4

        where:
        removal                          | remove
        'removeApplicationListenerBean'  | { it.removeApplicationListenerBean('addedListener') }
        'removeApplicationListenerBeans' | { it.removeApplicationListenerBeans { name -> name == 'addedListener' } }
        'removeAllListeners'             | { it.removeAllListeners() }
    }

    void "a listener bean that is not defined is ignored"() {
        given:
        def used = startWith(GormApplicationEventMulticaster)

        when:
        used.addApplicationListenerBean('undefinedListener')

        then:
        !used.hasListener(event, { true })
    }

    void "an untyped #description singleton factory bean in #location factory is not eagerly initialized during hasListener"() {
        given:
        int factoryInitialized = 0
        AnnotationConfigApplicationContext parentContext = null
        AnnotationConfigApplicationContext targetContext = context
        if (inParent) {
            parentContext = new AnnotationConfigApplicationContext()
            targetContext = parentContext
        }
        def registerFactoryBean = {
            targetContext.registerBean('untypedSingletonListener', UntypedSingletonListenerFactory, {
                factoryInitialized++
                new UntypedSingletonListenerFactory(newListener)
            } as Supplier, { it.lazyInit = !eager } as BeanDefinitionCustomizer)
        }
        if (eager) {
            registerFactoryBean()
        }
        if (parentContext != null) {
            parentContext.refresh()
            context.parent = parentContext
        }
        def used = startWith(GormApplicationEventMulticaster)
        if (!eager) {
            registerFactoryBean()
        }
        used.addApplicationListenerBean('untypedSingletonListener')
        int expectedInitialFactoryCount = eager ? 1 : 0

        expect: 'hasListener does not initialize an uninitialized FactoryBean or eagerly construct its singleton product'
        factoryInitialized == expectedInitialFactoryCount
        constructed == 0
        used.hasListener(new ContextClosedEvent(context), { true })
        used.hasListener(event, { false })
        factoryInitialized == expectedInitialFactoryCount
        constructed == 0

        when: 'matching events are published'
        used.multicastEvent(event)
        used.hasListener(event, { false })
        used.multicastEvent(event)

        then: 'the factory bean and singleton listener are constructed once on actual delivery'
        factoryInitialized == 1
        constructed == 1
        delivered == 2

        cleanup:
        parentContext?.close()

        where:
        description     | location | inParent | eager
        'uninitialized' | 'local'  | false    | false
        'eager'         | 'local'  | false    | true
        'uninitialized' | 'parent' | true     | false
        'eager'         | 'parent' | true     | true
    }

    void "a request-scoped GenericApplicationListener behind a #proxyKind (#initKind) scoped proxy is not resolved during hasListener"() {
        given:
        def used = startWith(GormApplicationEventMulticaster)
        context.beanFactory.registerScope('request', new RequestScope())
        def targetDef = new RootBeanDefinition(GenericPayloadListener, {
            constructed++
            new GenericPayloadListener(onDelivery)
        } as Supplier)
        targetDef.scope = 'request'
        def proxyHolder = ScopedProxyUtils.createScopedProxy(
                new BeanDefinitionHolder(targetDef, 'requestListener'), context, proxyTargetClass)
        proxyHolder.beanDefinition.lazyInit = lazyProxy
        context.registerBeanDefinition(proxyHolder.beanName, proxyHolder.beanDefinition)
        if (!lazyProxy) {
            assert context.getBean('requestListener') instanceof ScopedObject
        }
        used.addApplicationListenerBean('requestListener')
        RequestContextHolder.resetRequestAttributes()

        expect: 'without an active request scope, hasListener falls back without ScopeNotActiveException or target creation'
        used.hasListener(event, { false })
        used.hasListener(new ContextClosedEvent(context), { true })
        constructed == 0

        when: 'a request scope becomes active and eligibility is checked before publication'
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))
        boolean eligibleInFirstRequest = used.hasListener(event, { false })
        int constructedBeforeFirstPublish = constructed
        used.multicastEvent(event)
        used.hasListener(event, { false })
        used.multicastEvent(event)

        then: 'the target is not instantiated by hasListener and is constructed once in the request'
        eligibleInFirstRequest
        constructedBeforeFirstPublish == 0
        constructed == 1
        delivered == 2

        when: 'a second request begins, eligibility is checked, and the event is published'
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))
        boolean eligibleInSecondRequest = used.hasListener(event, { false })
        int constructedBeforeSecondPublish = constructed
        used.multicastEvent(event)

        then: 'the new request target is created only upon publication'
        eligibleInSecondRequest
        constructedBeforeSecondPublish == 1
        constructed == 2
        delivered == 3

        when: 'the request scope ends again'
        RequestContextHolder.resetRequestAttributes()

        then: 'hasListener still succeeds without throwing ScopeNotActiveException'
        used.hasListener(event, { false })
        constructed == 2

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        proxyKind | proxyTargetClass | initKind | lazyProxy
        'JDK'     | false            | 'eager'  | false
        'CGLIB'   | true             | 'eager'  | false
        'JDK'     | false            | 'lazy'   | true
        'CGLIB'   | true             | 'lazy'   | true
    }

    void "a request-scoped GenericApplicationListener #proxyKind proxy registered directly is not resolved during hasListener"() {
        given:
        def used = startWith(GormApplicationEventMulticaster)
        context.beanFactory.registerScope('request', new RequestScope())
        def targetDef = new RootBeanDefinition(GenericPayloadListener, {
            constructed++
            new GenericPayloadListener(onDelivery)
        } as Supplier)
        targetDef.scope = 'request'
        def proxyHolder = ScopedProxyUtils.createScopedProxy(
                new BeanDefinitionHolder(targetDef, 'directRequestListener'), context, proxyTargetClass)
        context.registerBeanDefinition(proxyHolder.beanName, proxyHolder.beanDefinition)
        ApplicationListener<?> proxy = context.getBean('directRequestListener', ApplicationListener)
        used.addApplicationListener(proxy)
        RequestContextHolder.resetRequestAttributes()

        expect:
        proxy instanceof ScopedObject
        used.hasListener(event, { false })
        constructed == 0

        when:
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))
        used.multicastEvent(event)

        then:
        constructed == 1
        delivered == 1

        when:
        RequestContextHolder.resetRequestAttributes()
        used.removeApplicationListener(proxy)

        then:
        !used.hasListener(event, { true })

        cleanup:
        RequestContextHolder.resetRequestAttributes()

        where:
        proxyKind | proxyTargetClass
        'JDK'     | false
        'CGLIB'   | true
    }

    void "a parent-context alias to a grandparent untyped FactoryBean does not eagerly construct during hasListener"() {
        given:
        def grandparent = new GenericApplicationContext()
        def factoryInitialized = 0
        def factoryDef = new RootBeanDefinition(UntypedSingletonListenerFactory, {
            factoryInitialized++
            new UntypedSingletonListenerFactory(newListener)
        } as Supplier)
        factoryDef.lazyInit = true
        grandparent.registerBeanDefinition('grandparentFactoryListener', factoryDef)
        grandparent.refresh()

        def parent = new GenericApplicationContext(grandparent)
        parent.registerAlias('grandparentFactoryListener', 'aliasedGrandparentListener')
        parent.refresh()

        context.beanFactory.parentBeanFactory = parent
        def used = startWith(GormApplicationEventMulticaster)
        used.addApplicationListenerBean('aliasedGrandparentListener')

        expect: 'hasListener resolves the intermediate context alias without initializing the factory or product'
        used.hasListener(event, { false })
        factoryInitialized == 0
        constructed == 0

        when: 'the event is published'
        used.multicastEvent(event)

        then: 'factory and singleton product are constructed once and receive the event'
        factoryInitialized == 1
        constructed == 1
        delivered == 1

        cleanup:
        parent.close()
        grandparent.close()
    }

    void "a parent-context alias to a grandparent request-scoped #proxyKind proxy does not resolve during hasListener"() {
        given:
        def grandparent = new GenericApplicationContext()
        grandparent.beanFactory.registerScope('request', new RequestScope())
        grandparent.refresh()
        def targetDef = new RootBeanDefinition(GenericPayloadListener, {
            constructed++
            new GenericPayloadListener(onDelivery)
        } as Supplier)
        targetDef.scope = 'request'
        def proxyHolder = ScopedProxyUtils.createScopedProxy(
                new BeanDefinitionHolder(targetDef, 'grandparentScopedListener'), grandparent, proxyTargetClass)
        grandparent.registerBeanDefinition(proxyHolder.beanName, proxyHolder.beanDefinition)

        def parent = new GenericApplicationContext(grandparent)
        parent.registerAlias('grandparentScopedListener', 'aliasedScopedListener')
        parent.refresh()

        context.beanFactory.parentBeanFactory = parent
        def used = startWith(GormApplicationEventMulticaster)
        used.addApplicationListenerBean('aliasedScopedListener')
        RequestContextHolder.resetRequestAttributes()

        expect: 'hasListener resolves the intermediate context alias without throwing ScopeNotActiveException'
        used.hasListener(event, { false })
        constructed == 0

        when: 'an event is published within an active request scope'
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()))
        used.multicastEvent(event)

        then:
        constructed == 1
        delivered == 1

        cleanup:
        RequestContextHolder.resetRequestAttributes()
        parent.close()
        grandparent.close()

        where:
        proxyKind | proxyTargetClass
        'JDK'     | false
        'CGLIB'   | true
    }

    private SimpleApplicationEventMulticaster startWith(Class<? extends SimpleApplicationEventMulticaster> type) {
        context.registerBean('applicationEventMulticaster', type)
        context.refresh()
        context.getBean('applicationEventMulticaster', type)
    }

    private void registerPrototype(String name, Class type, Closure<?> create) {
        context.registerBean(name, type, {
            constructed++
            create()
        } as Supplier, { it.scope = 'prototype' } as BeanDefinitionCustomizer)
    }

    private void publishIfReceived(SimpleApplicationEventMulticaster used) {
        if (!(used instanceof GormApplicationEventMulticaster) || used.hasListener(event, { true })) {
            used.multicastEvent(event)
        }
    }

    private Closure<?> getOnDelivery() {
        return { delivered++ }
    }

    private Closure<PayloadListener> getNewListener() {
        return {
            constructed++
            new PayloadListener(onDelivery)
        }
    }

    static class PayloadListener implements ApplicationListener<PayloadApplicationEvent<String>> {

        private final Closure<?> onDelivery

        PayloadListener(Closure<?> onDelivery) {
            this.onDelivery = onDelivery
        }

        @Override
        void onApplicationEvent(PayloadApplicationEvent<String> event) {
            onDelivery.call()
        }
    }

    static class SmartPayloadListener implements SmartApplicationListener {

        private final Closure<?> onDelivery

        SmartPayloadListener(Closure<?> onDelivery) {
            this.onDelivery = onDelivery
        }

        @Override
        boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
            PayloadApplicationEvent.isAssignableFrom(eventType)
        }

        @Override
        void onApplicationEvent(ApplicationEvent event) {
            onDelivery.call()
        }
    }

    static class GenericPayloadListener implements GenericApplicationListener {

        private final Closure<?> onDelivery

        GenericPayloadListener(Closure<?> onDelivery) {
            this.onDelivery = onDelivery
        }

        @Override
        boolean supportsEventType(ResolvableType eventType) {
            eventType.rawClass != null && PayloadApplicationEvent.isAssignableFrom(eventType.rawClass)
        }

        @Override
        void onApplicationEvent(ApplicationEvent event) {
            onDelivery.call()
        }
    }

    static class ListenerFactory implements FactoryBean<PayloadListener> {

        private final Closure<PayloadListener> newListener

        ListenerFactory(Closure<PayloadListener> newListener) {
            this.newListener = newListener
        }

        @Override
        PayloadListener getObject() {
            newListener.call()
        }

        @Override
        Class<?> getObjectType() {
            PayloadListener
        }

        @Override
        boolean isSingleton() {
            false
        }
    }

    static class UntypedListenerFactory extends ListenerFactory {

        UntypedListenerFactory(Closure<PayloadListener> newListener) {
            super(newListener)
        }

        @Override
        Class<?> getObjectType() {
            null
        }
    }

    static class UntypedSingletonListenerFactory implements FactoryBean {

        private final Closure<PayloadListener> newListener

        UntypedSingletonListenerFactory(Closure<PayloadListener> newListener) {
            this.newListener = newListener
        }

        @Override
        Object getObject() {
            newListener.call()
        }

        @Override
        Class<?> getObjectType() {
            null
        }

        @Override
        boolean isSingleton() {
            true
        }
    }

    static class ClosedListener implements ApplicationListener<ContextClosedEvent> {

        @Override
        void onApplicationEvent(ContextClosedEvent event) {
        }
    }

    static class AnnotatedListener {

        @EventListener
        void refreshed(ContextRefreshedEvent event) {
        }
    }
}
