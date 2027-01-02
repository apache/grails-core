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
package org.grails.orm.hibernate.proxy

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import org.codehaus.groovy.runtime.InvokerHelper
import org.hibernate.HibernateException
import org.hibernate.bytecode.internal.bytebuddy.ByteBuddyState
import org.hibernate.proxy.HibernateProxy
import org.hibernate.proxy.ProxyConfiguration
import org.hibernate.proxy.pojo.bytebuddy.ByteBuddyProxyHelper
import spock.lang.Specification

class GroovyProxyClassBuilderSpec extends Specification {

    private static final Class[] INTERFACES = [HibernateProxy] as Class[]

    ByteBuddyState state = new ByteBuddyState()
    ByteBuddyProxyHelper helper = new ByteBuddyProxyHelper(state)
    GroovyProxyClassBuilder builder = new GroovyProxyClassBuilder(helper, state)

    void "a Groovy entity gets a wrapper around the Hibernate proxy class that overrides getMetaClass()"() {
        when:
        Class<?> proxyClass = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)
        Class<?> stock = helper.buildProxy(GroovyProxyBuilderEntity, INTERFACES)

        then:
        proxyClass != stock
        stock.isAssignableFrom(proxyClass)
        GroovyProxyBuilderEntity.isAssignableFrom(proxyClass)
        proxyClass.getMethod('getMetaClass').declaringClass == proxyClass
    }

    void "the wrapper declares getMetaClass() and the constructors of the Hibernate proxy class, and nothing else"() {
        when:
        Class<?> proxyClass = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)
        Class<?> stock = proxyClass.superclass

        then: 'every other method is the one the Hibernate proxy class overrides'
        List<Method> methods = proxyClass.declaredMethods.findAll { Method method -> !method.synthetic }
        methods*.name == ['getMetaClass']
        methods[0].returnType == MetaClass
        proxyClass.declaredFields.findAll { Field field -> !field.synthetic }.empty
        proxyClass.declaredConstructors*.parameterTypes*.toList() == stock.declaredConstructors*.parameterTypes*.toList()
    }

    void "the wrapper still declares the interfaces of the Hibernate proxy class"() {
        when:
        Class<?> proxyClass = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        then: 'code that looks for HibernateProxy among Class#getInterfaces() keeps recognising the proxy'
        proxyClass.interfaces.contains(HibernateProxy)
        ProxyConfiguration.isAssignableFrom(proxyClass)
    }

    void "the wrapper answers the entity's MetaClass before an interceptor is assigned"() {
        given:
        Class<?> proxyClass = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        when: 'the proxy is built the way a trait initializer sees it, with no interceptor'
        def proxy = proxyClass.getDeclaredConstructor().newInstance()

        then:
        proxy.getMetaClass() == InvokerHelper.getMetaClass(GroovyProxyBuilderEntity)
    }

    void "building the proxy class of an entity initializes no class, and creating its first proxy initializes them"() {
        when:
        Class<?> proxyClass = builder.build('GroovyProxyInitializedEntity', GroovyProxyInitializedEntity, INTERFACES)

        then: 'the entity class was not initialized, so neither were the proxy classes that extend it'
        !GroovyProxyClassInitializations.INITIALIZED.contains('GroovyProxyInitializedEntity')

        when:
        def proxy = proxyClass.getDeclaredConstructor().newInstance()

        then: 'the classes were initialized before the proxy was created, and it answers the entity MetaClass'
        GroovyProxyClassInitializations.INITIALIZED.contains('GroovyProxyInitializedEntity')
        proxy.getMetaClass() == InvokerHelper.getMetaClass(GroovyProxyInitializedEntity)
    }

    void "building the proxy class of an entity twice gives one class"() {
        when:
        Class<?> first = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)
        Class<?> second = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        then:
        first.is(second)
    }

    void "builders of different states share the classes of an entity, which the class loader of the entity holds"() {
        given: 'a builder with a state and a proxy helper of its own, as a second data source or provider would have'
        ByteBuddyState otherState = new ByteBuddyState()
        GroovyProxyClassBuilder otherBuilder = new GroovyProxyClassBuilder(new ByteBuddyProxyHelper(otherState), otherState)

        when:
        Class<?> first = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)
        Class<?> second = otherBuilder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        then: 'both have the class named after the stock proxy class of the entity'
        first.is(second)
        first.name == GroovyProxyBuilderEntity.name + '$HibernateProxy$GroovyProxy'
        first.classLoader.is(GroovyProxyBuilderEntity.classLoader)
    }

    void "building the proxy class of an entity initializes no class its methods name, and only the enums of their annotations"() {
        when:
        builder.build('GroovyProxySignatureEntity', GroovyProxySignatureEntity, INTERFACES)

        then: 'neither the entity nor a class its methods take or answer is initialized'
        !GroovyProxyClassInitializations.INITIALIZED.contains('GroovyProxySignatureEntity')
        !GroovyProxyClassInitializations.INITIALIZED.contains('GroovyProxyArgument')

        and: 'the Hibernate proxy class carries the annotations of the methods it overrides, whose enum values are initialized'
        GroovyProxyClassInitializations.INITIALIZED.contains('GroovyProxyLevel')
    }

    void "a proxy class generated ahead is the class the builder of a proxy factory is given"() {
        when:
        boolean failed = builder.generateAhead('GroovyProxyAheadEntity', GroovyProxyAheadEntity, INTERFACES)
        Class<?> built = new GroovyProxyClassBuilder(new ByteBuddyProxyHelper(new ByteBuddyState()), new ByteBuddyState())
                .build('GroovyProxyAheadEntity', GroovyProxyAheadEntity, INTERFACES)

        then:
        !failed
        GroovyProxyAheadEntity.isAssignableFrom(built)
        built.getMethod('getMetaClass').declaringClass == built
    }

    void "what generating a proxy class ahead threw is thrown for the class until it is released"() {
        given: 'a proxy helper that cannot build the proxy class of the entity'
        IllegalStateException failure = new IllegalStateException('cannot generate the proxy class')
        ByteBuddyProxyHelper failingHelper = Mock(ByteBuddyProxyHelper)
        GroovyProxyClassBuilder failingBuilder = new GroovyProxyClassBuilder(failingHelper, state)

        when:
        boolean failed = failingBuilder.generateAhead('GroovyProxyFailingEntity', GroovyProxyFailingEntity, INTERFACES)

        then:
        1 * failingHelper.buildProxy(GroovyProxyFailingEntity, INTERFACES) >> { throw failure }
        failed

        when: 'a proxy factory asks for the class, with a builder that could generate it'
        builder.build('GroovyProxyFailingEntity', GroovyProxyFailingEntity, INTERFACES)

        then: 'it is given what the generation ahead threw, and nothing is generated again'
        IllegalStateException thrownAgain = thrown()
        thrownAgain.is(failure)
        0 * failingHelper._

        when: 'the failure is released'
        GroovyProxyClassBuilder.release(GroovyProxyFailingEntity, INTERFACES)
        Class<?> built = builder.build('GroovyProxyFailingEntity', GroovyProxyFailingEntity, INTERFACES)

        then: 'the class is generated again'
        GroovyProxyFailingEntity.isAssignableFrom(built)

        cleanup:
        GroovyProxyClassBuilder.release(GroovyProxyFailingEntity, INTERFACES)
    }

    void "a failure of a proxy class that is not generated ahead is not kept"() {
        given:
        IllegalStateException failure = new IllegalStateException('cannot generate the proxy class')
        ByteBuddyProxyHelper failingHelper = Mock(ByteBuddyProxyHelper)

        when:
        new GroovyProxyClassBuilder(failingHelper, state).build('GroovyProxyNotKeptEntity', GroovyProxyNotKeptEntity, INTERFACES)

        then:
        1 * failingHelper.buildProxy(GroovyProxyNotKeptEntity, INTERFACES) >> { throw failure }
        IllegalStateException thrownFirst = thrown()
        thrownFirst.is(failure)

        when:
        Class<?> built = builder.build('GroovyProxyNotKeptEntity', GroovyProxyNotKeptEntity, INTERFACES)

        then:
        GroovyProxyNotKeptEntity.isAssignableFrom(built)
    }

    void "threads that need the proxy class of an entity at once are given the class one of them generated"() {
        given: 'a proxy helper that holds the first generation until it is released'
        BlockingProxyHelper blockingHelper = new BlockingProxyHelper(state)
        GroovyProxyClassBuilder blockingBuilder = new GroovyProxyClassBuilder(blockingHelper, state)
        List<Class<?>> results = new CopyOnWriteArrayList<>()
        Thread first = Thread.start {
            results << blockingBuilder.build('GroovyProxyConcurrentEntity', GroovyProxyConcurrentEntity, INTERFACES)
        }

        when: 'a second thread asks for the class while the first generates it'
        assert blockingHelper.entered.await(30, TimeUnit.SECONDS)
        Thread second = Thread.start {
            results << blockingBuilder.build('GroovyProxyConcurrentEntity', GroovyProxyConcurrentEntity, INTERFACES)
        }
        waitUntilWaiting(second)
        blockingHelper.release.countDown()
        first.join(30_000)
        second.join(30_000)

        then: 'the class was generated once, and both threads were given it'
        blockingHelper.calls.get() == 1
        results.size() == 2
        results[0].is(results[1])
    }

    private static void waitUntilWaiting(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (thread.state != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        assert thread.state == Thread.State.WAITING
    }

    void "an entity that is not a Groovy object keeps the Hibernate proxy class"() {
        given:
        Class<?> stock = Mock(ProxyConfiguration).getClass()
        def stockHelper = Mock(ByteBuddyProxyHelper) {
            buildProxy(Object, _ as Class[]) >> stock
        }

        expect:
        new GroovyProxyClassBuilder(stockHelper, state).build('PlainEntity', Object, INTERFACES).is(stock)
    }

    void "a proxy class that cannot take an interceptor fails when it is built, naming the entity"() {
        given:
        def stockHelper = Mock(ByteBuddyProxyHelper) {
            buildProxy(Object, _ as Class[]) >> String
        }

        when:
        new GroovyProxyClassBuilder(stockHelper, state).build('PlainEntity', Object, INTERFACES)

        then:
        HibernateException e = thrown()
        e.message.contains('PlainEntity')
        e.message.contains('ProxyConfiguration')
    }
}

class GroovyProxyBuilderEntity {
    Long id
}

class GroovyProxyAheadEntity {
    Long id
}

class GroovyProxySignatureEntity {

    static {
        GroovyProxyClassInitializations.INITIALIZED.add('GroovyProxySignatureEntity')
    }

    Long id

    @GroovyProxyMarked(GroovyProxyLevel.HIGH)
    GroovyProxyArgument convert(GroovyProxyArgument argument) {
        argument
    }
}

class GroovyProxyArgument {

    static {
        GroovyProxyClassInitializations.INITIALIZED.add('GroovyProxyArgument')
    }
}

enum GroovyProxyLevel {
    LOW, HIGH

    static {
        GroovyProxyClassInitializations.INITIALIZED.add('GroovyProxyLevel')
    }
}

@Retention(RetentionPolicy.RUNTIME)
@interface GroovyProxyMarked {
    GroovyProxyLevel value()
}

class GroovyProxyFailingEntity {
    Long id
}

class GroovyProxyNotKeptEntity {
    Long id
}

class GroovyProxyConcurrentEntity {
    Long id
}

/**
 * A proxy helper that counts the proxy classes it builds and holds the first build until it is released.
 */
class BlockingProxyHelper extends ByteBuddyProxyHelper {

    final CountDownLatch entered = new CountDownLatch(1)
    final CountDownLatch release = new CountDownLatch(1)
    final AtomicInteger calls = new AtomicInteger()

    BlockingProxyHelper(ByteBuddyState state) {
        super(state)
    }

    @Override
    Class<?> buildProxy(Class<?> persistentClass, Class<?>[] interfaces) {
        calls.incrementAndGet()
        entered.countDown()
        if (!release.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException('The generation was not released')
        }
        super.buildProxy(persistentClass, interfaces)
    }
}

class GroovyProxyInitializedEntity {

    static {
        GroovyProxyClassInitializations.INITIALIZED.add('GroovyProxyInitializedEntity')
    }

    Long id
}

/**
 * The entity classes whose static initializer has run, kept apart from them so that reading it initializes none.
 */
class GroovyProxyClassInitializations {

    static final Set<String> INITIALIZED = ConcurrentHashMap.newKeySet()
}
