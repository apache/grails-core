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
package org.grails.datastore.gorm.events;

import java.util.function.Predicate;

import org.jspecify.annotations.Nullable;

import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.core.ResolvableType;

/**
 * Spring's {@link SimpleApplicationEventMulticaster}, which in addition tells GORM which listeners receive an event.
 * Events are delivered exactly as the Spring class delivers them.
 * <p>
 * Registered as the {@code applicationEventMulticaster} bean, it lets GORM skip persistence load events that nothing in
 * the application would receive. Every way of adding or removing a listener goes through the multicaster, so a listener
 * added at any time receives the events published after that.
 *
 * @since 10.0
 */
public class GormApplicationEventMulticaster extends SimpleApplicationEventMulticaster {

    private volatile Object listenerState = new Object();

    // A context only delivers events through the multicaster it initialized. One created afterwards, from a bean
    // definition registered into a running context, never delivers any, and does not know the context's listeners.
    private volatile boolean delivering;

    /**
     * @return a token that is replaced whenever a listener is added or removed, or {@code null} while this multicaster
     *         has not delivered an event, as it may then not be the one the context uses
     */
    @Nullable
    public Object getListenerState() {
        return this.delivering ? this.listenerState : null;
    }

    @Override
    public void multicastEvent(ApplicationEvent event, @Nullable ResolvableType eventType) {
        if (!this.delivering) {
            this.delivering = true;
        }
        super.multicastEvent(event, eventType);
    }

    /**
     * @param event an event of the type and source that would be published; it is not delivered to any listener
     * @param predicate tested against the listeners that would receive the event
     * @return whether any of them matches
     */
    public boolean hasListener(ApplicationEvent event, Predicate<? super ApplicationListener<?>> predicate) {
        for (ApplicationListener<?> listener : getApplicationListeners(event, ResolvableType.forInstance(event))) {
            if (predicate.test(listener)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void addApplicationListener(ApplicationListener<?> listener) {
        super.addApplicationListener(listener);
        listenersChanged();
    }

    @Override
    public void addApplicationListenerBean(String listenerBeanName) {
        super.addApplicationListenerBean(listenerBeanName);
        listenersChanged();
    }

    @Override
    public void removeApplicationListener(ApplicationListener<?> listener) {
        super.removeApplicationListener(listener);
        listenersChanged();
    }

    @Override
    public void removeApplicationListenerBean(String listenerBeanName) {
        super.removeApplicationListenerBean(listenerBeanName);
        listenersChanged();
    }

    @Override
    public void removeApplicationListeners(Predicate<ApplicationListener<?>> predicate) {
        super.removeApplicationListeners(predicate);
        listenersChanged();
    }

    @Override
    public void removeApplicationListenerBeans(Predicate<String> predicate) {
        super.removeApplicationListenerBeans(predicate);
        listenersChanged();
    }

    @Override
    public void removeAllListeners() {
        super.removeAllListeners();
        listenersChanged();
    }

    private void listenersChanged() {
        this.listenerState = new Object();
    }
}
