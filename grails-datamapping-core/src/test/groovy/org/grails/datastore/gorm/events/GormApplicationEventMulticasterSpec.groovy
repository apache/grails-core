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

import spock.lang.Specification

import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.ApplicationListener
import org.springframework.context.PayloadApplicationEvent
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.context.event.EventListener

class GormApplicationEventMulticasterSpec extends Specification {

    GormApplicationEventMulticaster multicaster = new GormApplicationEventMulticaster()

    def event = new PayloadApplicationEvent<>(this, 'payload')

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
        def context = new AnnotationConfigApplicationContext()
        context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster)
        context.registerBean('lazyListener', ClosedListener, { it.lazyInit = true } as BeanDefinitionCustomizer)
        context.registerBean(AnnotatedListener)
        context.refresh()
        def contextMulticaster = context.getBean('applicationEventMulticaster', GormApplicationEventMulticaster)

        expect:
        contextMulticaster.hasListener(new ContextClosedEvent(context), { it instanceof ClosedListener })
        contextMulticaster.hasListener(new ContextRefreshedEvent(context), { true })
        !contextMulticaster.hasListener(event, { true })

        cleanup:
        context.close()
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
