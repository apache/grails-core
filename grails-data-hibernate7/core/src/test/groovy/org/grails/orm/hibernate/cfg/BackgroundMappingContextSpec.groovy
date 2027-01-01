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
package org.grails.orm.hibernate.cfg

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

import org.hibernate.dialect.H2Dialect
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.grails.datastore.gorm.GormEntity
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.datastore.mapping.core.connections.ConnectionSource
import org.grails.datastore.mapping.engine.types.CustomTypeMarshaller
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.query.Query
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.connections.HibernateConnectionSourceFactory
import org.grails.orm.hibernate.connections.HibernateConnectionSourceSettings

/**
 * A mapping context built on a thread of its own is taken by the connection source factory it is handed to when it is
 * built from the inputs the factory would build one from, and otherwise left for the factory to build its own once
 * the thread has ended. What the build throws is thrown to the factory that takes it.
 */
class BackgroundMappingContextSpec extends Specification {

    static final Object CONTEXT = new Object()

    @AutoCleanup
    HibernateDatastore datastore

    BackgroundMappingContext background

    void setup() {
        BackgroundMappings.reset()
    }

    void cleanup() {
        BackgroundMappings.hold?.countDown()
        background?.close()
    }

    void 'the mapping context is built on a thread of its own with the given context class loader'() {
        given:
        ClassLoader loader = new URLClassLoader(new URL[0], getClass().classLoader)

        when:
        background = BackgroundMappingContext.start(settings(), CONTEXT, loader, BackgroundMappedNovel)
        HibernateMappingContext mappingContext = background.take(settings(), CONTEXT, BackgroundMappedNovel)

        then:
        mappingContext.getPersistentEntity(BackgroundMappedNovel.name) != null
        BackgroundMappings.threads == [BackgroundMappingContext.THREAD_NAME]
        BackgroundMappings.loaders == [loader]

        and: 'it is taken once'
        background.take(settings(), CONTEXT, BackgroundMappedNovel) == null
    }

    void 'a datastore whose connection source factory is handed the mapping context uses it'() {
        given:
        Map<String, Object> config = [
                'dataSource.url'        : 'jdbc:h2:mem:backgroundMappingContext;LOCK_TIMEOUT=10000',
                'dataSource.dbCreate'   : 'create-drop',
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create-drop',
        ] as Map<String, Object>
        HibernateConnectionSourceFactory factory = new HibernateConnectionSourceFactory(BackgroundMappedNovel)
        HibernateConnectionSourceSettings settings = factory.buildSettings(ConnectionSource.DEFAULT, DatastoreUtils.createPropertyResolver(config))
        background = BackgroundMappingContext.start(settings, null, getClass().classLoader, BackgroundMappedNovel)
        factory.backgroundMappingContext = background

        when:
        datastore = new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), factory)
        Long count = BackgroundMappedNovel.withTransaction {
            new BackgroundMappedNovel(title: 'The Shining').save(flush: true)
            BackgroundMappedNovel.count()
        }

        then:
        BackgroundMappings.threads == [BackgroundMappingContext.THREAD_NAME]
        datastore.metadata.getEntityBinding(BackgroundMappedNovel.name).table.name == 'background_novel'
        count == 1
    }

    @Unroll
    void 'a mapping context taken with #difference is not taken, and its thread has ended when take returns'() {
        given:
        BackgroundMappings.hold = new CountDownLatch(1)
        background = BackgroundMappingContext.start(settings(), CONTEXT, getClass().classLoader, BackgroundMappedNovel)

        when:
        Thread release = Thread.start {
            Thread.sleep(300)
            BackgroundMappings.hold.countDown()
        }
        HibernateMappingContext taken = background.take(otherSettings, otherContext, otherClasses as Class[])
        release.join()

        then:
        taken == null
        BackgroundMappings.threads == [BackgroundMappingContext.THREAD_NAME]
        !mappingThreadAlive()

        where:
        difference                   | otherSettings                                              | otherContext | otherClasses
        'another default nullability' | settings('grails.gorm.default.nullable': false)            | CONTEXT      | [BackgroundMappedNovel]
        'another multi-tenancy mode'  | settings('grails.gorm.multiTenancy.mode': 'DISCRIMINATOR') | CONTEXT      | [BackgroundMappedNovel]
        'another context object'      | settings()                                                 | new Object() | [BackgroundMappedNovel]
        'more persistent classes'     | settings()                                                 | CONTEXT      | [BackgroundMappedNovel, BackgroundMappedStory]
        'no persistent classes'       | settings()                                                 | CONTEXT      | []
    }

    void 'the custom types of the settings are compared'() {
        given:
        HibernateConnectionSourceSettings withType = settings()
        withType.custom.types.add(new BackgroundMappingUnusedType())
        background = BackgroundMappingContext.start(settings(), CONTEXT, getClass().classLoader, BackgroundMappedNovel)

        expect:
        background.take(withType, CONTEXT, BackgroundMappedNovel) == null
    }

    void 'what the build threw is thrown to the caller that takes the mapping context'() {
        given:
        background = BackgroundMappingContext.start(settings(), CONTEXT, getClass().classLoader, BackgroundUnmappableNovel)

        when:
        background.take(settings(), CONTEXT, BackgroundUnmappableNovel)

        then:
        IllegalStateException e = thrown()
        e.message == 'BackgroundUnmappableNovel cannot be mapped'
        BackgroundMappings.threads == [BackgroundMappingContext.THREAD_NAME]
    }

    void 'a failure of a build that is not taken is not thrown'() {
        given:
        background = BackgroundMappingContext.start(settings(), CONTEXT, getClass().classLoader, BackgroundUnmappableNovel)

        when:
        background.close()

        then:
        noExceptionThrown()
        !mappingThreadAlive()
        background.take(settings(), CONTEXT, BackgroundUnmappableNovel) == null
    }

    void 'a mapping context that is closed is not taken, and close waits for the thread to end'() {
        given:
        BackgroundMappings.hold = new CountDownLatch(1)
        background = BackgroundMappingContext.start(settings(), CONTEXT, getClass().classLoader, BackgroundMappedNovel)

        when:
        Thread release = Thread.start {
            Thread.sleep(300)
            BackgroundMappings.hold.countDown()
        }
        background.close()
        release.join()

        then:
        !mappingThreadAlive()
        background.take(settings(), CONTEXT, BackgroundMappedNovel) == null
    }

    void 'a build that waits for a lock the taking thread holds fails the take instead of waiting for ever'() {
        given:
        ReentrantLock lock = new ReentrantLock()
        BackgroundMappings.lock = lock
        lock.lock()

        when:
        try {
            background = BackgroundMappingContext.start(settings(), CONTEXT, getClass().classLoader, BackgroundMappedNovel)
            background.take(settings(), CONTEXT, BackgroundMappedNovel)
        }
        finally {
            lock.unlock()
        }

        then:
        IllegalStateException e = thrown()
        e.message.contains('waits for a lock')
        e.message.contains(Thread.currentThread().name)
    }

    private static HibernateConnectionSourceSettings settings(Map<String, Object> config = [:]) {
        new HibernateConnectionSourceFactory().buildSettings(ConnectionSource.DEFAULT, DatastoreUtils.createPropertyResolver(config))
    }

    private static boolean mappingThreadAlive() {
        Thread.allStackTraces.keySet().any { Thread thread -> thread.name == BackgroundMappingContext.THREAD_NAME && thread.alive }
    }
}

/**
 * Records the thread, and its context class loader, each mapping of the spec's domain classes runs on, holds the
 * mapping while a latch is set, takes and releases a lock while one is set, and names the table after the thread.
 */
class BackgroundMappings {

    static final List<String> threads = new CopyOnWriteArrayList<>()
    static final List<ClassLoader> loaders = new CopyOnWriteArrayList<>()
    static volatile CountDownLatch hold
    static volatile ReentrantLock lock

    static void reset() {
        threads.clear()
        loaders.clear()
        hold = null
        lock = null
    }

    static String table(String name) {
        Thread thread = Thread.currentThread()
        threads << thread.name
        loaders << thread.contextClassLoader
        CountDownLatch latch = hold
        if (latch != null && !latch.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException('The mapping was not released')
        }
        ReentrantLock locked = lock
        if (locked != null) {
            locked.lock()
            locked.unlock()
        }
        (thread.name == BackgroundMappingContext.THREAD_NAME ? 'background_' : 'foreground_') + name
    }
}

/** A custom type that maps nothing. */
class BackgroundMappingUnusedType implements CustomTypeMarshaller<Object, Object, Object> {

    @Override
    boolean supports(MappingContext context) {
        false
    }

    @Override
    boolean supports(Datastore datastore) {
        false
    }

    @Override
    Class<Object> getTargetType() {
        Object
    }

    @Override
    Object write(PersistentProperty property, Object value, Object nativeTarget) {
        nativeTarget
    }

    @Override
    Object query(PersistentProperty property, Query.PropertyCriterion criterion, Object nativeQuery) {
        nativeQuery
    }

    @Override
    Object read(PersistentProperty property, Object source) {
        null
    }
}

@Entity
class BackgroundMappedNovel implements GormEntity<BackgroundMappedNovel> {

    Long id
    Long version
    String title

    static mapping = {
        table BackgroundMappings.table('novel')
    }
}

@Entity
class BackgroundMappedStory implements GormEntity<BackgroundMappedStory> {

    Long id
    Long version
    String title
}

@Entity
class BackgroundUnmappableNovel implements GormEntity<BackgroundUnmappableNovel> {

    Long id
    Long version
    String title

    static mapping = {
        BackgroundMappings.table('unmappable_novel')
        throw new IllegalStateException('BackgroundUnmappableNovel cannot be mapped')
    }
}
