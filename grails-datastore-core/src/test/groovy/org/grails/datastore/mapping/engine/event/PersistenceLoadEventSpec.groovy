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
package org.grails.datastore.mapping.engine.event

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import org.springframework.context.ApplicationEvent
import org.springframework.context.ApplicationListener
import org.springframework.context.support.GenericApplicationContext
import spock.lang.AutoCleanup
import spock.lang.Specification

import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.engine.EntityAccess
import org.grails.datastore.mapping.engine.event.earlier.AbstractPersistenceEvent as EarlierPersistenceEvent
import org.grails.datastore.mapping.engine.event.earlier.PostLoadEvent as EarlierPostLoadEvent
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.proxy.ProxyHandler

class PersistenceLoadEventSpec extends Specification {

    @AutoCleanup
    GenericApplicationContext context = new GenericApplicationContext()

    PersistentEntity persistentEntity = Stub()
    MappingContext mappingContext = Mock()
    Datastore datastore = Stub()

    def setup() {
        ProxyHandler proxyHandler = Stub {
            unwrap(_) >> { List arguments -> arguments[0] }
        }
        mappingContext.proxyHandler >> proxyHandler
        datastore.mappingContext >> mappingContext
        context.refresh()
    }

    def 'the entity access of an event is created when it is first asked for'() {
        given:
        mappingContext.getPersistentEntity(String.name) >> persistentEntity
        EntityAccess access = Stub()

        when: 'the event is built'
        def event = new PostLoadEvent(datastore, 'loaded')

        then:
        0 * mappingContext.createEntityAccess(_, _)
        event.entity.is(persistentEntity)
        event.entityObject == 'loaded'

        when: 'the access is asked for twice'
        def first = event.entityAccess
        def second = event.entityAccess

        then:
        1 * mappingContext.createEntityAccess(persistentEntity, 'loaded') >> access
        first.is(access)
        second.is(access)
    }

    def 'an event that reports another source creates its entity access'() {
        given:
        mappingContext.getPersistentEntity(String.name) >> persistentEntity
        EntityAccess access = Stub()
        mappingContext.createEntityAccess(persistentEntity, 'loaded') >> access

        when:
        def event = new OtherSourcePostLoadEvent(datastore, 'loaded')

        then:
        event.source == 'other'
        event.entityAccess.is(access)
    }

    def 'listeners that ask at the same time get the same entity access'() {
        given: 'accesses that take long enough to create for all listeners to ask for one'
        int listeners = 8
        def created = new AtomicInteger()
        MappingContext slowContext = Stub {
            getProxyHandler() >> Stub(ProxyHandler) {
                unwrap(_) >> { List arguments -> arguments[0] }
            }
            getPersistentEntity(_) >> persistentEntity
            createEntityAccess(_, _) >> {
                created.incrementAndGet()
                sleep(50)
                Stub(EntityAccess)
            }
        }
        def event = new PostLoadEvent(Stub(Datastore) { getMappingContext() >> slowContext }, 'loaded')
        def barrier = new CyclicBarrier(listeners)
        def executor = Executors.newFixedThreadPool(listeners)

        when:
        def accesses = (1..listeners).collect {
            executor.submit({
                barrier.await(10, TimeUnit.SECONDS)
                event.entityAccess
            } as Callable<EntityAccess>)
        }*.get(10, TimeUnit.SECONDS)

        then:
        created.get() == 1
        accesses.every { it != null && it.is(accesses[0]) }

        cleanup:
        executor.shutdownNow()
    }

    def 'an event for an object that is not an entity has no entity access'() {
        when:
        def event = new PreLoadEvent(datastore, 'loaded')

        then:
        event.entity == null
        event.entityAccess == null
        0 * mappingContext.createEntityAccess(_, _)
    }

    def 'an event built with an entity and no access has none'() {
        when:
        def event = new PreLoadEvent((Object) datastore, persistentEntity)

        then:
        event.entityAccess == null
        0 * mappingContext.createEntityAccess(_, _)
    }

    def 'a #type.simpleName for an object that is not an entity can be serialized'() {
        given:
        def keyValueContext = new KeyValueMappingContext('test')
        def event = type.newInstance(Stub(Datastore) { getMappingContext() >> keyValueContext }, 'loaded')
        event.addExcludedListenerName('excluded')
        event.nativeEvent = 'native'
        event.cancel()

        when:
        def restored = roundTrip(event)

        then:
        restored.getClass() == type
        restored.entityObject == 'loaded'
        restored.entity == null
        restored.entityAccess == null
        restored.nativeEvent == 'native'
        restored.cancelled
        restored.isListenerExcluded('excluded')

        where:
        type << [PreLoadEvent, PostLoadEvent]
    }

    def 'a serialized event takes its entity access along, whether it was asked for or not'() {
        given:
        def entity = SerializableAnswers.of(PersistentEntity, [getName: 'entity'])
        def access = SerializableAnswers.of(EntityAccess, [getEntity: 'loaded'])
        mappingContext.getPersistentEntity(String.name) >> entity
        mappingContext.createEntityAccess(entity, 'loaded') >> access
        def event = new PostLoadEvent(datastore, 'loaded')
        if (asked) {
            event.entityAccess
        }

        when:
        def restored = roundTrip(event)

        then:
        restored.entity.name == 'entity'
        restored.entityAccess.entity == 'loaded'

        where:
        asked << [false, true]
    }

    def 'the serialized form of an event is the one of earlier releases'() {
        expect:
        ObjectStreamClass.lookup(AbstractPersistenceEvent).serialVersionUID == 299172175376368427L
    }

    def 'an earlier release reads an event #description'() {
        given:
        def keyValueContext = new KeyValueMappingContext('test')
        def event = new PostLoadEvent(Stub(Datastore) { getMappingContext() >> keyValueContext }, 'loaded')
        excluded.each { event.addExcludedListenerName(it) }

        when:
        def restored = new EarlierReleaseInputStream(serialize(event)).withCloseable { it.readObject() }

        then:
        restored instanceof EarlierPostLoadEvent
        ['first', 'second'].findAll { restored.isListenerExcluded(it) } == excluded

        when:
        restored.addExcludedListenerName('added')

        then:
        restored.isListenerExcluded('added')

        where:
        excluded  | description
        []        | 'without excluded listeners'
        ['first'] | 'with an excluded listener'
    }

    def 'a listener can be excluded from an event read back without any'() {
        given:
        def keyValueContext = new KeyValueMappingContext('test')
        def restored = roundTrip(
                new PostLoadEvent(Stub(Datastore) { getMappingContext() >> keyValueContext }, 'loaded'))

        expect:
        !restored.isListenerExcluded('excluded')

        when:
        restored.addExcludedListenerName('excluded')

        then:
        restored.isListenerExcluded('excluded')
    }

    def 'a listener is excluded only after its name is added'() {
        given:
        def event = new PreLoadEvent(datastore, 'loaded')

        expect:
        !event.isListenerExcluded('first')

        when:
        event.addExcludedListenerName('first')
        event.addExcludedListenerName('second')

        then:
        event.isListenerExcluded('first')
        event.isListenerExcluded('second')
        !event.isListenerExcluded('third')
    }

    def 'load events report their own type to Spring'() {
        expect:
        new PreLoadEvent(datastore, 'loaded').resolvableType.resolve() == PreLoadEvent
        new PostLoadEvent(datastore, 'loaded').resolvableType.resolve() == PostLoadEvent
        new SubclassedPreLoadEvent(datastore, 'loaded').resolvableType.resolve() == SubclassedPreLoadEvent
        new SubclassedPostLoadEvent(datastore, 'loaded').resolvableType.resolve() == SubclassedPostLoadEvent
    }

    def 'Spring delivers a load event to the listeners of its types'() {
        given:
        def all = new RecordingListener<AbstractPersistenceEvent>() { }
        def preLoad = new RecordingListener<PreLoadEvent>() { }
        def postLoad = new RecordingListener<PostLoadEvent>() { }
        def subclassed = new RecordingListener<SubclassedPostLoadEvent>() { }
        [all, preLoad, postLoad, subclassed].each { context.addApplicationListener(it) }
        def events = [
                new PreLoadEvent(datastore, 'loaded'),
                new PostLoadEvent(datastore, 'loaded'),
                new SubclassedPostLoadEvent(datastore, 'loaded')
        ]

        when:
        events.each { context.publishEvent((ApplicationEvent) it) }

        then:
        all.received == events
        preLoad.received == [events[0]]
        postLoad.received == [events[1], events[2]]
        subclassed.received == [events[2]]
    }

    private static AbstractPersistenceEvent roundTrip(AbstractPersistenceEvent event) {
        serialize(event).withObjectInputStream(PersistenceLoadEventSpec.classLoader) {
            it.readObject() as AbstractPersistenceEvent
        }
    }

    private static InputStream serialize(AbstractPersistenceEvent event) {
        def bytes = new ByteArrayOutputStream()
        new ObjectOutputStream(bytes).withCloseable { it.writeObject(event) }
        new ByteArrayInputStream(bytes.toByteArray())
    }
}

/** Reads events into the classes an earlier release has for them. */
class EarlierReleaseInputStream extends ObjectInputStream {

    private static final Map<String, Class<?>> EARLIER = [
            (AbstractPersistenceEvent.name): EarlierPersistenceEvent,
            (PostLoadEvent.name)           : EarlierPostLoadEvent
    ]

    EarlierReleaseInputStream(InputStream input) {
        super(input)
    }

    @Override
    protected Class<?> resolveClass(ObjectStreamClass description) {
        EARLIER[description.name] ?: Class.forName(description.name, false, EarlierReleaseInputStream.classLoader)
    }
}

class SerializableAnswers implements InvocationHandler, Serializable {

    private static final long serialVersionUID = 1

    private final HashMap<String, Object> answers

    private SerializableAnswers(Map<String, Object> answers) {
        this.answers = new HashMap<>(answers)
    }

    static <T> T of(Class<T> type, Map<String, Object> answers) {
        type.cast(Proxy.newProxyInstance(type.classLoader, [type, Serializable] as Class[], new SerializableAnswers(answers)))
    }

    @Override
    Object invoke(Object proxy, Method method, Object[] args) {
        switch (method.name) {
            case 'equals': return proxy.is(args[0])
            case 'hashCode': return System.identityHashCode(proxy)
            default: return answers[method.name]
        }
    }
}

abstract class RecordingListener<E extends ApplicationEvent> implements ApplicationListener<E> {

    final List<E> received = []

    @Override
    void onApplicationEvent(E event) {
        received << event
    }
}

class SubclassedPreLoadEvent extends PreLoadEvent {

    SubclassedPreLoadEvent(Datastore source, Object entity) {
        super(source, entity)
    }
}

class OtherSourcePostLoadEvent extends PostLoadEvent {

    OtherSourcePostLoadEvent(Datastore source, Object entity) {
        super(source, entity)
    }

    @Override
    Object getSource() {
        'other'
    }
}

class SubclassedPostLoadEvent extends PostLoadEvent {

    SubclassedPostLoadEvent(Datastore source, Object entity) {
        super(source, entity)
    }
}
