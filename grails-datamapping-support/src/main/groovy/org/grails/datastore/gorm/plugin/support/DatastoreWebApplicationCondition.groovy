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
package org.grails.datastore.gorm.plugin.support

import groovy.transform.CompileStatic

import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.context.annotation.Condition
import org.springframework.context.annotation.ConditionContext
import org.springframework.core.type.AnnotatedTypeMetadata
import org.springframework.util.ClassUtils

/**
 * Matches where a GORM datastore opens a session for each request of a web application: the context is a web
 * application context, or already has a {@code dispatcherServlet} bean definition, the test the datastores' Spring
 * initializers make before they register their open-session-in-view interceptor.
 *
 * @since 10.0
 */
@CompileStatic
class DatastoreWebApplicationCondition implements Condition {

    /** The bean definitions that make a context a web application before the context says so itself. */
    static final List<String> WEB_BEAN_NAMES = ['dispatcherServlet'].asImmutable()

    private static final String WEB_APPLICATION_CONTEXT_CLASS_NAME = 'org.springframework.web.context.WebApplicationContext'

    @Override
    boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        isWebApplication(context, WEB_BEAN_NAMES)
    }

    /**
     * Whether the context of the condition is a web application: it has a bean definition of one of the names, or it
     * is a web application context.
     *
     * @param context the context of the condition
     * @param webBeanNames the names of the bean definitions that make the context a web application
     * @return whether it is a web application
     */
    static boolean isWebApplication(ConditionContext context, Collection<String> webBeanNames) {
        BeanDefinitionRegistry registry = context.registry
        if (webBeanNames.any { String name -> registry.containsBeanDefinition(name) }) {
            return true
        }
        ClassLoader classLoader = context.classLoader ?: DatastoreWebApplicationCondition.classLoader
        if (!ClassUtils.isPresent(WEB_APPLICATION_CONTEXT_CLASS_NAME, classLoader)) {
            return false
        }
        Class<?> webApplicationContext = ClassUtils.resolveClassName(WEB_APPLICATION_CONTEXT_CLASS_NAME, classLoader)
        webApplicationContext.isInstance(context.resourceLoader) || webApplicationContext.isInstance(registry)
    }
}
