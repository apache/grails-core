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

package org.grails.plugins.domain

import spock.lang.Specification

import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.beans.factory.support.BeanDefinitionBuilder
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.context.support.GenericApplicationContext

import grails.core.DefaultGrailsApplication
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext

class DomainClassAutoConfigurationSpec extends Specification {

    private static final String MAPPING_CONTEXT = 'grailsDomainClassMappingContext'

    private WebApplicationContextRunner contextRunner() {
        new WebApplicationContextRunner()
                .withInitializer { context ->
                    context.beanFactory.registerSingleton('grailsApplication', new DefaultGrailsApplication())
                }
                .withConfiguration(AutoConfigurations.of(DomainClassAutoConfiguration))
    }

    void 'the mapping context is registered for an application without a GORM implementation'() {
        expect:
        contextRunner().run { context ->
            assert context.containsBeanDefinition(MAPPING_CONTEXT)
            assert context.getBean(MAPPING_CONTEXT) instanceof MappingContext
        }
    }

    void 'the mapping context a GORM implementation registered as #registration is kept'() {
        given: 'the definition of the mapping context of a datastore'
        BeanDefinition datastoreMappingContext = BeanDefinitionBuilder.genericBeanDefinition(KeyValueMappingContext)
                .addConstructorArgValue('test')
                .beanDefinition

        expect: 'the datastore one answers to the name, in a context that allows no overriding'
        contextRunner()
                .withInitializer { context ->
                    ((DefaultListableBeanFactory) context.beanFactory).allowBeanDefinitionOverriding = false
                    GenericApplicationContext registry = (GenericApplicationContext) context
                    registry.registerBeanDefinition(beanName, datastoreMappingContext)
                    if (beanName != MAPPING_CONTEXT) {
                        registry.registerAlias(beanName, MAPPING_CONTEXT)
                    }
                }
                .run { context ->
                    assert context.startupFailure == null
                    assert context.getBean(MAPPING_CONTEXT).is(context.getBean(beanName))
                    assert context.getBean(MAPPING_CONTEXT) instanceof KeyValueMappingContext
                    assert context.getBeanNamesForType(MappingContext) as List == [beanName]
                }

        where:
        registration          | beanName
        'a bean of that name' | MAPPING_CONTEXT
        'an alias of its own' | 'datastoreMappingContext'
    }
}
