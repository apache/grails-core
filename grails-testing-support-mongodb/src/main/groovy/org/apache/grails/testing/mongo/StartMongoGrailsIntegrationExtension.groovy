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

import org.spockframework.runtime.extension.IGlobalExtension
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

/**
 * While unit tests can spin up as many Mongo instances as they desire, integration tests require a fully running
 * server.  This extension will start a single MongoDB instance for the life of the entire test run if an existing
 * instance is not detected on {@code localhost:27017}, or if the {@code mongodbAlwaysStartContainer} system
 * property is {@code true}.
 *
 * <p>The application is given the server through the {@code grails.mongodb.host} and {@code grails.mongodb.port}
 * system properties, and {@link MongoIntegrationTestEnvironmentPostProcessor} points a {@code grails.mongodb.url} of
 * its configuration at the server, so the integration tests use the database of the application's configuration
 * whether a container was started or not.</p>
 *
 * @since 7.0.0
 * @author James Daugherty
 */
class StartMongoGrailsIntegrationExtension extends AbstractMongoGrailsExtension implements IGlobalExtension {

    /**
     * The system property that, set to {@code true}, starts a container even when MongoDB is running on
     * {@code localhost:27017}, so that the integration tests never use a server that is not theirs.
     *
     * @since 9.0.0
     */
    static final String ALWAYS_START_CONTAINER_PROPERTY = 'mongodbAlwaysStartContainer'

    static GenericContainer dbContainer

    /**
     * The connection string of the MongoDB server the integration tests use, without a database, such as
     * {@code mongodb://localhost:27017}; {@code null} outside an integration test run.
     */
    static String connectionString

    @Override
    void start() {
        if (!isIntegrationTestRun()) {
            return
        }

        String host
        int port
        if (!Boolean.getBoolean(ALWAYS_START_CONTAINER_PROPERTY) && isMongoAlreadyRunning()) {
            System.out.println("MongoDB is already running on localhost:${DEFAULT_MONGO_PORT}; set the ${ALWAYS_START_CONTAINER_PROPERTY} system property to true to start a container instead")
            host = 'localhost'
            port = DEFAULT_MONGO_PORT
        }
        else {
            System.out.println("Starting MongoDB container on port ${DEFAULT_MONGO_PORT}")
            DockerImageName dockerImage = getDesiredMongoDockerName()
            dbContainer = MongoContainerHolder.startMongoContainer(dockerImage)
            host = dbContainer.host
            port = dbContainer.getMappedPort(DEFAULT_MONGO_PORT)
        }

        System.setProperty('grails.mongodb.host', host)
        System.setProperty('grails.mongodb.port', port as String)
        connectionString = "mongodb://${host}:${port}" as String
    }

    // TODO: We could add validations for IsAutoStartedMongoSpec to ensure these are never assigned to an integration test

    @Override
    void stop() {
        connectionString = null
        if (dbContainer) {
            dbContainer.stop()
            dbContainer = null
        }
    }
}
