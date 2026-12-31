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

import org.springframework.aop.scope.ScopedObject;
import org.springframework.aop.scope.ScopedProxyFactoryBean;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.HierarchicalBeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.core.ResolvableType;
import org.springframework.core.SimpleAliasRegistry;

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

    // Scoped proxies registered directly as listener instances rather than by bean name.
    private final Set<ApplicationListener<?>> scopedListeners = new CopyOnWriteArraySet<>();

    private final Object listenersMonitor = new Object();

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
     * A listener bean that is not a singleton, such as a prototype, is created for each event it receives, and a
     * scoped proxy or factory bean of unknown type cannot be inspected without resolving its target or initializing
     * the factory. None of them is resolved to answer this: when there may be one for the event, the answer is
     * {@code true} without testing any listener, so that the event is published and resolves the bean once.
     *
     * @param event an event of the type and source that would be published; it is not delivered to any listener
     * @param predicate tested against the listeners that would receive the event
     * @return whether any of them matches, or may match as it is a bean that would have to be created or resolved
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
        if (listener instanceof ScopedObject) {
            synchronized (this.listenersMonitor) {
                this.scopedListeners.add(listener);
                super.addApplicationListener(listener);
            }
        } else {
            super.addApplicationListener(listener);
        }
        listenersChanged();
    }

    @Override
    public void addApplicationListenerBean(String listenerBeanName) {
        synchronized (this.listenersMonitor) {
            this.listenerBeanNames.add(listenerBeanName);
            super.addApplicationListenerBean(listenerBeanName);
        }
        listenersChanged();
    }

    @Override
    public void removeApplicationListener(ApplicationListener<?> listener) {
        if (listener instanceof ScopedObject) {
            synchronized (this.listenersMonitor) {
                super.removeApplicationListener(listener);
                this.scopedListeners.remove(listener);
            }
        } else {
            super.removeApplicationListener(listener);
        }
        listenersChanged();
    }

    @Override
    public void removeApplicationListenerBean(String listenerBeanName) {
        synchronized (this.listenersMonitor) {
            super.removeApplicationListenerBean(listenerBeanName);
            this.listenerBeanNames.remove(listenerBeanName);
        }
        listenersChanged();
    }

    @Override
    public void removeApplicationListeners(Predicate<ApplicationListener<?>> predicate) {
        synchronized (this.listenersMonitor) {
            Set<ApplicationListener<?>> removed = new HashSet<>();
            super.removeApplicationListeners(listener -> {
                boolean remove = predicate.test(listener);
                if (remove && listener instanceof ScopedObject) {
                    removed.add(listener);
                }
                return remove;
            });
            this.scopedListeners.removeAll(removed);
        }
        listenersChanged();
    }

    @Override
    public void removeApplicationListenerBeans(Predicate<String> predicate) {
        synchronized (this.listenersMonitor) {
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
        synchronized (this.listenersMonitor) {
            super.removeAllListeners();
            this.listenerBeanNames.clear();
            this.scopedListeners.clear();
        }
        listenersChanged();
    }

    /**
     * Whether looking up the listeners of an event would create one that is not kept, eagerly initialize a factory
     * bean of unknown type, or resolve a scoped proxy target. Decided without instantiating any listener or factory.
     */
    private boolean mayCreateListener(ResolvableType eventType) {
        for (ApplicationListener<?> listener : this.scopedListeners) {
            if (maySupportEvent(listener.getClass(), eventType)) {
                return true;
            }
        }
        BeanFactory factory = this.beanFactory;
        if (factory == null) {
            return false;
        }
        for (String listenerBeanName : this.listenerBeanNames) {
            try {
                if (mayCreateListener(factory, listenerBeanName, eventType)) {
                    return true;
                }
            } catch (NoSuchBeanDefinitionException ex) {
                // Spring skips a listener bean that is no longer defined too
            }
        }
        return false;
    }

    private boolean mayCreateListener(BeanFactory factory, String listenerBeanName, ResolvableType eventType) {
        // Walk the hierarchy ourselves so parent lookups still pass allowFactoryBeanInit = false;
        // AbstractBeanFactory.getType(name, false) delegates to parent.getType(name), which allows eager init.
        BeanFactory targetFactory = unwrapBeanFactory(factory);
        String targetBeanName = listenerBeanName;
        while (targetFactory instanceof HierarchicalBeanFactory hierarchical &&
                !hierarchical.containsLocalBean(targetBeanName)) {
            BeanFactory parent = hierarchical.getParentBeanFactory();
            if (parent == null) {
                break;
            }
            if (!(targetFactory instanceof SimpleAliasRegistry)) {
                return true;
            }
            targetBeanName = originalBeanName(targetFactory, targetBeanName);
            targetFactory = unwrapBeanFactory(parent);
        }

        // Check the type before isSingleton(): calling isSingleton() on an unresolved FactoryBean initializes it,
        // and a singleton product of unknown type would then be eagerly constructed by getApplicationListeners().
        Class<?> listenerType = targetFactory.getType(targetBeanName, false);
        if (listenerType == null || listenerType == Object.class) {
            return true;
        }
        if (!maySupportEvent(listenerType, eventType)) {
            return false;
        }
        return isScopedProxy(targetFactory, targetBeanName, listenerType) ||
                !targetFactory.isSingleton(targetBeanName);
    }

    private boolean isScopedProxy(BeanFactory factory, String beanName, Class<?> listenerType) {
        if (BeanFactoryUtils.isFactoryDereference(beanName)) {
            return false;
        }
        if (ScopedObject.class.isAssignableFrom(listenerType)) {
            return true;
        }
        String canonicalName = canonicalBeanName(factory, beanName);
        if (factory instanceof ConfigurableBeanFactory configurableFactory) {
            try {
                BeanDefinition beanDefinition = configurableFactory.getMergedBeanDefinition(canonicalName);
                if (ScopedProxyFactoryBean.class.getName().equals(beanDefinition.getBeanClassName())) {
                    return true;
                }
                if (beanDefinition instanceof AbstractBeanDefinition abstractBeanDefinition &&
                        abstractBeanDefinition.hasBeanClass() &&
                        ScopedProxyFactoryBean.class.isAssignableFrom(abstractBeanDefinition.getBeanClass())) {
                    return true;
                }
            } catch (NoSuchBeanDefinitionException ex) {
                // Programmatically registered singleton without a bean definition
            }
        }
        return !ScopedProxyUtils.isScopedTarget(canonicalName) &&
                factory.containsBean(ScopedProxyUtils.getTargetBeanName(canonicalName));
    }

    private static BeanFactory unwrapBeanFactory(BeanFactory factory) {
        if (factory instanceof ConfigurableApplicationContext configurableContext) {
            try {
                return configurableContext.getBeanFactory();
            } catch (IllegalStateException ex) {
                return factory;
            }
        }
        return factory;
    }

    private static String canonicalBeanName(BeanFactory factory, String beanName) {
        String transformed = BeanFactoryUtils.transformedBeanName(beanName);
        if (factory instanceof SimpleAliasRegistry aliasRegistry) {
            return aliasRegistry.canonicalName(transformed);
        }
        return transformed;
    }

    private static String originalBeanName(BeanFactory factory, String beanName) {
        String canonical = canonicalBeanName(factory, beanName);
        if (!beanName.isEmpty() && beanName.charAt(0) == BeanFactory.FACTORY_BEAN_PREFIX_CHAR) {
            return BeanFactory.FACTORY_BEAN_PREFIX + canonical;
        }
        return canonical;
    }

    private boolean maySupportEvent(Class<?> listenerType, ResolvableType eventType) {
        // The first two declare the events they support with a method, so they can only be decided with an instance
        return GenericApplicationListener.class.isAssignableFrom(listenerType) ||
                SmartApplicationListener.class.isAssignableFrom(listenerType) ||
                supportsEvent(listenerType, eventType);
    }

    private void listenersChanged() {
        this.listenerState = new Object();
    }
}
