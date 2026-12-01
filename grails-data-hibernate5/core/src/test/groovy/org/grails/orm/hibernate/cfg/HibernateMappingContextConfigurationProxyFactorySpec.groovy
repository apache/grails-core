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
import java.util.concurrent.atomic.AtomicInteger

import groovy.transform.CompileStatic

import org.hibernate.boot.Metadata
import org.hibernate.boot.registry.BootstrapServiceRegistry
import org.hibernate.boot.registry.BootstrapServiceRegistryBuilder
import org.hibernate.boot.registry.StandardServiceInitiator
import org.hibernate.boot.registry.StandardServiceRegistryBuilder
import org.hibernate.bytecode.spi.BasicProxyFactory
import org.hibernate.bytecode.spi.ProxyFactoryFactory
import org.hibernate.cfg.Environment
import org.hibernate.dialect.H2Dialect
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.integrator.spi.ServiceContributingIntegrator
import org.hibernate.proxy.HibernateProxy
import org.hibernate.proxy.ProxyFactory
import org.hibernate.service.spi.Configurable
import org.hibernate.service.spi.ServiceRegistryAwareService
import org.hibernate.service.spi.ServiceRegistryImplementor
import org.hibernate.service.spi.SessionFactoryServiceRegistry
import org.hibernate.service.spi.Startable
import org.hibernate.service.spi.Stoppable
import spock.lang.Specification

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.DatastoreUtils
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.proxy.ByteBuddyGroovyInterceptor

/**
 * A configuration class set with {@code hibernate.configClass} can register a Hibernate {@link ProxyFactoryFactory} of
 * its own in {@code createStandardServiceRegistryBuilder}, as it could before Grails 8. GORM then builds the entity
 * proxies with that factory rather than with its Groovy-aware one, whether the override builds on the builder of the
 * superclass method or returns a builder of its own. GORM's factory still replaces one that is contributed when the
 * registry is built, as a library on the classpath does. Such a factory replaces one that the configuration class
 * registered with {@code addInitiator}, and not one it registered with {@code addService}, as before Grails 8.
 */
class HibernateMappingContextConfigurationProxyFactorySpec extends Specification {

    HibernateDatastore datastore

    void cleanup() {
        datastore?.close()
        ApplicationProxyFactoryFactory.BUILT.set(0)
        LibraryProxyFactoryFactory.BUILT.set(0)
        LifecycleProxyFactoryFactory.EVENTS.clear()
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
        registration                           | configClass
        'addInitiator'                         | InitiatorProxyFactoryConfiguration
        'addService'                           | ServiceProxyFactoryConfiguration
        'addInitiator on a builder it creates' | OwnBuilderInitiatorProxyFactoryConfiguration
        'addService on a builder it creates'   | OwnBuilderServiceProxyFactoryConfiguration
    }

    void "a configuration class that registers no proxy factory gets GORM's Groovy-aware proxies"() {
        given:
        datastore = createDatastore(HibernateMappingContextConfiguration)

        when:
        Class<?> lazyInitializerType = loadProxyLazyInitializerType()

        then:
        ByteBuddyGroovyInterceptor.isAssignableFrom(lazyInitializerType)
    }

    void "GORM's proxy factory replaces one that is contributed when the service registry is built"() {
        given:
        datastore = createDatastore(ContributedProxyFactoryConfiguration)

        when:
        Class<?> lazyInitializerType = loadProxyLazyInitializerType()

        then:
        LibraryProxyFactoryFactory.BUILT.get() == 0
        ByteBuddyGroovyInterceptor.isAssignableFrom(lazyInitializerType)
    }

    void "a proxy factory contributed when the service registry is built #result one that a configuration class registers with #registration"() {
        given:
        datastore = createDatastore(configClass)

        when:
        Class<?> lazyInitializerType = loadProxyLazyInitializerType()

        then:
        (ApplicationProxyFactoryFactory.BUILT.get() > 0) == !replaced
        (LibraryProxyFactoryFactory.BUILT.get() > 0) == replaced
        !ByteBuddyGroovyInterceptor.isAssignableFrom(lazyInitializerType)

        where:
        registration   | configClass                                      | replaced
        'addInitiator' | InitiatorAndContributedProxyFactoryConfiguration | true
        'addService'   | ServiceAndContributedProxyFactoryConfiguration   | false

        result = replaced ? 'replaces' : 'does not replace'
    }

    void "a proxy factory that an initiator creates is injected, configured, started and stopped as a Hibernate service is"() {
        given:
        datastore = createDatastore(LifecycleProxyFactoryConfiguration)

        when:
        loadProxyLazyInitializerType()

        then:
        LifecycleProxyFactoryFactory.EVENTS == ['injectServices', 'configure create', 'start', 'buildProxyFactory']

        when:
        datastore.close()
        datastore = null

        then:
        LifecycleProxyFactoryFactory.EVENTS.last() == 'stop'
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

class OwnBuilderInitiatorProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        new StandardServiceRegistryBuilder(bootstrapServiceRegistry).addInitiator(new ApplicationProxyFactoryFactoryInitiator())
    }
}

class OwnBuilderServiceProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        new StandardServiceRegistryBuilder(bootstrapServiceRegistry).addService(ProxyFactoryFactory, new ApplicationProxyFactoryFactory())
    }
}

/**
 * Contributes a proxy factory the way a library on the classpath does: when the service registry is built.
 */
class ContributedProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected BootstrapServiceRegistryBuilder createBootstrapServiceRegistryBuilder() {
        super.createBootstrapServiceRegistryBuilder().applyIntegrator(new ProxyFactoryContributingIntegrator())
    }
}

class ProxyFactoryContributingIntegrator implements ServiceContributingIntegrator {

    @Override
    void prepareServices(StandardServiceRegistryBuilder serviceRegistryBuilder) {
        serviceRegistryBuilder.addInitiator(new LibraryProxyFactoryFactoryInitiator())
    }

    @Override
    void integrate(Metadata metadata, SessionFactoryImplementor sessionFactory, SessionFactoryServiceRegistry serviceRegistry) {
    }

    @Override
    void disintegrate(SessionFactoryImplementor sessionFactory, SessionFactoryServiceRegistry serviceRegistry) {
    }
}

/**
 * The proxy factory of a library: Hibernate's own, which counts the proxy factories it builds apart from the application's.
 */
class LibraryProxyFactoryFactory extends ApplicationProxyFactoryFactory {

    static final AtomicInteger BUILT = new AtomicInteger()

    @Override
    ProxyFactory buildProxyFactory(SessionFactoryImplementor sessionFactory) {
        BUILT.incrementAndGet()
        Environment.bytecodeProvider.proxyFactoryFactory.buildProxyFactory(sessionFactory)
    }
}

class LibraryProxyFactoryFactoryInitiator implements StandardServiceInitiator<ProxyFactoryFactory> {

    @Override
    Class<ProxyFactoryFactory> getServiceInitiated() {
        ProxyFactoryFactory
    }

    @Override
    ProxyFactoryFactory initiateService(Map configurationValues, ServiceRegistryImplementor registry) {
        new LibraryProxyFactoryFactory()
    }
}

class InitiatorAndContributedProxyFactoryConfiguration extends ContributedProxyFactoryConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        super.createStandardServiceRegistryBuilder(bootstrapServiceRegistry).addInitiator(new ApplicationProxyFactoryFactoryInitiator())
    }
}

class ServiceAndContributedProxyFactoryConfiguration extends ContributedProxyFactoryConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        super.createStandardServiceRegistryBuilder(bootstrapServiceRegistry).addService(ProxyFactoryFactory, new ApplicationProxyFactoryFactory())
    }
}

/**
 * A proxy factory that records the calls Hibernate makes to a service it initiates.
 */
class LifecycleProxyFactoryFactory extends ApplicationProxyFactoryFactory implements ServiceRegistryAwareService, Configurable, Startable, Stoppable {

    static final List<String> EVENTS = new CopyOnWriteArrayList<String>()

    @Override
    void injectServices(ServiceRegistryImplementor serviceRegistry) {
        EVENTS << 'injectServices'
    }

    @Override
    void configure(Map configurationValues) {
        EVENTS << "configure ${configurationValues['hibernate.hbm2ddl.auto']}".toString()
    }

    @Override
    void start() {
        EVENTS << 'start'
    }

    @Override
    ProxyFactory buildProxyFactory(SessionFactoryImplementor sessionFactory) {
        EVENTS << 'buildProxyFactory'
        super.buildProxyFactory(sessionFactory)
    }

    @Override
    void stop() {
        EVENTS << 'stop'
    }
}

class LifecycleProxyFactoryConfiguration extends HibernateMappingContextConfiguration {

    @Override
    protected StandardServiceRegistryBuilder createStandardServiceRegistryBuilder(BootstrapServiceRegistry bootstrapServiceRegistry) {
        super.createStandardServiceRegistryBuilder(bootstrapServiceRegistry).addInitiator(new LifecycleProxyFactoryInitiator())
    }
}

class LifecycleProxyFactoryInitiator implements StandardServiceInitiator<ProxyFactoryFactory> {

    @Override
    Class<ProxyFactoryFactory> getServiceInitiated() {
        ProxyFactoryFactory
    }

    @Override
    ProxyFactoryFactory initiateService(Map configurationValues, ServiceRegistryImplementor registry) {
        new LifecycleProxyFactoryFactory()
    }
}
