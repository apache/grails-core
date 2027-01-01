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

import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

import grails.persistence.support.PersistenceContextInterceptor
import org.grails.datastore.gorm.support.AggregatePersistenceContextInterceptor

import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * The persistence interceptors the aggregator gathers may be declared by {@code @Bean} methods, whose definitions
 * name no bean class but the configuration class and the method that make them.
 */
class PersistenceContextInterceptorAggregatorSpec extends Specification {

    @AutoCleanup
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()

    void 'persistence interceptors @Bean methods declare are aggregated under persistenceInterceptor'() {
        given:
        context.registerBean('persistenceContextInterceptorAggregator', PersistenceContextInterceptorAggregator)
        context.register(BeanMethodPersistenceInterceptors)

        when:
        context.refresh()
        def interceptor = context.getBean('persistenceInterceptor')

        then: 'one aggregate takes the name, made of the interceptors the @Bean methods make'
        interceptor instanceof AggregatePersistenceContextInterceptor
        interceptor.@interceptors*.name == ['hibernate', 'mongo']

        and: 'the interceptors are no longer beans of their own'
        !context.containsBeanDefinition('mongoPersistenceInterceptor')
        context.getBeansOfType(PersistenceContextInterceptor).keySet() == ['persistenceInterceptor'] as Set
    }
}

@Configuration(proxyBeanMethods = false)
class BeanMethodPersistenceInterceptors {

    @Bean
    NamedPersistenceContextInterceptor persistenceInterceptor() {
        new NamedPersistenceContextInterceptor('hibernate')
    }

    @Bean
    NamedPersistenceContextInterceptor mongoPersistenceInterceptor() {
        new NamedPersistenceContextInterceptor('mongo')
    }
}

class NamedPersistenceContextInterceptor implements PersistenceContextInterceptor {

    final String name

    NamedPersistenceContextInterceptor(String name) {
        this.name = name
    }

    @Override
    void init() {
    }

    @Override
    void destroy() {
    }

    @Override
    void disconnect() {
    }

    @Override
    void reconnect() {
    }

    @Override
    void flush() {
    }

    @Override
    void clear() {
    }

    @Override
    void setReadOnly() {
    }

    @Override
    void setReadWrite() {
    }

    @Override
    boolean isOpen() {
        false
    }
}
