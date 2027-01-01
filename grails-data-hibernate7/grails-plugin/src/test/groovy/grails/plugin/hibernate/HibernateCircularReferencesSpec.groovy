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

import org.springframework.beans.factory.BeanRegistrar
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.RuntimeBeanReference
import org.springframework.beans.factory.support.BeanRegistryAdapter
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.DeferredImportSelector
import org.springframework.context.annotation.Import
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.type.AnnotationMetadata

import grails.boot.config.GrailsAutoConfiguration
import grails.core.DefaultGrailsApplication
import grails.gorm.annotation.Entity
import grails.plugins.GrailsPlugin
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.plugin.hibernate.HibernateDatastoreConfiguration
import org.grails.plugins.DefaultGrailsPlugin

import spock.lang.Specification

/**
 * The beans of GORM for Hibernate start in a context that does not allow circular references, by either route they
 * are registered by: the plugin's {@code beanRegistrar()} and {@link HibernateDatastoreConfiguration}. The datastore
 * is given the {@code hibernateAutoTimestampEventListenerFactory} bean, which creates the listener of each data
 * source, and {@code hibernateAutoTimestampEventListener}, which {@code autoTimestampEventListener} names too, is the
 * listener of the default one.
 */
class HibernateCircularReferencesSpec extends Specification {

    static final String BOOKS = HibernatePluginContexts.BOOKS

    GenericApplicationContext applicationContext
    ConfigurableApplicationContext context

    void cleanup() {
        applicationContext?.close()
        HibernatePluginContexts.close(context)
    }

    void 'the beans the plugin registers, and a listener bean that needs the datastore, start without circular references'() {
        given:
        applicationContext = pluginContext()
        applicationContext.registerBean('initializedEventRecorder', CircularReferencesEventRecorder)

        when:
        register()
        applicationContext.refresh()

        then:
        listenersOfEachDataSource(applicationContext)
        heardEachDataSourceInitialized(applicationContext)
    }

    void 'a factory registered before the plugin, as a doWithSpring bean is, creates the listener of each data source'() {
        given:
        applicationContext = pluginContext()
        applicationContext.registerBeanDefinition('hibernateAutoTimestampEventListenerFactory',
                new RootBeanDefinition(RecordingAutoTimestampEventListenerFactory))

        when:
        register()
        applicationContext.refresh()

        then:
        createdByTheApplicationFactory(applicationContext)
    }

    void 'an autoTimestampEventListener bean registered before the plugin is kept, and the datastore keeps its own listener'() {
        given:
        applicationContext = pluginContext()
        def definition = new RootBeanDefinition(AutoTimestampEventListener)
        definition.constructorArgumentValues.addGenericArgumentValue(new RuntimeBeanReference('hibernateDatastore'))
        applicationContext.registerBeanDefinition('autoTimestampEventListener', definition)

        when:
        register()
        applicationContext.refresh()
        HibernateDatastore datastore = applicationContext.getBean(HibernateDatastore)

        then:
        !applicationContext.isAlias('autoTimestampEventListener')
        !applicationContext.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener)
        applicationContext.getBean('hibernateAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
    }

    void 'the beans the configuration declares, and a listener bean that needs the datastore, start without circular references'() {
        when:
        context = startConfiguration(CircularReferencesApplication, 'circularReferencesConfiguration')

        then:
        listenersOfEachDataSource(context)
        heardEachDataSourceInitialized(context)
    }

    void 'a factory an @Bean method of the application declares creates the listener of each data source'() {
        when:
        context = startConfiguration(CircularReferencesFactoryApplication, 'circularReferencesConfigurationFactory')

        then:
        createdByTheApplicationFactory(context)
    }

    private static boolean listenersOfEachDataSource(ConfigurableApplicationContext context) {
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        AutoTimestampEventListener books = datastore.getDatastoreForConnection(BOOKS).autoTimestampEventListener
        assert context.getBean('hibernateAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        assert context.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener)
        assert books != null
        assert !books.is(datastore.autoTimestampEventListener)
        assert CircularReferencesBook.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        true
    }

    private static boolean heardEachDataSourceInitialized(ConfigurableApplicationContext context) {
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        CircularReferencesEventRecorder recorder = context.getBean(CircularReferencesEventRecorder)
        assert recorder.datastore.is(datastore)
        assert recorder.sources == [datastore.getDatastoreForConnection(BOOKS), datastore]
        true
    }

    private static boolean createdByTheApplicationFactory(ConfigurableApplicationContext context) {
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        HibernateDatastore books = datastore.getDatastoreForConnection(BOOKS)
        RecordingAutoTimestampEventListenerFactory factory = context.getBean('hibernateAutoTimestampEventListenerFactory',
                RecordingAutoTimestampEventListenerFactory)
        assert factory.datastores == [datastore, books]
        assert datastore.autoTimestampEventListener instanceof RecordingAutoTimestampEventListener
        assert books.autoTimestampEventListener instanceof RecordingAutoTimestampEventListener
        assert !books.autoTimestampEventListener.is(datastore.autoTimestampEventListener)
        assert context.getBean('autoTimestampEventListener').is(datastore.autoTimestampEventListener)
        true
    }

    private static GenericApplicationContext pluginContext() {
        GenericApplicationContext context = new GenericApplicationContext()
        context.allowCircularReferences = false
        context.allowBeanDefinitionOverriding = false
        context
    }

    private void register() {
        String database = "circularReferences${System.identityHashCode(applicationContext)}"
        def application = new DefaultGrailsApplication([CircularReferencesBook] as Class[], getClass().classLoader)
        application.initialise()
        application.config = new PropertySourcesConfig(HibernatePluginContexts.dataSourceSettings(database, true))
        GrailsPlugin plugin = new DefaultGrailsPlugin(HibernateGrailsPlugin, application)
        plugin.applicationContext = applicationContext
        BeanRegistrar registrar = plugin.beanRegistrar
        new BeanRegistryAdapter(applicationContext, applicationContext.beanFactory, applicationContext.environment, registrar.getClass())
                .register(registrar)
    }

    private static ConfigurableApplicationContext startConfiguration(Class application, String database) {
        HibernatePluginContexts.start([], application, HibernatePluginContexts.dataSourceSettings(database, true), false, false, false)
    }
}

@Import(CircularReferencesDeferredConfiguration)
class CircularReferencesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [CircularReferencesBook]
    }

    @Bean
    CircularReferencesEventRecorder initializedEventRecorder(@Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore) {
        new CircularReferencesEventRecorder(hibernateDatastore)
    }
}

@Import(CircularReferencesDeferredConfiguration)
class CircularReferencesFactoryApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [CircularReferencesBook]
    }

    @Bean
    AutoTimestampEventListenerFactory hibernateAutoTimestampEventListenerFactory() {
        new RecordingAutoTimestampEventListenerFactory()
    }
}

/** Imports the configuration after the application's own configuration classes, as Spring Boot imports an auto-configuration. */
class CircularReferencesDeferredConfiguration implements DeferredImportSelector {

    @Override
    String[] selectImports(AnnotationMetadata metadata) {
        [HibernateDatastoreConfiguration.name] as String[]
    }
}

/** Hears each datastore initialized, and needs the Hibernate datastore to be created. */
class CircularReferencesEventRecorder implements ApplicationListener<DatastoreInitializedEvent> {

    final HibernateDatastore datastore
    final List<Object> sources = []

    CircularReferencesEventRecorder(HibernateDatastore datastore) {
        this.datastore = datastore
    }

    @Override
    void onApplicationEvent(DatastoreInitializedEvent event) {
        sources << event.source
    }
}

class RecordingAutoTimestampEventListenerFactory implements AutoTimestampEventListenerFactory {

    final List<Datastore> datastores = []

    @Override
    AutoTimestampEventListener createAutoTimestampEventListener(Datastore datastore) {
        datastores << datastore
        new RecordingAutoTimestampEventListener(datastore)
    }
}

class RecordingAutoTimestampEventListener extends AutoTimestampEventListener {

    RecordingAutoTimestampEventListener(Datastore datastore) {
        super(datastore)
    }
}

@Entity
class CircularReferencesBook {
    String title
}
