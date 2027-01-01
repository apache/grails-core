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

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.GenericApplicationContext

import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * The post-processor with which a datastore's Spring initializer reads the configuration class that declares the
 * datastore's beans into a context that is not a Grails application.
 */
class DatastoreConfigurationPostProcessorSpec extends Specification {

    static final String SETUP = 'configuredDatastoreSetup'

    @AutoCleanup
    GenericApplicationContext context = new GenericApplicationContext()

    void setup() {
        context.allowBeanDefinitionOverriding = false
    }

    void 'registered with a context, it reads the configuration when the context starts, building the beans from the setup'() {
        given:
        ConfiguredDatastoreSetup setup = new ConfiguredDatastoreSetup('books')
        context.registerBeanDefinition('configurationPostProcessor', postProcessorDefinition(setup))

        when:
        context.refresh()

        then:
        context.getBean(SETUP).is(setup)
        context.getBean('configuredDatastore', ConfiguredDatastore).name == 'books'
        context.containsBeanDefinition(ConfiguredDatastoreConfiguration.name)
    }

    void 'it keeps the setup a context already has under the name of the setup'() {
        given:
        ConfiguredDatastoreSetup own = new ConfiguredDatastoreSetup('own')
        context.beanFactory.registerSingleton(SETUP, own)
        context.registerBeanDefinition('configurationPostProcessor', postProcessorDefinition(new ConfiguredDatastoreSetup('books')))

        when:
        context.refresh()

        then:
        context.getBean(SETUP).is(own)
        context.getBean('configuredDatastore', ConfiguredDatastore).name == 'own'
    }

    void 'it leaves a context that has already read the configuration as it is'() {
        given: 'a context whose configuration classes include the datastore configuration, as a Grails application has'
        AnnotationConfigApplicationContext annotationContext = new AnnotationConfigApplicationContext()
        annotationContext.allowBeanDefinitionOverriding = false
        annotationContext.beanFactory.registerSingleton(SETUP, new ConfiguredDatastoreSetup('application'))
        annotationContext.registerBeanDefinition(ConfiguredDatastoreConfiguration.name, new RootBeanDefinition(ConfiguredDatastoreConfiguration))
        annotationContext.registerBeanDefinition('configurationPostProcessor', postProcessorDefinition(new ConfiguredDatastoreSetup('books')))
        context = annotationContext

        when:
        annotationContext.refresh()

        then: 'the configuration was read once, and its beans were built from the context\'s setup'
        annotationContext.getBeanNamesForType(ConfiguredDatastore) as List == ['configuredDatastore']
        annotationContext.getBean('configuredDatastore', ConfiguredDatastore).name == 'application'
    }

    void 'read into a context that has already started, it adds the beans of the configuration'() {
        given:
        context.refresh()
        DatastoreConfigurationPostProcessor postProcessor = new DatastoreConfigurationPostProcessor(
                ConfiguredDatastoreConfiguration, SETUP, new ConfiguredDatastoreSetup('started'))

        when:
        postProcessor.read(context)

        then:
        context.getBean('configuredDatastore', ConfiguredDatastore).name == 'started'
    }

    void 'it runs after the configuration class post-processor and before the post-processors of the datastore'() {
        expect:
        new DatastoreConfigurationPostProcessor(ConfiguredDatastoreConfiguration, SETUP, null).order == Integer.MIN_VALUE + 50
        new DatastoreConfigurationPostProcessor(ConfiguredDatastoreConfiguration, SETUP, null).configurationBeanName ==
                ConfiguredDatastoreConfiguration.name
    }

    private static RootBeanDefinition postProcessorDefinition(ConfiguredDatastoreSetup setup) {
        RootBeanDefinition definition = new RootBeanDefinition(DatastoreConfigurationPostProcessor)
        definition.constructorArgumentValues.addIndexedArgumentValue(0, ConfiguredDatastoreConfiguration)
        definition.constructorArgumentValues.addIndexedArgumentValue(1, SETUP)
        definition.constructorArgumentValues.addIndexedArgumentValue(2, setup)
        definition
    }
}

class ConfiguredDatastoreSetup {

    final String name

    ConfiguredDatastoreSetup(String name) {
        this.name = name
    }
}

class ConfiguredDatastore {

    final String name

    ConfiguredDatastore(String name) {
        this.name = name
    }
}

@Configuration(proxyBeanMethods = false)
class ConfiguredDatastoreConfiguration {

    @Bean
    ConfiguredDatastore configuredDatastore(@Qualifier(DatastoreConfigurationPostProcessorSpec.SETUP) ConfiguredDatastoreSetup setup) {
        new ConfiguredDatastore(setup.name)
    }
}
