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
package grails.neo4j.bootstrap

import org.neo4j.driver.Config
import org.neo4j.driver.Driver
import org.neo4j.driver.GraphDatabase
import org.neo4j.driver.Session
import org.neo4j.harness.ServerControls
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.PropertyResolver
import org.springframework.core.env.StandardEnvironment

import grails.gorm.annotation.Entity
import grails.neo4j.Neo4jEntity
import org.grails.config.PropertySourcesConfig
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.config.Settings
import org.grails.datastore.gorm.neo4j.util.EmbeddedNeo4jServer

/**
 * A connection declared under {@code grails.neo4j.connections} is one of the datastore's, whether the configuration is
 * that of a Grails application or a Spring environment, which holds each property under its full name. The connection
 * goes to a server of its own, started here, beside the embedded server of the default connection.
 */
class Neo4jDataStoreSpringInitializerConnectionsSpec extends Specification {

    @Shared
    int otherPort

    @Shared
    @AutoCleanup
    ServerControls otherServer

    @Shared
    @AutoCleanup
    Driver otherDriver

    @AutoCleanup
    ConfigurableApplicationContext context

    void setupSpec() {
        otherPort = new ServerSocket(0).withCloseable { it.localPort }
        otherServer = EmbeddedNeo4jServer.start('localhost', otherPort, File.createTempDir())
        otherDriver = GraphDatabase.driver(otherUrl(), Config.builder().withoutEncryption().build())
    }

    void cleanup() {
        Session session = otherDriver.session()
        try {
            session.run('MATCH (n:InitializerConnectionThing) DELETE n').consume()
        }
        finally {
            session.close()
        }
    }

    void 'a connection under grails.neo4j.connections is the datastore\'s with #description'() {
        given:
        MapPropertySource properties = new MapPropertySource('application', [
                (Settings.SETTING_NEO4J_TYPE)                 : Settings.DATABASE_TYPE_EMBEDDED,
                (Settings.SETTING_NEO4J_EMBEDDED_EPHEMERAL)   : 'true',
                ("${Settings.SETTING_CONNECTIONS}.other.url".toString()): otherUrl()
        ] as Map<String, Object>)

        when:
        PropertyResolver resolver = configuration.call(properties)
        context = (ConfigurableApplicationContext) new Neo4jDataStoreSpringInitializer(resolver, InitializerConnectionThing).configure()
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then: 'the datastore has the connection, to the server it names'
        datastore.connectionSources.getConnectionSource('other')?.settings?.url == otherUrl()

        when: 'an entity mapped to the connection is saved'
        InitializerConnectionThing.withTransaction {
            new InitializerConnectionThing(name: 'other').save(flush: true, failOnError: true)
        }

        then: 'it is stored on the server of that connection'
        nodes(otherDriver) == 1
        nodes(datastore.boltDriver) == 0

        where:
        description              | configuration
        'a Grails configuration' | { MapPropertySource source -> grailsConfiguration(source) }
        'a Spring environment'   | { MapPropertySource source -> springEnvironment(source) }
    }

    private String otherUrl() {
        "bolt://localhost:${otherPort}"
    }

    private static PropertyResolver grailsConfiguration(MapPropertySource source) {
        new PropertySourcesConfig(source)
    }

    private static PropertyResolver springEnvironment(MapPropertySource source) {
        StandardEnvironment environment = new StandardEnvironment()
        environment.propertySources.addFirst(source)
        environment
    }

    private static long nodes(Driver driver) {
        Session session = driver.session()
        try {
            session.run('MATCH (n:InitializerConnectionThing) RETURN count(n)').single().get(0).asLong()
        }
        finally {
            session.close()
        }
    }
}

@Entity
class InitializerConnectionThing implements Neo4jEntity<InitializerConnectionThing> {

    String name

    static mapping = {
        connection 'other'
    }
}
