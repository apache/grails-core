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

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Predicate;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.event.SmartApplicationListener;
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

    // The names Spring holds privately. They may briefly include a bean that Spring does not have yet or any more, but
    // never miss one it has.
    private final Set<String> listenerBeanNames = new CopyOnWriteArraySet<>();

    private final Object listenerBeansMonitor = new Object();

    @Nullable
    private volatile BeanFactory beanFactory;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        super.setBeanFactory(beanFactory);
        this.beanFactory = beanFactory;
    }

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
     * A listener bean that is not a singleton, such as a prototype, is created for each event it receives. It is not
     * created to answer this: when there may be one for the event, the answer is {@code true} without testing any
     * listener, so that the event is published and creates the bean once.
     *
     * @param event an event of the type and source that would be published; it is not delivered to any listener
     * @param predicate tested against the listeners that would receive the event
     * @return whether any of them matches, or may match as it is a bean that would have to be created
     */
    public boolean hasListener(ApplicationEvent event, Predicate<? super ApplicationListener<?>> predicate) {
        ResolvableType eventType = ResolvableType.forInstance(event);
        if (mayCreateListener(eventType)) {
            return true;
        }
        for (ApplicationListener<?> listener : getApplicationListeners(event, eventType)) {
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
        synchronized (this.listenerBeansMonitor) {
            this.listenerBeanNames.add(listenerBeanName);
            super.addApplicationListenerBean(listenerBeanName);
        }
        listenersChanged();
    }

    @Override
    public void removeApplicationListener(ApplicationListener<?> listener) {
        super.removeApplicationListener(listener);
        listenersChanged();
    }

    @Override
    public void removeApplicationListenerBean(String listenerBeanName) {
        synchronized (this.listenerBeansMonitor) {
            super.removeApplicationListenerBean(listenerBeanName);
            this.listenerBeanNames.remove(listenerBeanName);
        }
        listenersChanged();
    }

    @Override
    public void removeApplicationListeners(Predicate<ApplicationListener<?>> predicate) {
        super.removeApplicationListeners(predicate);
        listenersChanged();
    }

    @Override
    public void removeApplicationListenerBeans(Predicate<String> predicate) {
        synchronized (this.listenerBeansMonitor) {
            Set<String> removed = new HashSet<>();
            super.removeApplicationListenerBeans(listenerBeanName -> {
                boolean remove = predicate.test(listenerBeanName);
                if (remove) {
                    removed.add(listenerBeanName);
                }
                return remove;
            });
            this.listenerBeanNames.removeAll(removed);
        }
        listenersChanged();
    }

    @Override
    public void removeAllListeners() {
        synchronized (this.listenerBeansMonitor) {
            super.removeAllListeners();
            this.listenerBeanNames.clear();
        }
        listenersChanged();
    }

    /**
     * Whether looking up the listeners of an event would create one that is not kept. Decided by the types of the
     * listener beans, without creating any listener.
     */
    private boolean mayCreateListener(ResolvableType eventType) {
        BeanFactory factory = this.beanFactory;
        if (factory == null) {
            return false;
        }
        for (String listenerBeanName : this.listenerBeanNames) {
            try {
                if (maySupportEvent(factory.getType(listenerBeanName, false), eventType) &&
                        !factory.isSingleton(listenerBeanName)) {
                    return true;
                }
            } catch (NoSuchBeanDefinitionException ex) {
                // Spring skips a listener bean that is no longer defined too
            }
        }
        return false;
    }

    private boolean maySupportEvent(@Nullable Class<?> listenerType, ResolvableType eventType) {
        // These can only be decided with an instance: the type is unknown when a factory bean does not declare it, and
        // the last two declare the events they support with a method
        return listenerType == null ||
                GenericApplicationListener.class.isAssignableFrom(listenerType) ||
                SmartApplicationListener.class.isAssignableFrom(listenerType) ||
                supportsEvent(listenerType, eventType);
    }

    private void listenersChanged() {
        this.listenerState = new Object();
    }
}
