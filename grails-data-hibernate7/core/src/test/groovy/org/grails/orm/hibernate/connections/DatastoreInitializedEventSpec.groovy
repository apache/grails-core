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
package org.grails.orm.hibernate.connections

import java.util.function.Supplier

import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.PropertyResolver

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.engine.event.DatastoreInitializedEvent
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A datastore bean publishes the {@link DatastoreInitializedEvent} of the datastore of each of its connections once
 * every singleton of the context exists, so a listener bean that needs the datastore starts in a context that does not
 * allow circular references.
 */
class DatastoreInitializedEventSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    @AutoCleanup
    GenericApplicationContext context

    void 'a datastore bean publishes its initialized event once it exists, to a listener bean that needs it, without circular references'() {
        given:
        context = new GenericApplicationContext()
        context.allowCircularReferences = false
        PropertyResolver configuration = configuration('initializedEventBean')
        context.registerBean('hibernateDatastore', HibernateDatastore, { ->
            new HibernateDatastore(configuration, new HibernateConnectionSourceFactory(InitializedEventNote), new DefaultApplicationEventPublisher())
        } as Supplier<HibernateDatastore>)
        context.registerBean('initializedEventRecorder', InitializedEventRecorder)

        when:
        context.refresh()
        HibernateDatastore bean = context.getBean(HibernateDatastore)
        InitializedEventRecorder recorder = context.getBean(InitializedEventRecorder)

        then: 'the listener bean was given the datastore, and heard the datastore of each connection initialized once'
        recorder.datastore.is(bean)
        recorder.sources == [bean.getDatastoreForConnection('secondary'), bean]
    }

    void 'a datastore that is not a bean of the context publishes no initialized event when it is given the context'() {
        given:
        context = new GenericApplicationContext()
        List<Object> sources = []
        context.addApplicationListener({ ApplicationEvent event ->
            if (event instanceof DatastoreInitializedEvent) {
                sources << event.source
            }
        } as ApplicationListener<ApplicationEvent>)
        context.refresh()
        datastore = new HibernateDatastore(configuration('initializedEventNotABean'), InitializedEventNote)

        when:
        datastore.setApplicationContext(context)

        then:
        sources.isEmpty()
        datastore.applicationContext.is(context)
    }

    private static PropertyResolver configuration(String database) {
        DatastoreUtils.createPropertyResolver([
                'dataSource.url'        : "jdbc:h2:mem:${database}DB;LOCK_TIMEOUT=10000".toString(),
                'dataSource.dbCreate'   : 'create-drop',
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create',
                'dataSources.secondary' : [url: "jdbc:h2:mem:${database}SecondaryDB;LOCK_TIMEOUT=10000".toString()]
        ] as Map<String, Object>)
    }

    static class InitializedEventRecorder implements ApplicationListener<DatastoreInitializedEvent> {

        final HibernateDatastore datastore
        final List<Object> sources = []

        InitializedEventRecorder(HibernateDatastore datastore) {
            this.datastore = datastore
        }

        @Override
        void onApplicationEvent(DatastoreInitializedEvent event) {
            sources << event.source
        }
    }
}

@Entity
class InitializedEventNote {

    String text

    static mapping = {
        datasource 'ALL'
    }
}
