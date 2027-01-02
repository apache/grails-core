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
package grails.boot.config;

/**
 * Decides whether the {@code @EventListener} methods of a bean are registered, in an application that turns on
 * {@link grails.config.Settings#SPRING_EVENT_LISTENERS_PRE_CHECK grails.spring.eventListeners.preCheck}.
 *
 * <p>Declare an implementation as a bean of the application context, as an application or a plugin declares any
 * other. With the setting on, the application looks for {@code @EventListener} methods only on the beans whose
 * class, superclasses or interfaces declare a method carrying {@code @EventListener}, or an annotation meta-annotated
 * with it, and asks the filters about those beans only: a bean whose class declares no such method has no listener
 * to register, whatever the filters say.</p>
 *
 * <p>The filters are asked one after the other, in the order {@link org.springframework.core.Ordered} and
 * {@link org.springframework.core.annotation.Order} give them. The first is given what
 * {@link grails.config.Settings#SPRING_EVENT_LISTENERS_EXCLUDED_ARTEFACT_TYPES
 * grails.spring.eventListeners.excludedArtefactTypes} decided for the bean, each one after it what the one before it
 * returned, and what the last one returns is final. A filter can therefore exclude a bean the setting leaves in, or
 * include one the setting excludes, such as the controller a filter returns {@code true} for. The methods of a bean
 * that is excluded are not registered, and the application logs a warning that names them.</p>
 *
 * <p>Without the setting, Spring registers the listeners of every bean and the filters are not asked.</p>
 *
 * @since 10.0
 */
@FunctionalInterface
public interface EventListenerBeanFilter {

    /**
     * Decides whether the {@code @EventListener} methods of a bean are registered.
     *
     * @param beanName the name of the bean
     * @param beanClass the class of the bean, or of the object a proxy stands for, that declares the methods
     * @param included whether the methods are registered, as the setting and the filters asked before this one
     *                 decided
     * @return whether the methods are registered
     */
    boolean include(String beanName, Class<?> beanClass, boolean included);
}
