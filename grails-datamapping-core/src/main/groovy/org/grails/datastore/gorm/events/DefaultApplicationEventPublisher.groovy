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

import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Predicate

import groovy.transform.CompileStatic

import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.PayloadApplicationEvent
import org.springframework.context.event.SmartApplicationListener

/**
 * Simple implementation that just iterates over a sequence of listeners
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@CompileStatic
class DefaultApplicationEventPublisher implements ConfigurableApplicationEventPublisher, ListenerAwareEventPublisher {

    // Copied on write: a datastore adds the listeners of a schema it adds at runtime, which can happen while an
    // event is being published on this thread or another one. A listener added then receives the next event.
    private final List<ApplicationListener> applicationListeners = new CopyOnWriteArrayList<>()

    private volatile Object listenerState = new Object()

    @Override
    void publishEvent(ApplicationEvent event) {
        dispatch(event)
    }

    @Override
    void publishEvent(Object event) {
        dispatch(new PayloadApplicationEvent<Object>(this, event))
    }

    private void dispatch(ApplicationEvent event) {
        for (listener in applicationListeners) {
            if (receives(listener, event)) {
                listener.onApplicationEvent(event)
            }
        }
    }

    private static boolean receives(ApplicationListener listener, ApplicationEvent event) {
        if (listener instanceof SmartApplicationListener) {
            SmartApplicationListener smartApplicationListener = (SmartApplicationListener) listener
            return smartApplicationListener.supportsEventType(event.getClass()) &&
                    smartApplicationListener.supportsSourceType(event.source.getClass())
        }
        return true
    }

    @Override
    void addApplicationListener(ApplicationListener<? extends ApplicationEvent> listener) {
        applicationListeners.add(listener)
        listenerState = new Object()
    }

    /**
     * A subclass may do more with an event than hand it to the listeners, so its listeners are reported as unknown.
     *
     * @since 10.0
     */
    @Override
    Object getListenerState() {
        getClass() == DefaultApplicationEventPublisher ? listenerState : null
    }

    /**
     * Tests the registered listeners without consulting their event or source filters, which may change between events.
     *
     * @since 10.0
     */
    boolean hasRegisteredListener(Predicate<? super ApplicationListener<?>> predicate) {
        for (listener in applicationListeners) {
            if (predicate.test((ApplicationListener<?>) listener)) {
                return true
            }
        }
        return false
    }

    /**
     * @since 10.0
     */
    @Override
    boolean hasListener(ApplicationEvent event, Predicate<? super ApplicationListener<?>> predicate) {
        for (listener in applicationListeners) {
            if (receives(listener, event) && predicate.test((ApplicationListener<?>) listener)) {
                return true
            }
        }
        return false
    }
}
