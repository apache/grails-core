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
 * server.  This extension will start a single MongoDB instance for the life of the entire test run if an existing
 * instance is not detected.  If the container cannot be started, for example because Docker is not available, the
 * specifications annotated with {@code @Integration} fail with the reason, and the other specifications still run.
 *
 * @since 7.0.0
 * @author James Daugherty
 */
class StartMongoGrailsIntegrationExtension extends AbstractMongoGrailsExtension implements IGlobalExtension {

    static GenericContainer dbContainer
    static String connectionString

    // why the container could not be started when no MongoDB was running either, for the integration specifications
    private Exception containerFailure

    @Override
    void start() {
        if (!isIntegrationTestRun()) {
            return
        }

        if (!isMongoAlreadyRunning()) {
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

            System.setProperty('grails.mongodb.host', dbContainer.getHost())
            System.setProperty('grails.mongodb.port', dbContainer.getMappedPort(DEFAULT_MONGO_PORT) as String)
            connectionString = createConnectionString(dbContainer.getHost(), dbContainer.getMappedPort(DEFAULT_MONGO_PORT))
            System.setProperty('grails.mongodb.url', connectionString)
        }
        else {
            // Assume the defaults, for consistency, set the same variables
            System.out.println("MongoDB is already running on localhost:${DEFAULT_MONGO_PORT}")

            System.setProperty('grails.mongodb.host', 'localhost')
            System.setProperty('grails.mongodb.port', DEFAULT_MONGO_PORT as String)
            connectionString = "mongodb://localhost:${DEFAULT_MONGO_PORT as String}/myDb" as String
            System.setProperty('spring.data.mongodb.uri', connectionString)
        }
    }

    /**
     * Fails a specification annotated with {@code @Integration} when MongoDB is neither running nor could be started
     * in a container. Spock reports the exception as the failure of that specification only.
     */
    @Override
    void visitSpec(SpecInfo spec) {
        if (containerFailure && isIntegrationSpec(spec)) {
            throw new IllegalStateException("MongoDB is not running on localhost:${DEFAULT_MONGO_PORT}, and the MongoDB container for the integration tests could not be started. Start MongoDB on localhost:${DEFAULT_MONGO_PORT}, or make Docker available.", containerFailure)
        }
    }

    // TODO: We could add validations for IsAutoStartedMongoSpec to ensure these are never assigned to an integration test

    @Override
    void stop() {
        if (dbContainer) {
            dbContainer.stop()
            dbContainer = null
        }
    }
}
