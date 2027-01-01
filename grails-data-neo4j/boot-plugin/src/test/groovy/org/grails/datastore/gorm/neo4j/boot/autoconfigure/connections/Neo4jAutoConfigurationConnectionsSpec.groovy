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
package org.grails.datastore.gorm.neo4j.boot.autoconfigure.connections

import org.neo4j.driver.Config
import org.neo4j.driver.Driver
import org.neo4j.driver.GraphDatabase
import org.neo4j.driver.Session
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.AutoConfigurationPackage
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Configuration

import grails.gorm.annotation.Entity
import grails.neo4j.Neo4jEntity
import org.grails.datastore.gorm.neo4j.Neo4jDatastore
import org.grails.datastore.gorm.neo4j.boot.autoconfigure.Neo4jAutoConfiguration
import org.grails.datastore.gorm.neo4j.config.Settings
import org.grails.datastore.gorm.neo4j.util.EmbeddedNeo4jServer

/**
 * A connection an application declares under {@code grails.neo4j.connections} is one of the datastore's in a Spring
 * Boot application, and an entity mapped to it is stored on that connection's server: a server of its own, started
 * here, beside the embedded server of the default connection.
 */
class Neo4jAutoConfigurationConnectionsSpec extends Specification {

    @Shared
    int otherPort

    @Shared
    @AutoCleanup
    AutoCloseable otherServer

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

    void 'a connection under grails.neo4j.connections is the datastore\'s'() {
        when:
        context = new SpringApplicationBuilder(ConnectionsApplication)
                .web(WebApplicationType.NONE)
                .run("--${Settings.SETTING_NEO4J_TYPE}=${Settings.DATABASE_TYPE_EMBEDDED}".toString(),
                        "--${Settings.SETTING_NEO4J_EMBEDDED_EPHEMERAL}=true".toString(),
                        "--${Settings.SETTING_CONNECTIONS}.other.url=${otherUrl()}".toString())
        Neo4jDatastore datastore = context.getBean(Neo4jDatastore)

        then: 'the datastore has the connection, to the server it names'
        datastore.connectionSources.getConnectionSource('other')?.settings?.url == otherUrl()

        when: 'an entity mapped to the connection is saved'
        OtherNeo4jConnectionThing.withTransaction {
            new OtherNeo4jConnectionThing(name: 'other').save(flush: true, failOnError: true)
        }

        then: 'it is stored on the server of that connection, not on that of the default one'
        OtherNeo4jConnectionThing.count() == 1
        nodes(otherDriver) == 1
        nodes(datastore.boltDriver) == 0
    }

    private String otherUrl() {
        "bolt://localhost:${otherPort}"
    }

    private static long nodes(Driver driver) {
        Session session = driver.session()
        try {
            session.run('MATCH (n:OtherNeo4jConnectionThing) RETURN count(n)').single().get(0).asLong()
        }
        finally {
            session.close()
        }
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage
    @ImportAutoConfiguration(Neo4jAutoConfiguration)
    static class ConnectionsApplication {
    }
}

@Entity
class OtherNeo4jConnectionThing implements Neo4jEntity<OtherNeo4jConnectionThing> {

    String name

    static mapping = {
        connection 'other'
    }
}
