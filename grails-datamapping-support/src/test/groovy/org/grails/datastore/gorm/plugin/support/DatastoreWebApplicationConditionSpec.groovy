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

import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.GenericApplicationContext
import org.springframework.web.context.support.GenericWebApplicationContext

import spock.lang.Specification
import spock.lang.Unroll

/**
 * The condition on which a GORM datastore registers its open-session-in-view interceptor: a web application context,
 * or a context that already has a {@code dispatcherServlet} bean definition.
 */
class DatastoreWebApplicationConditionSpec extends Specification {

    @Unroll
    void 'a #contextType with a dispatcherServlet definition #withDispatcherServlet is a web application: #expected'() {
        given:
        GenericApplicationContext context = web ? new GenericWebApplicationContext() : new GenericApplicationContext()
        if (withDispatcherServlet) {
            context.registerBeanDefinition('dispatcherServlet', new RootBeanDefinition(Object))
        }
        new AnnotatedBeanDefinitionReader(context).register(WebOnlyConfiguration)

        when:
        context.refresh()

        then:
        context.containsBean('webOnly') == expected

        cleanup:
        context.close()

        where:
        web   | withDispatcherServlet || expected
        false | false                 || false
        false | true                  || true
        true  | false                 || true
        true  | true                  || true

        contextType = web ? 'web application context' : 'plain context'
    }
}

@Configuration(proxyBeanMethods = false)
class WebOnlyConfiguration {

    @Bean
    @Conditional(DatastoreWebApplicationCondition)
    String webOnly() {
        'webOnly'
    }
}
