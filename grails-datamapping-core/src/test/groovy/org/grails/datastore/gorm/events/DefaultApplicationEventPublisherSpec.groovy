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

import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.PayloadApplicationEvent
import org.springframework.context.event.SmartApplicationListener

class DefaultApplicationEventPublisherSpec extends Specification {

    DefaultApplicationEventPublisher publisher = new DefaultApplicationEventPublisher()

    void "publishEvent(ApplicationEvent) does nothing when no listeners are registered"() {
        given:
        ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
        publisher.publishEvent(event)

        then:
        noExceptionThrown()
    }

    void "publishEvent(Object) does nothing when no listeners are registered"() {
        when:
        publisher.publishEvent('a plain payload')

        then:
        noExceptionThrown()
    }

    void "publishEvent notifies a plain ApplicationListener regardless of event or source type"() {
        given:
        ApplicationListener listener = Mock(ApplicationListener)
        publisher.addApplicationListener(listener)
        ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
        publisher.publishEvent(event)

        then:
        1 * listener.onApplicationEvent(event)
    }

    void "publishEvent notifies every registered listener in order"() {
        given:
        ApplicationListener first = Mock(ApplicationListener)
        ApplicationListener second = Mock(ApplicationListener)
        publisher.addApplicationListener(first)
        publisher.addApplicationListener(second)
        ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
        publisher.publishEvent(event)

        then:
        1 * first.onApplicationEvent(event)
        1 * second.onApplicationEvent(event)
    }

    void "publishEvent notifies a SmartApplicationListener when it supports both the event type and source type"() {
        given:
        SmartApplicationListener listener = Mock(SmartApplicationListener) {
            supportsEventType(_) >> true
            supportsSourceType(_) >> true
        }
        publisher.addApplicationListener(listener)
        ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
        publisher.publishEvent(event)

        then:
        1 * listener.onApplicationEvent(event)
    }

    void "publishEvent skips a SmartApplicationListener that does not support the event type"() {
        given:
        SmartApplicationListener listener = Mock(SmartApplicationListener) {
            supportsEventType(_) >> false
        }
        publisher.addApplicationListener(listener)
        ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
        publisher.publishEvent(event)

        then:
        0 * listener.onApplicationEvent(_)
    }

    void "publishEvent skips a SmartApplicationListener that supports the event type but not the source type"() {
        given:
        SmartApplicationListener listener = Mock(SmartApplicationListener) {
            supportsEventType(_) >> true
            supportsSourceType(_) >> false
        }
        publisher.addApplicationListener(listener)
        ApplicationEvent event = new PayloadApplicationEvent<>(this, 'payload')

        when:
        publisher.publishEvent(event)

        then:
        0 * listener.onApplicationEvent(_)
    }

    void "publishEvent(Object) wraps the payload in a PayloadApplicationEvent sourced from the publisher itself"() {
        given:
        ApplicationListener listener = Mock(ApplicationListener)
        publisher.addApplicationListener(listener)

        when:
        publisher.publishEvent('a plain payload')

        then:
        1 * listener.onApplicationEvent({ ApplicationEvent e ->
            e instanceof PayloadApplicationEvent &&
                    e.source.is(publisher) &&
                    e.payload == 'a plain payload'
        })
    }

    void "publishEvent(Object) applies the same SmartApplicationListener filtering as publishEvent(ApplicationEvent)"() {
        given:
        SmartApplicationListener supported = Mock(SmartApplicationListener) {
            supportsEventType(_) >> true
            supportsSourceType(_) >> true
        }
        SmartApplicationListener unsupported = Mock(SmartApplicationListener) {
            supportsEventType(_) >> false
        }
        publisher.addApplicationListener(supported)
        publisher.addApplicationListener(unsupported)

        when:
        publisher.publishEvent('a plain payload')

        then:
        1 * supported.onApplicationEvent(_)
        0 * unsupported.onApplicationEvent(_)
    }

    void 'a listener can add another listener while an event is published'() {
        given: 'a listener that adds one, as a datastore that adds a schema while it saves does'
        List<String> received = []
        ApplicationListener<ApplicationEvent> added = { ApplicationEvent event -> received << "added:${event.source}".toString() } as ApplicationListener<ApplicationEvent>
        publisher.addApplicationListener({ ApplicationEvent event ->
            received << "adding:${event.source}".toString()
            if (event.source == 'first') {
                publisher.addApplicationListener(added)
            }
        } as ApplicationListener<ApplicationEvent>)

        when:
        publisher.publishEvent(new TestEvent('first'))
        publisher.publishEvent(new TestEvent('second'))

        then: 'the added listener receives the events published after it was added'
        received == ['adding:first', 'adding:second', 'added:second']
    }

    static class TestEvent extends ApplicationEvent {

        TestEvent(Object source) {
            super(source)
        }
    }

    void "hasListener only considers the listeners that would receive the event"() {
        given:
        def event = new PayloadApplicationEvent<>(this, 'payload')
        SmartApplicationListener wrongType = Mock(SmartApplicationListener) {
            supportsEventType(_) >> false
        }
        SmartApplicationListener wrongSource = Mock(SmartApplicationListener) {
            supportsEventType(_) >> true
            supportsSourceType(_) >> false
        }

        when:
        publisher.addApplicationListener(wrongType)
        publisher.addApplicationListener(wrongSource)

        then:
        !publisher.hasListener(event, { true })

        when:
        ApplicationListener plain = Mock(ApplicationListener)
        publisher.addApplicationListener(plain)

        then:
        publisher.hasListener(event, { it.is(plain) })
        !publisher.hasListener(event, { false })
    }

    void 'registered listeners include smart listeners regardless of their current eligibility'() {
        given:
        SmartApplicationListener listener = Mock(SmartApplicationListener)

        expect:
        !publisher.hasRegisteredListener { true }

        when:
        publisher.addApplicationListener(listener)

        then:
        publisher.hasRegisteredListener { it.is(listener) }
        !publisher.hasRegisteredListener { false }
        0 * listener.supportsEventType(_)
        0 * listener.supportsSourceType(_)
    }

    void "the listener state changes when a listener is added"() {
        given:
        def state = publisher.listenerState

        expect:
        state != null
        publisher.listenerState.is(state)

        when:
        publisher.addApplicationListener(Mock(ApplicationListener))

        then:
        !publisher.listenerState.is(state)
    }

    void "the listeners of a subclass are unknown, as it may do more with an event"() {
        expect:
        new DefaultApplicationEventPublisher() {}.listenerState == null
    }
}
