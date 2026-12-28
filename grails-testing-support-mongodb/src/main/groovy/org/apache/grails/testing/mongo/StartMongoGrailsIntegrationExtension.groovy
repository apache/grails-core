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
import org.spockframework.runtime.model.SpecInfo
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

/**
 * While unit tests can spin up as many Mongo instances as they desire, integration tests require a fully running
 * server.  This extension will start a single MongoDB instance for the life of the entire test run, or use the
 * MongoDB listening on {@code localhost:27017} instead when the {@code mongodbUseRunningServer} system property is
 * {@code true}.
 *
 * <p>The application is given the server through the {@code grails.mongodb.host} and {@code grails.mongodb.port}
 * system properties, and {@link MongoIntegrationTestInitializer} points a {@code grails.mongodb.url} of its
 * configuration at the server, so the integration tests use the database of the application's configuration whether a
 * container was started or not.</p>
 *
 * <p>If the container cannot be started, for example because Docker is not available, or if nothing listens on
 * {@code localhost:27017} when the {@code mongodbUseRunningServer} system property asks for the MongoDB there, the
 * specifications annotated with {@code @Integration}, and those that extend one, fail with the reason, and the other
 * specifications still run.</p>
 *
 * @since 7.0.0
 * @author James Daugherty
 */
class StartMongoGrailsIntegrationExtension extends AbstractMongoGrailsExtension implements IGlobalExtension {

    /**
     * The system property that, set to {@code true}, has the integration tests use the MongoDB listening on
     * {@code localhost:27017} instead of a container, such as where Docker is not available. A container is started
     * otherwise, even when MongoDB listens there, as that server can hold data the tests must not change. When nothing
     * listens there, the specifications annotated with {@code @Integration}, and those that extend one, fail, as the
     * driver could otherwise reach another member of a replica set that a configured URL lists next to
     * {@code localhost:27017}.
     *
     * @since 9.0.0
     */
    static final String USE_RUNNING_SERVER_PROPERTY = 'mongodbUseRunningServer'

    static GenericContainer dbContainer

    /**
     * The connection string of the MongoDB server the integration tests use, without a database, such as
     * {@code mongodb://localhost:27017}; {@code null} outside an integration test run.
     */
    static String connectionString

    // why the container could not be started, for the integration specifications
    private Exception containerFailure

    // whether nothing listened on localhost:27017 when mongodbUseRunningServer asked for the MongoDB there
    private boolean runningServerMissing

    @Override
    void start() {
        if (!isIntegrationTestRun()) {
            return
        }

        String host
        int port
        if (Boolean.getBoolean(USE_RUNNING_SERVER_PROPERTY)) {
            System.out.println("Using the MongoDB on localhost:${DEFAULT_MONGO_PORT}, as the ${USE_RUNNING_SERVER_PROPERTY} system property is true")
            host = 'localhost'
            port = DEFAULT_MONGO_PORT
            // a configured URL that names localhost:27017 is left as it is, and one that also lists other members of a
            // replica set would have the driver write to them while this server is down
            runningServerMissing = !isMongoAlreadyRunning()
            if (runningServerMissing) {
                System.err.println("Nothing listens on localhost:${DEFAULT_MONGO_PORT}, so the @Integration specifications fail")
            }
        }
        else {
            System.out.println("Starting MongoDB container on port ${DEFAULT_MONGO_PORT}")
            DockerImageName dockerImage = getDesiredMongoDockerName()
            try {
                dbContainer = MongoContainerHolder.startMongoContainer(dockerImage)
            }
            catch (Exception e) {
                // thrown here, it would fail the discovery of every specification, also of those that need no MongoDB
                containerFailure = e
                System.err.println("The MongoDB container could not be started, so the @Integration specifications fail: ${e.message}")
                return
            }
            host = dbContainer.host
            port = dbContainer.getMappedPort(DEFAULT_MONGO_PORT)
        }

        System.setProperty('grails.mongodb.host', host)
        System.setProperty('grails.mongodb.port', port as String)
        connectionString = "mongodb://${host}:${port}" as String
    }

    /**
     * Fails a specification annotated with {@code @Integration}, or one that extends such a specification, when the
     * MongoDB container could not be started, or when nothing listens on {@code localhost:27017} for the
     * {@code mongodbUseRunningServer} system property. Spock reports the exception as the failure of that specification
     * only.
     */
    @Override
    void visitSpec(SpecInfo spec) {
        // @Integration is not inherited, so a subclass of an annotated specification does not carry it itself
        val integrationSpec = spec.specsTopToBottom.any { isIntegrationSpec(it) }
        if (containerFailure && integrationSpec) {
            throw new IllegalStateException("The MongoDB container for the integration tests could not be started. Make Docker available, or set the ${USE_RUNNING_SERVER_PROPERTY} system property to true to use a MongoDB on localhost:${DEFAULT_MONGO_PORT}.", containerFailure)
        }
        if (runningServerMissing && integrationSpec) {
            throw new IllegalStateException("The integration tests use the MongoDB on localhost:${DEFAULT_MONGO_PORT}, as the ${USE_RUNNING_SERVER_PROPERTY} system property is true, but nothing listens there. Start MongoDB on localhost:${DEFAULT_MONGO_PORT}, or leave the property unset to have a container started.")
        }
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
