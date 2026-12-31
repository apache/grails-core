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

import org.springframework.beans.factory.FactoryBean
import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.PayloadApplicationEvent
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.context.event.EventListener
import org.springframework.context.event.SimpleApplicationEventMulticaster
import org.springframework.context.event.SmartApplicationListener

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
