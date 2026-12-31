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
package org.grails.orm.hibernate.support

import java.util.function.Supplier

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.beans.factory.config.BeanDefinitionCustomizer
import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.event.ContextRefreshedEvent
import org.springframework.context.event.EventListener
import org.springframework.context.event.SmartApplicationListener
import org.springframework.core.ResolvableType

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.events.ConfigurableApplicationContextEventPublisher
import org.grails.datastore.gorm.events.ConfigurableApplicationEventPublisher
import org.grails.datastore.gorm.events.DefaultApplicationEventPublisher
import org.grails.datastore.gorm.events.GormApplicationEventMulticaster
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.engine.event.PostLoadEvent
import org.grails.datastore.mapping.engine.event.PreLoadEvent
import org.grails.orm.hibernate.HibernateDatastore

/**
 * A load publishes PreLoadEvent and PostLoadEvent only when something receives them.
 */
class LoadEventPublicationSpec extends Specification {

    @AutoCleanup
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()

    @AutoCleanup
    HibernateDatastore datastore

    List<Class> published = []

    void "no load event is published for a domain class without load callbacks when nothing listens"() {
        given:
        startWithGormMulticaster()
        Long id = savePlain()

        when:
        def loaded = loadPlain(id)

        then:
        loaded.name == 'plain'
        loadEvents() == []
    }

    void "load callbacks of a domain class are still invoked"() {
        given:
        startWithGormMulticaster()
        Long id = LoadCallbackBook.withTransaction { new LoadCallbackBook(name: 'callbacks').save(flush: true).id }

        when:
        def loaded = LoadCallbackBook.withNewSession { LoadCallbackBook.get(id) }

        then:
        loaded.calls == ['beforeLoad', 'afterLoad']
        loadEvents() == [PreLoadEvent, PostLoadEvent]
    }

    void "only the event of a declared callback is published"() {
        given:
        startWithGormMulticaster()
        Long id = AfterLoadBook.withTransaction { new AfterLoadBook(name: 'after').save(flush: true).id }

        when:
        def loaded = AfterLoadBook.withNewSession { AfterLoadBook.get(id) }

        then:
        loaded.calls == ['afterLoad']
        loadEvents() == [PostLoadEvent]
    }

    void 'inherited load callbacks rebuild transient state once per hydration'() {
        given:
        startWithGormMulticaster()
        Long id = RevisedBook.withTransaction {
            new RevisedBook(name: 'second').save(flush: true, failOnError: true).id
        }

        when:
        def first = RevisedBook.withNewSession {
            def loaded = RevisedBook.get(id)
            assert RevisedBook.get(id).is(loaded)
            loaded
        }
        def second = RevisedBook.withNewSession { RevisedBook.get(id) }

        then:
        !first.is(second)
        first.calls == ['afterLoad', 'second']
        second.calls == ['afterLoad', 'second']
        !first.calls.is(second.calls)
    }

    void "each datasource decides by the callbacks and listeners of its own events"() {
        given:
        startWithGormMulticaster()
        Long plainId = LoadSecondaryBook.withTransaction { new LoadSecondaryBook(name: 'secondary').save(flush: true).id }
        Long id = savePlain()

        when:
        def plain = loadPlain(id)
        def secondary = LoadSecondaryBook.withNewSession { LoadSecondaryBook.get(plainId) }

        then:
        plain.name == 'plain'
        secondary.calls == ['afterLoad']
        loadEvents() == [PostLoadEvent]
    }

    void "a listener added to the context after entities were loaded receives the next load events, until it is removed"() {
        given:
        startWithGormMulticaster()
        Long id = savePlain()
        loadPlain(id)
        def received = []
        ApplicationListener<PostLoadEvent> listener = new ApplicationListener<PostLoadEvent>() {
            @Override
            void onApplicationEvent(PostLoadEvent event) {
                received << event.entityObject
            }
        }

        when:
        context.addApplicationListener(listener)
        def loaded = loadPlain(id)

        then:
        received == [loaded]

        when:
        context.removeApplicationListener(listener)
        published.clear()
        loadPlain(id)

        then:
        received == [loaded]
        loadEvents() == []
    }

    void "a listener added directly to the multicaster receives the load events"() {
        given:
        startWithGormMulticaster()
        Long id = savePlain()
        loadPlain(id)
        def received = []

        when:
        context.getBean('applicationEventMulticaster', GormApplicationEventMulticaster)
                .addApplicationListener({ ApplicationEvent event -> received << event.getClass() } as ApplicationListener)
        loadPlain(id)

        then:
        received.findAll { it in [PreLoadEvent, PostLoadEvent] } == [PreLoadEvent, PostLoadEvent]
    }

    void "an @EventListener method receives the load events"() {
        given:
        context.registerBean(PostLoadRecorder)
        startWithGormMulticaster()
        Long id = savePlain()

        when:
        def loaded = loadPlain(id)

        then:
        context.getBean(PostLoadRecorder).entities == [loaded]
        loadEvents() == [PostLoadEvent]
    }

    void "a prototype listener bean is created once for each load, across listener changes, with #description"() {
        given:
        int constructed = 0
        def received = []
        context.registerBean('prototypeListener', PrototypePostLoadListener, {
            constructed++
            new PrototypePostLoadListener(received)
        } as Supplier, { it.scope = 'prototype' } as BeanDefinitionCustomizer)
        if (gormMulticaster) {
            startWithGormMulticaster()
        } else {
            context.refresh()
            datastore = createDatastore(new ConfigurableApplicationContextEventPublisher(context))
        }
        Long id = savePlain()
        ApplicationListener<ContextRefreshedEvent> other = new RefreshedListener()

        expect: 'saving does not load anything'
        constructed == 0

        when:
        def constructions = []
        def loaded = [{ }, { }, { context.addApplicationListener(other) }, { context.removeApplicationListener(other) }].collect { change ->
            change()
            def book = loadPlain(id)
            constructions << constructed
            book
        }

        then:
        constructions == [1, 2, 3, 4]
        received.size() == 4
        (0..3).every { received[it].is(loaded[it]) }

        where:
        description              | gormMulticaster
        'the multicaster of GORM'   | true
        'the multicaster of Spring' | false
    }

    void "every load event is published when the context has another multicaster"() {
        given:
        context.refresh()
        def events = []
        datastore = createDatastore(new ConfigurableApplicationContextEventPublisher(context))
        context.addApplicationListener({ ApplicationEvent event ->
            if (event instanceof ContextRefreshedEvent) {
                return
            }
            events << event.getClass()
        } as ApplicationListener)
        Long id = savePlain()
        events.clear()

        when:
        loadPlain(id)

        then:
        events.findAll { it in [PreLoadEvent, PostLoadEvent] } == [PreLoadEvent, PostLoadEvent]
    }

    void "a listener added to a standalone datastore after entities were loaded receives the next load events"() {
        given:
        datastore = createDatastore(new DefaultApplicationEventPublisher())
        Long id = savePlain()
        loadPlain(id)
        def received = []

        when:
        ((ConfigurableApplicationEventPublisher) datastore.applicationEventPublisher)
                .addApplicationListener({ ApplicationEvent event -> received << event.getClass() } as ApplicationListener)
        loadPlain(id)

        then:
        received.findAll { it in [PreLoadEvent, PostLoadEvent] } == [PreLoadEvent, PostLoadEvent]
    }

    void 'a standalone listener can change #filter between loads starting enabled = #initiallyEnabled'() {
        given:
        def publisher = new DefaultApplicationEventPublisher()
        datastore = createDatastore(publisher)
        Long id = savePlain()
        boolean enabled = initiallyEnabled
        boolean toggleEventType = filter == 'supportsEventType'
        def received = []
        publisher.addApplicationListener(new SmartApplicationListener() {
            @Override
            boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
                eventType == PostLoadEvent && (!toggleEventType || enabled)
            }

            @Override
            boolean supportsSourceType(Class<?> sourceType) {
                toggleEventType || enabled
            }

            @Override
            void onApplicationEvent(ApplicationEvent event) {
                received << event.entityObject
            }
        })

        when:
        def deliveries = (1..4).collect {
            received.clear()
            def loaded = loadPlain(id)
            assert received.every { it.is(loaded) }
            enabled = !enabled
            received.size()
        }

        then:
        deliveries == expected

        where:
        filter               | initiallyEnabled || expected
        'supportsEventType'  | false            || [0, 1, 0, 1]
        'supportsEventType'  | true             || [1, 0, 1, 0]
        'supportsSourceType' | false            || [0, 1, 0, 1]
        'supportsSourceType' | true             || [1, 0, 1, 0]
    }

    private void startWithGormMulticaster() {
        List<Class> events = published
        context.registerBean('applicationEventMulticaster', GormApplicationEventMulticaster, {
            new RecordingMulticaster(events)
        })
        context.refresh()
        datastore = createDatastore(new ConfigurableApplicationContextEventPublisher(context))
    }

    private static HibernateDatastore createDatastore(ConfigurableApplicationEventPublisher publisher) {
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(
                'dataSource.url': "jdbc:h2:mem:loadEvents${UUID.randomUUID()};LOCK_TIMEOUT=10000",
                'dataSources.secondary.url': "jdbc:h2:mem:loadEventsSecondary${UUID.randomUUID()};LOCK_TIMEOUT=10000",
                'hibernate.hbm2ddl.auto': 'create-drop'),
                publisher, LoadPlainBook, LoadCallbackBook, AfterLoadBook, RevisedBook, LoadSecondaryBook)
    }

    private Long savePlain() {
        LoadPlainBook.withTransaction { new LoadPlainBook(name: 'plain').save(flush: true).id }
    }

    private LoadPlainBook loadPlain(Long id) {
        LoadPlainBook.withNewSession { LoadPlainBook.get(id) }
    }

    private List<Class> loadEvents() {
        published.findAll { it in [PreLoadEvent, PostLoadEvent] }
    }

    static class RecordingMulticaster extends GormApplicationEventMulticaster {

        private final List<Class> published

        RecordingMulticaster(List<Class> published) {
            this.published = published
        }

        @Override
        void multicastEvent(ApplicationEvent event, ResolvableType eventType) {
            published << event.getClass()
            super.multicastEvent(event, eventType)
        }
    }

    static class PrototypePostLoadListener implements ApplicationListener<PostLoadEvent> {

        private final List<Object> received

        PrototypePostLoadListener(List<Object> received) {
            this.received = received
        }

        @Override
        void onApplicationEvent(PostLoadEvent event) {
            received << event.entityObject
        }
    }

    static class RefreshedListener implements ApplicationListener<ContextRefreshedEvent> {

        @Override
        void onApplicationEvent(ContextRefreshedEvent event) {
        }
    }

    static class PostLoadRecorder {

        final List<Object> entities = []

        @EventListener
        void loaded(PostLoadEvent event) {
            entities << event.entityObject
        }
    }
}

@Entity
class LoadPlainBook {
    String name
}

@Entity
class LoadCallbackBook {
    String name
    List<String> calls = []

    static transients = ['calls']

    def beforeLoad() {
        calls << 'beforeLoad'
    }

    def afterLoad() {
        calls << 'afterLoad'
    }
}

@Entity
class AfterLoadBook {
    String name
    List<String> calls = []

    static transients = ['calls']

    def afterLoad() {
        calls << 'afterLoad'
    }
}

@Entity
class RevisedBook extends AfterLoadBook {
    @Override
    def afterLoad() {
        super.afterLoad()
        calls << name
    }
}

@Entity
class LoadSecondaryBook {
    String name
    List<String> calls = []

    static transients = ['calls']

    static mapping = {
        datasource 'secondary'
    }

    def afterLoad() {
        calls << 'afterLoad'
    }
}
