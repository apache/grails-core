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

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.ApplicationListener
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean

import grails.boot.config.GrailsAutoConfiguration
import grails.gorm.annotation.Entity
import grails.plugins.Plugin
import grails.util.Holders
import org.grails.datastore.gorm.events.AutoTimestampEventListener
import org.grails.datastore.gorm.events.AutoTimestampEventListenerFactory
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent
import org.grails.orm.hibernate.HibernateDatastore

import spock.lang.Specification
import spock.lang.Unroll

/**
 * The beans of GORM for Hibernate start, through the plugin lifecycle of a Grails application, in a context that does
 * not allow circular references, beside a bean of the application that needs the datastore, whichever route registers
 * that bean: the {@code doWithSpring} of a plugin loaded before the Hibernate plugin, whose beans are registered before
 * the plugin's auto-configuration is read, an {@code @Bean} method of the application, which is read before it, or the
 * application's {@code doWithSpring}, where {@code grails-app/conf/spring/resources.groovy} is read, which registers its
 * beans after it and replaces the plugin's, so it needs bean definition overriding. The datastore is given the
 * {@code hibernateAutoTimestampEventListenerFactory} bean, which creates the listener of each data source, and
 * {@code hibernateAutoTimestampEventListener}, which {@code autoTimestampEventListener} names too where the application
 * has no bean of that name, is the listener of the default one.
 */
class HibernateCircularReferencesSpec extends Specification {

    static final String BOOKS = HibernatePluginContexts.BOOKS

    static final String PLUGIN_DO_WITH_SPRING = 'the doWithSpring of a plugin loaded before'
    static final String APPLICATION_BEAN_METHOD = 'an @Bean method of the application'
    static final String APPLICATION_DO_WITH_SPRING = 'the doWithSpring of the application'

    ConfigurableApplicationContext context

    void cleanup() {
        HibernatePluginContexts.close(context)
    }

    @Unroll
    void 'the beans the plugin registers, and a listener bean that needs the datastore registered by #route, start without circular references'() {
        when:
        context = start(route, CircularReferencesBeans.RECORDER, CircularReferencesRecorderApplication, false)

        then:
        listenersOfEachDataSource(context)
        heardEachDataSourceInitialized(context)

        where:
        route << [PLUGIN_DO_WITH_SPRING, APPLICATION_BEAN_METHOD]
    }

    @Unroll
    void 'a factory registered by #route creates the listener of each data source'() {
        when:
        context = start(route, CircularReferencesBeans.FACTORY, CircularReferencesFactoryApplication, allowBeanDefinitionOverriding)

        then:
        createdByTheApplicationFactory(context)

        where:
        route                      | allowBeanDefinitionOverriding
        PLUGIN_DO_WITH_SPRING      | false
        APPLICATION_BEAN_METHOD    | false
        APPLICATION_DO_WITH_SPRING | true
    }

    @Unroll
    void 'an autoTimestampEventListener bean that needs the datastore registered by #route is kept, and the datastore keeps its own listener'() {
        when:
        context = start(route, CircularReferencesBeans.LISTENER, CircularReferencesListenerApplication, allowBeanDefinitionOverriding)
        HibernateDatastore datastore = context.getBean(HibernateDatastore)
        AutoTimestampEventListener applicationListener = context.getBean('autoTimestampEventListener', AutoTimestampEventListener)

        then: 'the name is the application\'s bean, not an alias of the datastore\'s listener'
        !context.isAlias('autoTimestampEventListener')
        applicationListener instanceof CircularReferencesApplicationListener
        applicationListener.hibernateDatastore.is(datastore)

        and: 'the datastore keeps the listener its factory created, still registered under its own name'
        !(datastore.autoTimestampEventListener instanceof CircularReferencesApplicationListener)
        context.getBean('hibernateAutoTimestampEventListener').is(datastore.autoTimestampEventListener)
        CircularReferencesBook.autoTimestampEventListener.is(datastore.autoTimestampEventListener)

        where:
        route                      | allowBeanDefinitionOverriding
        PLUGIN_DO_WITH_SPRING      | false
        APPLICATION_BEAN_METHOD    | false
        APPLICATION_DO_WITH_SPRING | true
    }

    /**
     * Starts the Hibernate plugin, and the application of the route, in a context that does not allow circular
     * references, with the route registering the given bean: through the plugin loaded before the Hibernate plugin,
     * an {@code @Bean} method of the given application, or the application's {@code doWithSpring}.
     */
    private static ConfigurableApplicationContext start(String route, String bean, Class beanMethodApplication,
                                                        boolean allowBeanDefinitionOverriding) {
        List<Class> plugins = route == PLUGIN_DO_WITH_SPRING
                ? [CircularReferencesGrailsPlugin, HibernateGrailsPlugin]
                : [HibernateGrailsPlugin]
        Map<String, Class> applications = [
                (PLUGIN_DO_WITH_SPRING)     : CircularReferencesApplication,
                (APPLICATION_BEAN_METHOD)   : beanMethodApplication,
                (APPLICATION_DO_WITH_SPRING): CircularReferencesDoWithSpringApplication
        ]
        Class application = applications[route]
        Map<String, Object> properties = HibernatePluginContexts.dataSourceSettings(
                "circularReferences${Math.abs((route + bean).hashCode())}", true)
        properties.put(CircularReferencesBeans.BEAN_PROPERTY, bean)
        HibernatePluginContexts.start(plugins, application, properties, allowBeanDefinitionOverriding, false, false)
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
}

/**
 * The beans a route registers, the configuration saying which: a listener of {@link DatastoreInitializedEvent} that
 * needs the datastore, a factory of the auto-timestamp listeners, or an {@code autoTimestampEventListener} of the
 * application's own that needs the datastore.
 */
class CircularReferencesBeans {

    static final String BEAN_PROPERTY = 'circularReferences.bean'
    static final String RECORDER = 'recorder'
    static final String FACTORY = 'factory'
    static final String LISTENER = 'listener'

    static Closure doWithSpring(String bean) {
        return { ->
            switch (bean) {
                case RECORDER:
                    initializedEventRecorder(CircularReferencesEventRecorder, ref('hibernateDatastore'))
                    break
                case FACTORY:
                    hibernateAutoTimestampEventListenerFactory(RecordingAutoTimestampEventListenerFactory)
                    break
                case LISTENER:
                    autoTimestampEventListener(CircularReferencesApplicationListener, ref('hibernateDatastore'))
                    break
            }
        }
    }
}

/** Registers, from its doWithSpring, the bean the configuration names, before the Hibernate plugin registers its own. */
class CircularReferencesGrailsPlugin extends Plugin {

    def version = '1.0'
    def loadBefore = ['hibernate']

    @Override
    Closure doWithSpring() {
        CircularReferencesBeans.doWithSpring(config.getProperty(CircularReferencesBeans.BEAN_PROPERTY))
    }
}

class CircularReferencesApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [CircularReferencesBook]
    }
}

class CircularReferencesRecorderApplication extends CircularReferencesApplication {

    @Bean
    CircularReferencesEventRecorder initializedEventRecorder(@Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore) {
        new CircularReferencesEventRecorder(hibernateDatastore)
    }
}

class CircularReferencesFactoryApplication extends CircularReferencesApplication {

    @Bean
    AutoTimestampEventListenerFactory hibernateAutoTimestampEventListenerFactory() {
        new RecordingAutoTimestampEventListenerFactory()
    }
}

class CircularReferencesListenerApplication extends CircularReferencesApplication {

    @Bean
    AutoTimestampEventListener autoTimestampEventListener(@Qualifier('hibernateDatastore') HibernateDatastore hibernateDatastore) {
        new CircularReferencesApplicationListener(hibernateDatastore)
    }
}

/** Registers, from its doWithSpring, as {@code grails-app/conf/spring/resources.groovy} does, the bean the configuration names. */
class CircularReferencesDoWithSpringApplication extends CircularReferencesApplication {

    @Override
    Closure doWithSpring() {
        CircularReferencesBeans.doWithSpring(Holders.grailsApplication.config.getProperty(CircularReferencesBeans.BEAN_PROPERTY))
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

/** An auto-timestamp listener of the application's own, which needs the Hibernate datastore to be created. */
class CircularReferencesApplicationListener extends AutoTimestampEventListener {

    final HibernateDatastore hibernateDatastore

    CircularReferencesApplicationListener(HibernateDatastore hibernateDatastore) {
        super(hibernateDatastore)
        this.hibernateDatastore = hibernateDatastore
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
