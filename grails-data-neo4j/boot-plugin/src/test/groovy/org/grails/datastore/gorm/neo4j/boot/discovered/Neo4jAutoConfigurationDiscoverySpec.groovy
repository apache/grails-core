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
package org.grails.datastore.gorm.neo4j.boot.discovered

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.neo4j.driver.exceptions.ServiceUnavailableException

import org.springframework.beans.factory.BeanCreationException
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.beans.factory.UnsatisfiedDependencyException
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import org.springframework.stereotype.Service
import org.springframework.transaction.TransactionManager

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Transactional
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.Neo4jDatastoreTransactionManager
import org.grails.datastore.gorm.neo4j.boot.autoconfigure.Neo4jAutoConfiguration
import org.grails.datastore.gorm.neo4j.boot.builtdatastore.BuiltDatastoreApplication
import org.grails.datastore.gorm.neo4j.boot.builtdatastore.BuiltDatastoreHolder
import org.grails.datastore.gorm.neo4j.boot.builtdatastore.BuiltNeo4jThing
import org.grails.datastore.gorm.neo4j.boot.injected.BeanMethodApplication
import org.grails.datastore.gorm.neo4j.boot.injected.BeanMethodDependsOnApplication
import org.grails.datastore.gorm.neo4j.boot.injected.BeanMethodImportingApplication
import org.grails.datastore.gorm.neo4j.boot.injected.InjectedNeo4jThingDataService
import org.grails.datastore.gorm.neo4j.boot.injected.InjectedNeo4jThingUser
import org.grails.datastore.gorm.neo4j.boot.injected.ScanningApplication
import org.grails.datastore.gorm.neo4j.boot.injected.ScanningDependsOnApplication
import org.grails.datastore.gorm.neo4j.boot.injected.ScanningImportingApplication
import org.grails.datastore.gorm.neo4j.boot.jdbc.JdbcApplication
import org.grails.datastore.gorm.neo4j.boot.jdbc.JdbcRowWriter
import org.grails.datastore.gorm.neo4j.boot.nothingmapped.NothingMappedApplication
import org.grails.datastore.gorm.neo4j.config.Settings
import org.grails.datastore.mapping.core.Session

/**
 * Spring Boot finds an auto-configuration by reading
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}. The application that
 * imports nothing gets GORM only if that file names {@link Neo4jAutoConfiguration}; one that also imports it gets one
 * datastore all the same.
 *
 * <p>Before the file named it, an application that imported nothing got no datastore. The other features pin what
 * finding the auto-configuration changes for an application that has the module on its classpath and imported
 * nothing, and when an application still needs the import or has to order a bean that takes a GORM data service.
 * Each says what the application got before.
 */
class Neo4jAutoConfigurationDiscoverySpec extends Specification {

    static final List<String> EMBEDDED = [
            "--${Settings.SETTING_NEO4J_TYPE}=${Settings.DATABASE_TYPE_EMBEDDED}".toString(),
            "--${Settings.SETTING_NEO4J_EMBEDDED_EPHEMERAL}=true".toString()
    ]

    static final String EXCLUDE_AUTO_CONFIGURATION = "--spring.autoconfigure.exclude=${Neo4jAutoConfiguration.name}"

    static final String AUTO_CONFIGURATION_OFF = '--spring.boot.enableautoconfiguration=false'

    @AutoCleanup
    ConfigurableApplicationContext context

    @AutoCleanup
    ServerSocket unreachableServer

    void 'the GORM for Neo4j auto-configuration is registered where Spring Boot reads it'() {
        expect:
        Neo4jAutoConfiguration.name in ImportCandidates.load(AutoConfiguration, getClass().classLoader).candidates
    }

    void 'a Spring Boot application that #description gets GORM for Neo4j'() {
        when:
        context = run(sources, EMBEDDED + arguments)
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then: 'one datastore, and the transaction manager is that of the datastore'
        context.getBeansOfType(Neo4jDatastore).size() == 1
        context.getBean('neo4jDatastoreTransactionManager', Neo4jDatastoreTransactionManager).datastore.is(datastore)

        and: 'GORM reads and writes through it'
        context.getBean(DiscoveredNeo4jThingService).saveOne('found') == 1

        and: 'a GORM data service is a bean'
        context.getBean(DiscoveredNeo4jThingDataService).count() == 1

        where:
        description                                                                                    | sources                                                   | arguments
        'imports nothing'                                                                              | [DiscoveringNeo4jApplication]                             | []
        'also imports the auto-configuration with Import'                                              | [DiscoveringNeo4jApplication, ImportingConfiguration]     | []
        'also imports the auto-configuration with ImportAutoConfiguration'                             | [DiscoveringNeo4jApplication, ImportingAutoConfiguration] | []
        'turns auto-configuration off and imports the auto-configuration with Import'                  | [DiscoveringNeo4jApplication, ImportingConfiguration]     | [AUTO_CONFIGURATION_OFF]
        'turns auto-configuration off and imports the auto-configuration with ImportAutoConfiguration' | [DiscoveringNeo4jApplication, ImportingAutoConfiguration] | [AUTO_CONFIGURATION_OFF]
    }

    /**
     * Spring Boot reads no auto-configuration when {@code spring.boot.enableautoconfiguration} is {@code false}, as
     * in a test slice. The import is then the only registration, as it was before Spring Boot found the
     * auto-configuration.
     */
    void 'a Spring Boot application that turns auto-configuration off and imports nothing gets no datastore'() {
        when:
        context = run([DiscoveringNeo4jApplication], EMBEDDED + [AUTO_CONFIGURATION_OFF])

        then:
        context.getBeansOfType(Neo4jDatastore).isEmpty()
        !context.containsBean('neo4jDatastoreTransactionManager')
    }

    void 'a Spring Boot application that declares a datastore of its own keeps it, and GORM declares none'() {
        when:
        context = run([DiscoveringNeo4jApplication, ApplicationDatastoreConfiguration], EMBEDDED)

        then:
        context.getBeansOfType(Neo4jDatastore).keySet() == ['applicationNeo4jDatastore'] as Set
        !context.containsBean('neo4jDatastoreTransactionManager')
    }

    /**
     * The auto-configuration registers the beans of the GORM data services when it creates the datastore, so a bean
     * that Spring creates before the datastore finds none. A scanned component is created before the datastore also
     * when the application imports the auto-configuration, and failed the same way before Spring Boot found the
     * auto-configuration. A bean method of an application that imports nothing failed then because there was no
     * datastore.
     */
    void 'a bean that takes a GORM data service fails to start when Spring creates it before the datastore: #shape'() {
        when:
        context = run(sources, EMBEDDED)

        then:
        UnsatisfiedDependencyException failure = thrown()
        failure.cause instanceof NoSuchBeanDefinitionException
        (failure.cause as NoSuchBeanDefinitionException).beanType == InjectedNeo4jThingDataService

        where:
        shape                                                                                            | sources
        'a component found by component scanning'                                                        | [ScanningApplication]
        'a component found by component scanning, in an application that imports the auto-configuration' | [ScanningImportingApplication]
        'a Bean method of an application that imports nothing'                                           | [BeanMethodApplication]
    }

    /**
     * An import registers the beans of the auto-configuration before the bean methods of the class that imports it, so
     * the datastore is created first, as it was before Spring Boot found the auto-configuration. Depending on
     * {@code neo4jDatastore} creates it first without the import; before Spring Boot found the auto-configuration, an
     * application that imported nothing failed there because there was no such bean.
     */
    void 'a bean that takes a GORM data service starts when the datastore is created before it: #shape'() {
        when:
        context = run(sources, EMBEDDED)

        then:
        context.getBeansOfType(Neo4jDatastore).keySet() == ['neo4jDatastore'] as Set
        context.getBean(InjectedNeo4jThingUser).count() == 0

        where:
        shape                                                                   | sources
        'a component found by component scanning that depends on the datastore' | [ScanningDependsOnApplication]
        'a Bean method of an application that imports the auto-configuration'   | [BeanMethodImportingApplication]
        'a Bean method that depends on the datastore'                           | [BeanMethodDependsOnApplication]
    }

    /**
     * The datastore opens a transaction on its server when it is created, to set up the indexes of its entities, also
     * when it has none. Before Spring Boot found the auto-configuration, this application started. The server here
     * closes every connection, so the test depends on no port being free.
     */
    void 'an application with the module and no entity fails to start when it cannot reach its Neo4j server'() {
        given:
        unreachableServer = closingServer()

        when:
        context = run([NothingMappedApplication], [neo4jUrl(unreachableServer)])

        then:
        BeanCreationException failure = thrown()
        failure.beanName == 'neo4jDatastore'
        failure.contains(ServiceUnavailableException)
    }

    /**
     * Excluding the auto-configuration keeps the earlier result. Before Spring Boot found the auto-configuration, the
     * exclusion failed the start, because Spring Boot excludes only an auto-configuration it knows.
     */
    void 'an application with the module and no entity that excludes the auto-configuration starts without a Neo4j server'() {
        given:
        unreachableServer = closingServer()

        when:
        context = run([NothingMappedApplication], [neo4jUrl(unreachableServer), EXCLUDE_AUTO_CONFIGURATION])

        then:
        context.getBeansOfType(Neo4jDatastore).isEmpty()
    }

    /**
     * The auto-configured datastore maps the entities in the package of the application, Spring creates it after the
     * components of the application, and the datastore created last for an entity is the one its static GORM methods
     * use. Before Spring Boot found the auto-configuration, they used the datastore the application built.
     */
    void 'an application that builds a datastore for its entity without declaring it as a bean, and #description, gets the static GORM methods of #target'() {
        when:
        context = run([BuiltDatastoreApplication], EMBEDDED + arguments)
        Neo4jDatastore built = context.getBean(BuiltDatastoreHolder).datastore
        Neo4jDatastore used = (Neo4jDatastore) BuiltNeo4jThing.withSession { Session session -> session.datastore }

        then:
        context.getBeansOfType(Neo4jDatastore).keySet() == datastoreBeans as Set
        used.is(built) == usesBuilt
        usesBuilt || used.is(context.getBean('neo4jDatastore'))

        where:
        description                       | arguments                    | datastoreBeans     | usesBuilt | target
        'imports nothing'                 | []                           | ['neo4jDatastore'] | false     | 'the auto-configured datastore'
        'excludes the auto-configuration' | [EXCLUDE_AUTO_CONFIGURATION] | []                 | true      | 'the datastore it built'
    }

    /**
     * Spring Boot creates its JDBC transaction manager, {@code transactionManager}, only when the context has no
     * transaction manager, so the one of the auto-configured datastore takes its place and the application's
     * {@code Transactional} methods no longer roll back what they write through JDBC. Before Spring Boot found the
     * auto-configuration, the application had the JDBC transaction manager and the insert was rolled back.
     */
    void 'an application that uses JDBC, has the module without using it, and #description, #result'() {
        given:
        context = run([JdbcApplication], EMBEDDED + arguments)
        JdbcRowWriter writer = context.getBean(JdbcRowWriter)
        writer.createTable()

        when: 'a transactional method inserts a row and then throws'
        writer.insertThenFail()

        then:
        thrown(IllegalStateException)
        context.getBeansOfType(TransactionManager).collectEntries { String name, TransactionManager manager -> [(name): manager.getClass().simpleName] } == managers
        writer.countRows() == rowsLeft

        where:
        description                       | arguments                    | managers                                                               | rowsLeft | result
        'imports nothing'                 | []                           | [neo4jDatastoreTransactionManager: 'Neo4jDatastoreTransactionManager'] | 1        | 'keeps what a transactional method wrote before it threw'
        'excludes the auto-configuration' | [EXCLUDE_AUTO_CONFIGURATION] | [transactionManager: 'JdbcTransactionManager']                         | 0        | 'rolls back what a transactional method wrote before it threw'
    }

    private static ConfigurableApplicationContext run(List<Class<?>> sources, List<String> arguments) {
        new SpringApplicationBuilder(sources as Class[])
                .web(WebApplicationType.NONE)
                .run(arguments as String[])
    }

    private static String neo4jUrl(ServerSocket server) {
        "--${Settings.SETTING_NEO4J_URL}=bolt://127.0.0.1:${server.localPort}"
    }

    /**
     * @return a server in place of Neo4j that closes every connection it accepts, on a port the system chooses
     */
    private static ServerSocket closingServer() {
        ServerSocket server = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        Thread.startDaemon {
            while (!server.closed) {
                try {
                    server.accept().close()
                }
                catch (IOException ignored) {
                    // the server was closed, or the connection was already gone
                }
            }
        }
        server
    }
}

@SpringBootApplication
class DiscoveringNeo4jApplication {
}

/**
 * The sources below are not annotated as components, so that component scanning leaves them out: each is a source
 * only of the application that is given it.
 */
@Import(Neo4jAutoConfiguration)
class ImportingConfiguration {
}

@ImportAutoConfiguration(Neo4jAutoConfiguration)
class ImportingAutoConfiguration {
}

class ApplicationDatastoreConfiguration {

    @Bean(destroyMethod = 'close')
    Neo4jDatastore applicationNeo4jDatastore(Environment environment) {
        new Neo4jDatastore(environment, DiscoveredNeo4jThing)
    }
}

@Entity
class DiscoveredNeo4jThing {
    String name
}

@grails.gorm.services.Service(DiscoveredNeo4jThing)
interface DiscoveredNeo4jThingDataService {

    Number count()
}

/**
 * Not a GORM data service, which the auto-configuration would register itself: an ordinary bean, so that it is there
 * whether or not GORM is.
 */
@Service
class DiscoveredNeo4jThingService {

    /**
     * @return how many more there are than before
     */
    @Transactional
    long saveOne(String name) {
        long before = DiscoveredNeo4jThing.count()
        new DiscoveredNeo4jThing(name: name).save(flush: true, failOnError: true)
        DiscoveredNeo4jThing.count() - before
    }
}
