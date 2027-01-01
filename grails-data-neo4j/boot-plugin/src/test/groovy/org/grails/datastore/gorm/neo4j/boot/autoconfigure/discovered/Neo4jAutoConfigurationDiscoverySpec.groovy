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
package org.grails.datastore.gorm.neo4j.boot.autoconfigure.discovered

import spock.lang.AutoCleanup
import spock.lang.Specification

import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.context.annotation.ImportCandidates
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.stereotype.Service

import grails.gorm.annotation.Entity
import grails.gorm.transactions.Transactional
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.boot.autoconfigure.Neo4jAutoConfiguration
import org.grails.datastore.gorm.neo4j.config.Settings

/**
 * Spring Boot finds an auto-configuration by reading
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}. Nothing here imports
 * {@link Neo4jAutoConfiguration}, so the application gets GORM only if that file names it.
 */
class Neo4jAutoConfigurationDiscoverySpec extends Specification {

    @AutoCleanup
    ConfigurableApplicationContext context

    void 'the GORM for Neo4j auto-configuration is registered where Spring Boot reads it'() {
        expect:
        Neo4jAutoConfiguration.name in ImportCandidates.load(AutoConfiguration, getClass().classLoader).candidates
    }

    void 'a Spring Boot application gets GORM for Neo4j without importing anything'() {
        when:
        context = new SpringApplicationBuilder(DiscoveringNeo4jApplication)
                .web(WebApplicationType.NONE)
                .run("--${Settings.SETTING_NEO4J_TYPE}=${Settings.DATABASE_TYPE_EMBEDDED}".toString(),
                        "--${Settings.SETTING_NEO4J_EMBEDDED_EPHEMERAL}=true".toString())

        then:
        context.getBean(Neo4jDatastore)

        and: 'GORM reads and writes through it'
        context.getBean(DiscoveredNeo4jThingService).saveOne('found') == 1
    }
}

@SpringBootApplication
class DiscoveringNeo4jApplication {
}

@Entity
class DiscoveredNeo4jThing {
    String name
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
