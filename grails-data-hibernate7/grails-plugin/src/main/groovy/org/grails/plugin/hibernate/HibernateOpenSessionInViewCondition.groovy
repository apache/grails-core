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
package org.grails.plugin.hibernate

import groovy.transform.CompileStatic

import org.springframework.beans.factory.config.SingletonBeanRegistry
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.core.env.PropertyResolver
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.util.ClassUtils

/**
 * Matches where the datastore opens a session for each request of a web application: {@code hibernate.osiv.enabled}
 * is not {@code false}, and the context is a web application context, or already has a {@code dispatcherServlet} or
 * {@code grailsControllerHelper} bean definition.
 *
 * <p>The setting is read from the configuration of the {@link HibernateDatastoreSetup} singleton, when one is
 * registered, and otherwise from the environment.</p>
 */
@CompileStatic
class HibernateOpenSessionInViewCondition implements Condition {

    static final String ENABLED_PROPERTY = 'hibernate.osiv.enabled'

    /** Whether the interceptor opens the session of a data source only when the request first uses it. */
    static final String LAZY_PROPERTY = 'hibernate.osiv.lazy'

    private static final String WEB_APPLICATION_CONTEXT_CLASS_NAME = 'org.springframework.web.context.WebApplicationContext'
    private static final List<String> WEB_BEAN_NAMES = ['dispatcherServlet', 'grailsControllerHelper'].asImmutable()

    @Override
    boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        enabled(context) && isWebApplication(context)
    }

    private static boolean enabled(ConditionContext context) {
        PropertyResolver configuration = context.environment
        BeanDefinitionRegistry registry = context.registry
        Object setup = registry instanceof SingletonBeanRegistry ?
                ((SingletonBeanRegistry) registry).getSingleton(HibernateDatastoreSetup.BEAN_NAME) : null
        if (setup instanceof HibernateDatastoreSetup && ((HibernateDatastoreSetup) setup).configuration != null) {
            configuration = ((HibernateDatastoreSetup) setup).configuration
        }
        configuration.getProperty(ENABLED_PROPERTY, Boolean, true)
    }

    private static boolean isWebApplication(ConditionContext context) {
        BeanDefinitionRegistry registry = context.registry
        if (WEB_BEAN_NAMES.any { String name -> registry.containsBeanDefinition(name) }) {
            return true
        }
        ClassLoader classLoader = context.classLoader ?: HibernateOpenSessionInViewCondition.classLoader
        if (!ClassUtils.isPresent(WEB_APPLICATION_CONTEXT_CLASS_NAME, classLoader)) {
            return false
        }
        Class<?> webApplicationContext = ClassUtils.resolveClassName(WEB_APPLICATION_CONTEXT_CLASS_NAME, classLoader)
        webApplicationContext.isInstance(context.resourceLoader) || webApplicationContext.isInstance(registry)
    }
}
