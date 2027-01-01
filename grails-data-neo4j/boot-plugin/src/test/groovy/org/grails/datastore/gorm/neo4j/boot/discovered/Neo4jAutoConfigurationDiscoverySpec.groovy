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

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Transactional
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.Neo4jDatastoreTransactionManager
import org.grails.datastore.gorm.neo4j.boot.autoconfigure.Neo4jAutoConfiguration
import org.grails.datastore.gorm.neo4j.config.Settings

/**
 * Spring Boot finds an auto-configuration by reading
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}. The application that
 * imports nothing gets GORM only if that file names {@link Neo4jAutoConfiguration}; one that also imports it gets one
 * datastore all the same.
 */
class Neo4jAutoConfigurationDiscoverySpec extends Specification {

    @AutoCleanup
    ConfigurableApplicationContext context

    void 'the GORM for Neo4j auto-configuration is registered where Spring Boot reads it'() {
        expect:
        Neo4jAutoConfiguration.name in ImportCandidates.load(AutoConfiguration, getClass().classLoader).candidates
    }

    void 'a Spring Boot application that #description gets GORM for Neo4j'() {
        when:
        context = run(sources as Class[])
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then: 'one datastore, and the transaction manager is that of the datastore'
        context.getBeansOfType(Neo4jDatastore).size() == 1
        context.getBean('neo4jDatastoreTransactionManager', Neo4jDatastoreTransactionManager).datastore.is(datastore)

        and: 'GORM reads and writes through it'
        context.getBean(DiscoveredNeo4jThingService).saveOne('found') == 1

        and: 'a GORM data service is a bean'
        context.getBean(DiscoveredNeo4jThingDataService).count() == 1

        where:
        description                                                        | sources
        'imports nothing'                                                  | [DiscoveringNeo4jApplication]
        'also imports the auto-configuration with Import'                  | [DiscoveringNeo4jApplication, ImportingConfiguration]
        'also imports the auto-configuration with ImportAutoConfiguration' | [DiscoveringNeo4jApplication, ImportingAutoConfiguration]
    }

    void 'a Spring Boot application that declares a datastore of its own keeps it, and GORM declares none'() {
        when:
        context = run(DiscoveringNeo4jApplication, ApplicationDatastoreConfiguration)

        then:
        context.getBeansOfType(Neo4jDatastore).keySet() == ['applicationNeo4jDatastore'] as Set
        !context.containsBean('neo4jDatastore')
        !context.containsBean('neo4jDatastoreTransactionManager')
    }

    private static ConfigurableApplicationContext run(Class<?>... sources) {
        new SpringApplicationBuilder(sources)
                .web(WebApplicationType.NONE)
                .run("--${Settings.SETTING_NEO4J_TYPE}=${Settings.DATABASE_TYPE_EMBEDDED}".toString(),
                        "--${Settings.SETTING_NEO4J_EMBEDDED_EPHEMERAL}=true".toString())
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
