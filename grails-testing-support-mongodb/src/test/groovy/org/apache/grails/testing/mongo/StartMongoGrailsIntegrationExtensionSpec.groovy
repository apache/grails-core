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

import org.junit.platform.engine.TestExecutionResult
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import spock.config.RunnerConfiguration
import spock.lang.IgnoreIf
import spock.lang.Requires
import spock.lang.Specification
import spock.util.EmbeddedSpecRunner
import spock.util.environment.RestoreSystemProperties

class StartMongoGrailsIntegrationExtensionSpec extends Specification {

    private static final String SPECIFICATIONS = '''
        @Integration
        class ApplicationSpec extends Specification {

            void 'is given the MongoDB of the extension'() {
                expect:
                System.getProperty('grails.mongodb.host') == StartMongoGrailsIntegrationExtension.dbContainer.host
                System.getProperty('grails.mongodb.port') == StartMongoGrailsIntegrationExtension.dbContainer.getMappedPort(27017) as String
            }
        }

        class PlainSpec extends Specification {

            void 'needs no MongoDB'() {
                expect:
                true
            }
        }
    '''

    MongoContainerHolder holder = new MongoContainerHolder(AbstractMongoGrailsExtension.desiredMongoDockerName)

    void cleanup() {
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
    @IgnoreIf({ new StartMongoGrailsIntegrationExtension().mongoAlreadyRunning })
    void 'the integration specifications fail with the reason when the container cannot be started, and the others run'() {
        given: 'an integration test run with a MongoDB version that Docker refuses without asking a registry'
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty(AbstractMongoGrailsExtension.MONGO_VERSION_PROPERTY, 'no such version')

        when: 'Spock runs an integration specification and a specification that needs no MongoDB'
        final results = runIntegrationTests()

        then: 'the specification that needs no MongoDB passes'
        results.testsSucceededCount == 1
        results.testsFailedCount == 0

        and: 'the integration specification fails with why MongoDB is missing'
        with(results.containerEvents().failed().list()) {
            size() == 1
            first().testDescriptor.displayName == 'ApplicationSpec'
            with(first().getRequiredPayload(TestExecutionResult).throwable.get()) {
                it instanceof IllegalStateException
                message == 'MongoDB is not running on localhost:27017, and the MongoDB container for the integration tests could not be started. Start MongoDB on localhost:27017, or make Docker available.'
                cause
            }
        }
    }

    @RestoreSystemProperties
    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    @IgnoreIf({ new StartMongoGrailsIntegrationExtension().mongoAlreadyRunning })
    void 'the integration specifications are given the container when it starts'() {
        given: 'an integration test run'
        System.setProperty('is.grails.integration.test', 'true')

        when: 'Spock runs an integration specification and a specification that needs no MongoDB'
        final results = runIntegrationTests()

        then: 'both pass'
        results.testsSucceededCount == 2
        results.testsFailedCount == 0
        results.containersFailedCount == 0
    }

    private static EmbeddedSpecRunner.SummarizedEngineExecutionResults runIntegrationTests() {
        // a run of its own, in which Spock starts, uses and stops only this extension
        final runner = new EmbeddedSpecRunner(
                throwFailure: false,
                extensionClasses: [StartMongoGrailsIntegrationExtension],
                configClasses: [RunnerConfiguration],
                inheritParentExtensions: false
        )
        runner.addClassImport('grails.testing.mixin.integration.Integration')
        runner.addClassImport(StartMongoGrailsIntegrationExtension)
        runner.runWithImports(SPECIFICATIONS)
    }
}
