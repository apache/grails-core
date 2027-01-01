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
package grails.plugin.hibernate

import org.hibernate.dialect.H2Dialect

import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.ConfigurationClassPostProcessor
import org.springframework.context.support.GenericApplicationContext

import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication
import grails.gorm.annotation.Entity
import org.grails.config.PropertySourcesConfig
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A bean registered under one of the names {@link HibernateDatastoreConfiguration} declares, or its registrar
 * computes, before the configuration is read makes the configuration leave that name alone, and only that one:
 * a bean definition, a singleton or an alias under the name.
 *
 * <p>The configuration is read as Spring reads it, by the configuration class post-processor, against a registry
 * that holds what a Grails application holds by then: the {@code grailsApplication}, whose configuration has an
 * additional {@code books} data source, and a {@code grailsControllerHelper} definition, which turns the
 * open-session-in-view interceptor on. Nothing is created.</p>
 */
class HibernateDatastoreConfigurationBackOffSpec extends Specification {

    /**
     * The names of the inventory that the configuration and its registrar register: all but the data source beans,
     * {@code dataSource} of the default data source and {@code dataSource_books} of the additional one, and the
     * post-processor that registers them, which the plugin's {@code beanRegistrar()} registers.
     */
    static final Set<String> NAMES = (HibernateBeanInventory.expected(true, true).keySet() -
            [HibernateGrailsPlugin.CONNECTION_SOURCES_REGISTRAR_BEAN_NAME, 'dataSource', "dataSource_${HibernatePluginContexts.BOOKS}".toString()]).asImmutable()

    @AutoCleanup
    GenericApplicationContext context = new GenericApplicationContext()

    void setup() {
        context.allowBeanDefinitionOverriding = false
        GrailsApplication grailsApplication = new DefaultGrailsApplication([BackOffBook] as Class[], getClass().classLoader)
        grailsApplication.config = new PropertySourcesConfig([
                'dataSource.url'       : 'jdbc:h2:mem:backOff',
                'dataSource.dialect'   : H2Dialect.name,
                'dataSources.books.url': 'jdbc:h2:mem:backOffBooks'
        ] as Map<String, Object>)
        grailsApplication.initialise()
        context.beanFactory.registerSingleton('grailsApplication', grailsApplication)
        context.registerBeanDefinition('grailsControllerHelper', new RootBeanDefinition(Object))
    }

    void 'with no other bean of the names the configuration registers every one'() {
        when:
        readConfiguration()

        then:
        NAMES.findAll { !context.containsBeanDefinition(it) } == [] as Set
    }

    @Unroll
    void 'a bean definition registered under #name is kept, and the configuration registers every other name'() {
        given:
        RootBeanDefinition provided = new RootBeanDefinition(BackOffMarker)
        context.registerBeanDefinition(name, provided)

        when:
        readConfiguration()

        then:
        context.getBeanDefinition(name).is(provided)
        (NAMES - name).findAll { !context.containsBeanDefinition(it) } == [] as Set

        where:
        name << NAMES
    }

    @Unroll
    void 'a singleton registered under #name is kept, and the configuration registers every other name'() {
        given:
        BackOffMarker provided = new BackOffMarker()
        context.beanFactory.registerSingleton(name, provided)

        when:
        readConfiguration()

        then:
        !context.containsBeanDefinition(name)
        context.beanFactory.getSingleton(name).is(provided)
        (NAMES - name).findAll { !context.containsBeanDefinition(it) } == [] as Set

        where:
        name << NAMES
    }

    @Unroll
    void 'an alias #name of another bean is kept, and the configuration registers every other name'() {
        given:
        context.registerBeanDefinition('backOffTarget', new RootBeanDefinition(BackOffMarker))
        context.registerAlias('backOffTarget', name)

        when:
        readConfiguration()

        then:
        context.isAlias(name)
        !context.containsBeanDefinition(name)
        (NAMES - name).findAll { !context.containsBeanDefinition(it) } == [] as Set

        where:
        name << NAMES
    }

    /** Reads the configuration as the configuration class post-processor of a refreshing context reads it. */
    private void readConfiguration() {
        new AnnotatedBeanDefinitionReader(context).register(HibernateDatastoreConfiguration)
        ConfigurationClassPostProcessor postProcessor = new ConfigurationClassPostProcessor()
        postProcessor.environment = context.environment
        postProcessor.resourceLoader = context
        postProcessor.beanClassLoader = getClass().classLoader
        postProcessor.postProcessBeanDefinitionRegistry((DefaultListableBeanFactory) context.beanFactory)
    }
}

class BackOffMarker {
}

@Entity
class BackOffBook {

    String title
}
