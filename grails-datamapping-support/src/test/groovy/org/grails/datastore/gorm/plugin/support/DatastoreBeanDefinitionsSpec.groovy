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
package org.grails.datastore.gorm.plugin.support

import java.nio.file.Files
import java.nio.file.Path

import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.expression.StandardBeanExpressionResolver
import org.springframework.context.support.GenericApplicationContext

import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import org.grails.datastore.mapping.core.Datastore
import org.grails.datastore.mapping.services.Service

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

class DatastoreBeanDefinitionsSpec extends Specification {

    @AutoCleanup
    GenericApplicationContext context = new GenericApplicationContext()

    @TempDir
    Path servicesDirectory

    void setup() {
        context.allowBeanDefinitionOverriding = false
    }

    @Unroll
    void 'a name the context has as #registeredAs is not missing, and a definition under it is left out'() {
        given:
        Object provided = new Object()
        register(context, provided)

        expect:
        !DatastoreBeanDefinitions.isMissing(context, 'datastoreBean')

        when:
        boolean registered = DatastoreBeanDefinitions.registerIfMissing(context, 'datastoreBean', new RootBeanDefinition(RegisteredDatastore))
        context.refresh()

        then: 'the context starts without the name being defined twice, and the name is the provided bean'
        !registered
        context.getBean('datastoreBean').is(provided)

        where:
        registeredAs   | register
        'a definition' | { GenericApplicationContext registry, Object bean ->
            registry.registerBeanDefinition('datastoreBean', new RootBeanDefinition(Object, { bean }))
        }
        'a singleton'  | { GenericApplicationContext registry, Object bean ->
            registry.beanFactory.registerSingleton('datastoreBean', bean)
        }
        'an alias'     | { GenericApplicationContext registry, Object bean ->
            registry.registerBeanDefinition('providedBean', new RootBeanDefinition(Object, { bean }))
            registry.registerAlias('providedBean', 'datastoreBean')
        }
    }

    void 'a definition under a free name is registered'() {
        expect:
        DatastoreBeanDefinitions.isMissing(context, 'datastoreBean')

        when:
        boolean registered = DatastoreBeanDefinitions.registerIfMissing(context, 'datastoreBean', new RootBeanDefinition(RegisteredDatastore))
        context.refresh()

        then:
        registered
        context.getBean('datastoreBean') instanceof RegisteredDatastore
    }

    void 'an alias names the bean when the bean is registered and the alias is free'() {
        given:
        context.registerBeanDefinition('registeredDatastore', new RootBeanDefinition(RegisteredDatastore))

        when:
        boolean registered = DatastoreBeanDefinitions.registerAliasIfMissing(context, 'registeredDatastore', 'datastore')
        context.refresh()

        then:
        registered
        context.getBean('datastore').is(context.getBean('registeredDatastore'))
    }

    @Unroll
    void 'an alias is left out when #reason'() {
        given:
        Object provided = new Object()
        if (beanRegistered) {
            context.registerBeanDefinition('registeredDatastore', new RootBeanDefinition(RegisteredDatastore))
        }
        if (aliasTaken) {
            context.registerBeanDefinition('datastore', new RootBeanDefinition(Object, { provided }))
        }

        when:
        boolean registered = DatastoreBeanDefinitions.registerAliasIfMissing(context, 'registeredDatastore', 'datastore')
        context.refresh()

        then:
        !registered
        !context.isAlias('datastore')
        !aliasTaken || context.getBean('datastore').is(provided)

        where:
        reason                             | beanRegistered | aliasTaken
        'the name of the alias is taken'   | true           | true
        'the bean it would name is absent' | false          | false
    }

    void 'the data services the class path declares are named after their class, or the name they give themselves, after the prefix'() {
        given: 'a class loader whose class path declares a service of each kind'
        ClassLoader classLoader = servicesClassLoader([RegisteredBookService, RegisteredNamedService])

        when:
        Map<String, Class<?>> unprefixed = DatastoreBeanDefinitions.dataServices(classLoader, null)
        Map<String, Class<?>> prefixed = DatastoreBeanDefinitions.dataServices(classLoader, 'mongo')

        then: 'each is found, beside the services GORM itself declares'
        unprefixed.findAll { it.value in [RegisteredBookService, RegisteredNamedService] } ==
                [registeredBookService: RegisteredBookService, renamedService: RegisteredNamedService]
        prefixed.findAll { it.value in [RegisteredBookService, RegisteredNamedService] } ==
                [mongoRegisteredBookService: RegisteredBookService, mongoRenamedService: RegisteredNamedService]

        and: 'every name carries the prefix'
        prefixed.keySet().every { it.startsWith('mongo') }
        prefixed.size() == unprefixed.size()
    }

    void 'the bean of a data service is the service the datastore implements'() {
        given:
        RegisteredBookService service = new RegisteredBookService()
        Datastore datastore = Stub(Datastore) {
            getService(RegisteredBookService) >> service
        }
        context.beanFactory.registerSingleton('registeredDatastore', datastore)
        context.registerBeanDefinition('registeredBookService', DatastoreBeanDefinitions.dataService('registeredDatastore', RegisteredBookService))

        when:
        context.refresh()

        then: 'the bean is the datastore\'s service, given the datastore'
        context.getBean('registeredBookService').is(service)
        service.datastore.is(datastore)

        and: 'a lookup by type finds it'
        context.getBeanNamesForType(RegisteredBookService) as List == ['registeredBookService']
    }

    void 'a lookup by type learns what an expression bean is from its definition, without creating the factory bean'() {
        given: 'a definition whose expression names a bean that does not exist'
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory()
        factory.beanExpressionResolver = new StandardBeanExpressionResolver()
        factory.registerBeanDefinition('registeredTransactionManager',
                DatastoreBeanDefinitions.instanceOf(RegisteredTransactionManager, '#{missingDatastore.transactionManager}'))

        expect:
        factory.getBeanNamesForType(RegisteredTransactionManager) as List == ['registeredTransactionManager']
        factory.singletonCount == 0
    }

    void 'an expression bean is the object its expression evaluates to'() {
        given:
        context.registerBeanDefinition('registeredDatastore', new RootBeanDefinition(RegisteredDatastore))
        context.registerBeanDefinition('registeredTransactionManager',
                DatastoreBeanDefinitions.instanceOf(RegisteredTransactionManager, '#{registeredDatastore.transactionManager}'))

        when:
        context.refresh()

        then:
        context.getBean('registeredTransactionManager').is(context.getBean(RegisteredDatastore).transactionManager)
    }

    @Unroll
    void 'a datastore is secondary to GORM for Hibernate when the plugins loaded are #plugins: #expected'() {
        given:
        GrailsPluginManager pluginManager = Stub(GrailsPluginManager) {
            getAllPlugins() >> (plugins.collect { String name -> Stub(GrailsPlugin) { getName() >> name } } as GrailsPlugin[])
        }
        context.beanFactory.registerSingleton(GrailsPluginManager.BEAN_NAME, pluginManager)

        expect:
        DatastoreBeanDefinitions.isSecondaryToHibernate(pluginManager) == expected
        DatastoreBeanDefinitions.isSecondaryToHibernate(context) == expected
        DatastoreBeanDefinitions.isSecondaryToHibernate(context.beanFactory) == expected

        where:
        plugins                  || expected
        []                       || false
        ['mongodb']              || false
        ['hibernate', 'mongodb'] || true
        ['hibernate5', 'neo4j']  || true
        ['hibernateSearch']      || false
    }

    void 'a datastore is not secondary in a context without a plugin manager'() {
        expect:
        !DatastoreBeanDefinitions.isSecondaryToHibernate(context)
        !DatastoreBeanDefinitions.isSecondaryToHibernate((GrailsPluginManager) null)
    }

    private ClassLoader servicesClassLoader(List<Class> services) {
        Path file = servicesDirectory.resolve("META-INF/services/${Service.name}")
        Files.createDirectories(file.parent)
        Files.writeString(file, services*.name.join('\n'))
        new URLClassLoader([servicesDirectory.toUri().toURL()] as URL[], getClass().classLoader)
    }
}

class RegisteredDatastore {

    final RegisteredTransactionManager transactionManager = new RegisteredTransactionManager()
}

class RegisteredTransactionManager {
}

class RegisteredBookService implements Service {
}

@grails.gorm.services.Service(name = 'renamedService')
class RegisteredNamedService implements Service {
}
