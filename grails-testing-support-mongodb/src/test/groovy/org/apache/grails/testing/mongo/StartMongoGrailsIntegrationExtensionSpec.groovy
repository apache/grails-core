/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.apache.grails.testing.mongo

import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

class StartMongoGrailsIntegrationExtensionSpec extends Specification {

    MongoContainerHolder holder = new MongoContainerHolder(AbstractMongoGrailsExtension.desiredMongoDockerName)
    StartMongoGrailsIntegrationExtension extension = new StartMongoGrailsIntegrationExtension()

    void cleanup() {
        extension.stop()
        StartMongoGrailsIntegrationExtension.dbContainer = null
        holder.stop()
    }

    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    void 'stop stops the container the extension started for the integration tests'() {
        given: 'the container of an integration test run'
        GenericContainer container = holder.container
        StartMongoGrailsIntegrationExtension.dbContainer = container

        when: 'the test run ends'
        new StartMongoGrailsIntegrationExtension().stop()

        then: 'the container no longer runs and is no longer held'
        !container.running
        StartMongoGrailsIntegrationExtension.dbContainer == null
    }

    void 'stop does nothing when MongoDB was already running and no container was started'() {
        when:
        new StartMongoGrailsIntegrationExtension().stop()

        then:
        noExceptionThrown()
    }

    @RestoreSystemProperties
    void 'a MongoDB running on localhost:27017 is given to the application, which keeps the database of its configuration'() {
        given: 'an integration test run, with MongoDB listening on localhost:27017'
        System.setProperty('is.grails.integration.test', 'true')
        var listener = listenOnMongoPort()

        when:
        extension.start()

        then: 'the application is given the server, without a database'
        StartMongoGrailsIntegrationExtension.connectionString == 'mongodb://localhost:27017'
        System.getProperty('grails.mongodb.host') == 'localhost'
        System.getProperty('grails.mongodb.port') == '27017'

        and: 'no URL replaces the one of the configuration, and no container is started'
        System.getProperty('grails.mongodb.url') == null
        StartMongoGrailsIntegrationExtension.dbContainer == null

        when: 'the test run ends'
        extension.stop()

        then: 'the server is no longer given'
        StartMongoGrailsIntegrationExtension.connectionString == null

        cleanup:
        listener?.close()
    }

    @RestoreSystemProperties
    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    void 'with mongodbAlwaysStartContainer a container is started although MongoDB is running on localhost:27017'() {
        given: 'an integration test run that asks for a container, with MongoDB listening on localhost:27017'
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty('mongodbAlwaysStartContainer', 'true')
        var listener = listenOnMongoPort()

        when:
        extension.start()

        then: 'the application is given the container, without a database'
        var container = StartMongoGrailsIntegrationExtension.dbContainer
        container.running
        StartMongoGrailsIntegrationExtension.connectionString == "mongodb://${container.host}:${container.getMappedPort(27017)}"
        System.getProperty('grails.mongodb.host') == container.host
        System.getProperty('grails.mongodb.port') == container.getMappedPort(27017) as String
        System.getProperty('grails.mongodb.url') == null

        when: 'the test run ends'
        extension.stop()

        then: 'the container is stopped, and the server is no longer given'
        !container.running
        StartMongoGrailsIntegrationExtension.connectionString == null

        cleanup:
        listener?.close()
    }

    @RestoreSystemProperties
    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    @IgnoreIf({ new StartMongoGrailsIntegrationExtension().mongoAlreadyRunning })
    void 'without a MongoDB on localhost:27017 a container is started and given to the application'() {
        given: 'an integration test run'
        System.setProperty('is.grails.integration.test', 'true')

        when:
        extension.start()

        then: 'the application is given the container, without a database'
        val container = StartMongoGrailsIntegrationExtension.dbContainer
        container.running
        StartMongoGrailsIntegrationExtension.connectionString == "mongodb://${container.host}:${container.getMappedPort(27017)}"
        System.getProperty('grails.mongodb.url') == null
    }

    @RestoreSystemProperties
    void 'outside an integration test run no server is given'() {
        given: 'a unit test run'
        System.clearProperty('is.grails.integration.test')

        when:
        extension.start()

        then:
        StartMongoGrailsIntegrationExtension.connectionString == null
        StartMongoGrailsIntegrationExtension.dbContainer == null
    }

    /**
     * Listens on localhost:27017, as a running MongoDB does, or returns {@code null} when something listens there already
     */
    private static ServerSocket listenOnMongoPort() {
        try {
            new ServerSocket(AbstractMongoGrailsExtension.DEFAULT_MONGO_PORT)
        }
        catch (BindException ignored) {
            null
        }
    }
}
