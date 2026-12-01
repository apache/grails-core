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

import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.CompileStatic

import org.hibernate.boot.registry.BootstrapServiceRegistry
import org.hibernate.boot.registry.StandardServiceInitiator
import org.hibernate.boot.registry.StandardServiceRegistryBuilder
import org.hibernate.bytecode.spi.BasicProxyFactory
import org.hibernate.bytecode.spi.ProxyFactoryFactory
import org.hibernate.cfg.Environment
import org.hibernate.dialect.H2Dialect
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.proxy.HibernateProxy
import org.hibernate.proxy.ProxyFactory
import org.hibernate.service.spi.ServiceRegistryImplementor
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.proxy.ByteBuddyGroovyInterceptor

/**
 * A configuration class set with {@code hibernate.configClass} can register a Hibernate {@link ProxyFactoryFactory} of
 * its own in {@code createStandardServiceRegistryBuilder}, as it could before Grails 8. GORM then builds the entity
 * proxies with that factory rather than with its Groovy-aware one.
 */
class HibernateMappingContextConfigurationProxyFactorySpec extends Specification {

    HibernateDatastore datastore

    void cleanup() {
        datastore?.close()
        ApplicationProxyFactoryFactory.BUILT.set(0)
    }

    void "a proxy factory that a configuration class registers with #registration builds the proxies"() {
        given:
        datastore = createDatastore(configClass)

        when:
        Class<?> lazyInitializerType = loadProxyLazyInitializerType()

        then:
        ApplicationProxyFactoryFactory.BUILT.get() > 0
        !ByteBuddyGroovyInterceptor.isAssignableFrom(lazyInitializerType)

        where:
        registration   | configClass
        'addInitiator' | InitiatorProxyFactoryConfiguration
        'addService'   | ServiceProxyFactoryConfiguration
    }

    void "a configuration class that registers no proxy factory gets GORM's Groovy-aware proxies"() {
        given:
        datastore = createDatastore(HibernateMappingContextConfiguration)

        when:
        Class<?> lazyInitializerType = loadProxyLazyInitializerType()

        then:
        ApplicationProxyFactoryFactory.BUILT.get() == 0
        ByteBuddyGroovyInterceptor.isAssignableFrom(lazyInitializerType)
    }

    private static HibernateDatastore createDatastore(Class<?> configClass) {
        Map config = [
                'dataSource.url'        : "jdbc:h2:mem:proxyFactory${configClass.simpleName};LOCK_TIMEOUT=10000",
                'dataSource.dialect'    : H2Dialect.name,
                'hibernate.hbm2ddl.auto': 'create',
                'hibernate.configClass' : configClass,
        ]
        new HibernateDatastore(DatastoreUtils.createPropertyResolver(config), ProxyFactoryBook)
    }

    private static Class<?> loadProxyLazyInitializerType() {
        (Class<?>) ProxyFactoryBook.withTransaction {
            Long id = new ProxyFactoryBook(title: 'Proxies').save(flush: true, failOnError: true).id
            ProxyFactoryBook.withSession { it.clear() }
            lazyInitializerTypeOf(ProxyFactoryBook.load(id))
        }
    }

    // Read without Groovy dispatch through the proxy, which may initialize it
    @CompileStatic
    private static Class<?> lazyInitializerTypeOf(Object proxy) {
        ((HibernateProxy) proxy).getHibernateLazyInitializer().getClass()
    }
}

@Entity
class ProxyFactoryBook {
    String title
}

/**
 * An application's proxy factory: Hibernate's own, which counts the proxy factories it builds.
 */
class ApplicationProxyFactoryFactory implements ProxyFactoryFactory {

    static final AtomicInteger BUILT = new AtomicInteger()

    private final ProxyFactoryFactory hibernateProxyFactoryFactory = Environment.bytecodeProvider.proxyFactoryFactory

    @Override
    ProxyFactory buildProxyFactory(SessionFactoryImplementor sessionFactory) {
        BUILT.incrementAndGet()
        hibernateProxyFactoryFactory.buildProxyFactory(sessionFactory)
    }

    @Override
    BasicProxyFactory buildBasicProxyFactory(Class superClass, Class[] interfaces) {
        hibernateProxyFactoryFactory.buildBasicProxyFactory(superClass, interfaces)
    }

    @Override
    BasicProxyFactory buildBasicProxyFactory(Class superClassOrInterface) {
        hibernateProxyFactoryFactory.buildBasicProxyFactory(superClassOrInterface)
    }
}

class ApplicationProxyFactoryFactoryInitiator implements StandardServiceInitiator<ProxyFactoryFactory> {

    @Override
    Class<ProxyFactoryFactory> getServiceInitiated() {
        ProxyFactoryFactory
    }

    @Override
    ProxyFactoryFactory initiateService(Map configurationValues, ServiceRegistryImplementor registry) {
        new ApplicationProxyFactoryFactory()
    }
}

class InitiatorProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        super.createStandardServiceRegistryBuilder(bootstrapServiceRegistry).addInitiator(new ApplicationProxyFactoryFactoryInitiator())
    }
}

class ServiceProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        super.createStandardServiceRegistryBuilder(bootstrapServiceRegistry).addService(ProxyFactoryFactory, new ApplicationProxyFactoryFactory())
    }
}
