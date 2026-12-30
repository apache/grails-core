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

import groovy.transform.CompileStatic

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

    void "the wrapper still declares the interfaces of the Hibernate proxy class"() {
        when:
        Class<?> proxyClass = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        then: 'code that looks for HibernateProxy among Class#getInterfaces() keeps recognising the proxy'
        proxyClass.interfaces.contains(HibernateProxy)
        ProxyConfiguration.isAssignableFrom(proxyClass)
    }

    void 'an interface-only proxy can be built without a Groovy superclass method'() {
        given:
        Class[] interfaces = [HibernateProxy, Runnable]

        when:
        Class wrapper = builder.build('InterfaceProxyEntity', InterfaceProxyEntity, interfaces)

        then:
        wrapper.interfaces.toList().containsAll(interfaces.toList())
        wrapper.getConstructor().newInstance() instanceof ProxyConfiguration
        !wrapper.methods*.name.contains('getMetaClass')
    }

    void "the wrapper answers the entity's MetaClass before an interceptor is assigned"() {
        given:
        Class<?> proxyClass = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        when: 'the proxy is built the way a trait initializer sees it, with no interceptor'
        def proxy = proxyClass.getDeclaredConstructor().newInstance()

        then:
        proxy.getMetaClass() == InvokerHelper.getMetaClass(GroovyProxyBuilderEntity)
    }

    void 'the wrapper forwards constructor arguments and uses the installed interceptor for getMetaClass'() {
        given:
        def wrapper = builder.build('ConstructorEntity', ProxyConstructorEntity, INTERFACES)
        def assigned = InvokerHelper.getMetaClass(String)

        when:
        def proxy = wrapper.getConstructor(Long.TYPE, Double.TYPE, String).newInstance(4L, 2.5d, 'item')

        then:
        proxy.@constructed == 'item:4:2.5'
        proxy.@duringConstruction == InvokerHelper.getMetaClass(ProxyConstructorEntity)
        wrapper.declaredMethods.findAll { !it.synthetic }*.name == ['getMetaClass']
        wrapper.classLoader.is(ProxyConstructorEntity.classLoader)

        when:
        def answer = installInterceptorAndReadMetaClass((ProxyConfiguration) proxy, assigned)

        then:
        // Groovy may expose a HandleMetaClass around the interceptor's result.
        answer.theClass == String
        answer == assigned
    }

    void 'an overload of getMetaClass declared by #entity.simpleName falls back to the MetaClass of the entity'() {
        given:
        def wrapper = builder.build(entity.simpleName, entity, INTERFACES)
        def proxy = wrapper.getConstructor().newInstance()

        expect: 'the stock proxy has no interceptor yet and answers null'
        wrapper.getMethod('getMetaClass', String).invoke(proxy, 'key') == InvokerHelper.getMetaClass(entity)
        wrapper.getMethod('getMetaClass').invoke(proxy) == InvokerHelper.getMetaClass(entity)
        wrapper.interfaces.toList().containsAll(INTERFACES.toList())

        where:
        entity << [MetaClassOverloadEntity, MetaClassOverloadChildEntity, MetaClassDefaultOverloadEntity]
    }

    void 'an overload that cannot be overridden keeps the generated getMetaClass'() {
        given:
        def wrapper = builder.build('FinalOverloadEntity', FinalMetaClassOverloadEntity, INTERFACES)
        def proxy = wrapper.getConstructor().newInstance()

        expect:
        wrapper.declaredMethods.findAll { !it.synthetic }*.name == ['getMetaClass']
        proxy.getMetaClass() == InvokerHelper.getMetaClass(FinalMetaClassOverloadEntity)
    }

    @CompileStatic
    private static MetaClass installInterceptorAndReadMetaClass(ProxyConfiguration proxy, MetaClass assigned) {
        proxy.$$_hibernate_set_interceptor((instance, method, args) -> method.name == 'getMetaClass' ? assigned : null)
        ((GroovyObject) proxy).getMetaClass()
    }

    void "the wrapper is loaded through the same state as the stock proxy class, so building twice gives one class"() {
        when:
        Class<?> first = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)
        Class<?> second = builder.build('GroovyProxyBuilderEntity', GroovyProxyBuilderEntity, INTERFACES)

        then:
        first.is(second)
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

class InterfaceProxyEntity {}

class ProxyConstructorEntity {
    public final String constructed
    public final MetaClass duringConstruction

    protected ProxyConstructorEntity(long id, double amount, String name) {
        constructed = "$name:$id:$amount"
        duringConstruction = getMetaClass()
    }
}

class MetaClassOverloadEntity {
    Long id

    MetaClass getMetaClass(String key) { null }
}

class MetaClassOverloadChildEntity extends MetaClassOverloadEntity {}

interface MetaClassOverloadContract {

    default MetaClass getMetaClass(String key) { null }
}

class MetaClassDefaultOverloadEntity implements MetaClassOverloadContract {
    Long id
}

class FinalMetaClassOverloadEntity {
    Long id

    final MetaClass getMetaClass(String key) { null }
}
