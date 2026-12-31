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

import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationContext
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.PayloadApplicationEvent
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.context.support.GenericApplicationContext
import spock.lang.Specification

/**
 * Covers the publisher being built by the container rather than handed a context, which is what
 * lets a datastore reference it as a bean definition instead of an already-constructed object,
 * and that every operation is delegated to whichever context it ends up holding.
 */
class ConfigurableApplicationContextEventPublisherSpec extends Specification {

    GenericApplicationContext context = new GenericApplicationContext()

    void cleanup() {
        if (context.active) {
            context.close()
        }
    }

    void 'the container supplies the context to a publisher built without one'() {
        given:
            context.registerBean('grailsDatastoreEventPublisher', ConfigurableApplicationContextEventPublisher)

        when:
            context.refresh()
            def publisher = context.getBean('grailsDatastoreEventPublisher',
                    ConfigurableApplicationContextEventPublisher)

        then: 'nothing passed the context in, so only the container callback can have set it'
            publisher.applicationContext.is(context)
    }

    void 'a publisher built that way still delivers events and listeners'() {
        given:
            context.registerBean('grailsDatastoreEventPublisher', ConfigurableApplicationContextEventPublisher)
            context.refresh()
            def publisher = context.getBean('grailsDatastoreEventPublisher',
                    ConfigurableApplicationContextEventPublisher)
            def received = []

        when:
            publisher.addApplicationListener({ event -> received << event } as ApplicationListener)
            def event = new ContextRefreshedEvent(context)
            publisher.publishEvent(event)

        then:
            received == [event]
    }

    void 'the constructor taking a context keeps working'() {
        given: 'the form callers outside the container still use'
            context.refresh()

        when:
            def publisher = new ConfigurableApplicationContextEventPublisher(context)

        then:
            publisher.applicationContext.is(context)
    }

    void 'a context that cannot be configured is declined rather than thrown out of the callback'() {
        given: 'setApplicationContext is the container calling in, so what it throws comes out of ' +
                'the container rather than out of anything this was asked to do'
            def publisher = new ConfigurableApplicationContextEventPublisher()

        when:
            publisher.setApplicationContext(Mock(ApplicationContext))

        then:
            noExceptionThrown()

        and: 'and nothing was taken from it'
            publisher.applicationContext == null
    }

    void 'a publisher that was never given a context says so rather than failing as a null'() {
        given: 'which is what happens where the bean was registered in a plain bean factory: the ' +
                'callback that completes it is applied by a context, so it never runs'
            def publisher = new ConfigurableApplicationContextEventPublisher()

        when:
            publisher.publishEvent(new ContextRefreshedEvent(context))

        then: 'rather than a NullPointerException from inside GORM saying nothing about why'
            IllegalStateException e = thrown()
            e.message.contains('ConfigurableApplicationContext')

        when:
            publisher.addApplicationListener({ event -> } as ApplicationListener)

        then:
            thrown(IllegalStateException)
    }

    void 'addApplicationListener delegates to the wrapped ApplicationContext'() {
        given:
            ConfigurableApplicationContext wrapped = Mock(ConfigurableApplicationContext)
            def publisher = new ConfigurableApplicationContextEventPublisher(wrapped)
            ApplicationListener listener = Mock(ApplicationListener)

        when:
            publisher.addApplicationListener(listener)

        then:
            1 * wrapped.addApplicationListener(listener)
    }

    void 'publishEvent(ApplicationEvent) delegates to the wrapped ApplicationContext'() {
        given:
            ConfigurableApplicationContext wrapped = Mock(ConfigurableApplicationContext)
            def publisher = new ConfigurableApplicationContextEventPublisher(wrapped)
            ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
            publisher.publishEvent(event)

        then:
            1 * wrapped.publishEvent(event)
    }

    void 'publishEvent(Object) delegates to the wrapped ApplicationContext as a plain payload'() {
        given:
            ConfigurableApplicationContext wrapped = Mock(ConfigurableApplicationContext)
            def publisher = new ConfigurableApplicationContextEventPublisher(wrapped)
            Object payload = 'a plain payload'

        when:
            publisher.publishEvent(payload)

        then:
            1 * wrapped.publishEvent(payload)
    }

    void 'the listeners are known when the context delivers events through the GORM multicaster'() {
        given:
            context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster)
            context.refresh()
            def publisher = new ConfigurableApplicationContextEventPublisher(context)
            def event = new PayloadApplicationEvent<>(this, 'payload')
            ApplicationListener listener = { received -> } as ApplicationListener

        expect:
            publisher.listenerState != null
            !publisher.hasListener(event, { it.is(listener) })

        when:
            def before = publisher.listenerState
            publisher.addApplicationListener(listener)

        then:
            !publisher.listenerState.is(before)
            publisher.hasListener(event, { it.is(listener) })
    }

    void 'the listeners are unknown when the multicaster is defined after the context started'() {
        given:
            context.refresh()
            context.registerBeanDefinition('applicationEventMulticaster',
                    new RootBeanDefinition(GormApplicationEventMulticaster))
            context.getBean('applicationEventMulticaster')

        expect:
            new ConfigurableApplicationContextEventPublisher(context).listenerState == null
    }

    void 'the listeners are unknown with another multicaster'() {
        given:
            context.refresh()
            def publisher = new ConfigurableApplicationContextEventPublisher(context)

        expect:
            publisher.listenerState == null
            publisher.hasListener(new PayloadApplicationEvent<>(this, 'payload'), { false })
    }

    void 'the listeners are unknown before the context is refreshed and after it is closed'() {
        given:
            context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster)
            def publisher = new ConfigurableApplicationContextEventPublisher(context)

        expect:
            publisher.listenerState == null

        when:
            context.refresh()
            context.close()

        then:
            publisher.listenerState == null
    }

    void 'the listeners are unknown in a context whose parent receives its events too'() {
        given:
            def parent = new GenericApplicationContext()
            parent.refresh()
            context.parent = parent
            context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster)
            context.refresh()

        expect:
            new ConfigurableApplicationContextEventPublisher(context).listenerState == null

        cleanup:
            parent.close()
    }

    void 'the listeners of a subclass are unknown, as it may do more with an event'() {
        given:
            context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster)
            context.refresh()

        expect:
            new ConfigurableApplicationContextEventPublisher(context) {}.listenerState == null
    }
}
