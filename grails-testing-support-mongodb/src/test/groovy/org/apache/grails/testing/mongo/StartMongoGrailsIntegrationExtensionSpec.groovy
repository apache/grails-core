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

    private static final String RUNNING_SERVER_SPECIFICATIONS = '''
        @Integration
        class ApplicationSpec extends Specification {

            void 'is given the MongoDB on localhost:27017'() {
                expect:
                System.getProperty('grails.mongodb.host') == 'localhost'
                System.getProperty('grails.mongodb.port') == '27017'
            }
        }

        class PlainSpec extends Specification {

            void 'needs no MongoDB'() {
                expect:
                true
            }
        }
    '''

    // @Integration is not inherited, so a subclass of an annotated base specification does not carry it itself
    private static final String SUBCLASS_SPECIFICATIONS = '''
        @Integration
        abstract class AbstractIntegrationSpec extends Specification {
        }

        class SubclassSpec extends AbstractIntegrationSpec {

            void 'is an integration specification through its base specification'() {
                expect:
                true
            }
        }
    '''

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
    void 'with mongodbUseRunningServer the MongoDB on localhost:27017 is given to the application, which keeps the database of its configuration'() {
        given: 'an integration test run that asks for the MongoDB on localhost:27017'
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty('mongodbUseRunningServer', 'true')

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
    }

    @RestoreSystemProperties
    @IgnoreIf({ new StartMongoGrailsIntegrationExtension().mongoAlreadyRunning })
    void 'with mongodbUseRunningServer the integration specifications fail when nothing listens on localhost:27017, and the others run'() {
        given: 'an integration test run that asks for the MongoDB on localhost:27017, where nothing listens'
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty('mongodbUseRunningServer', 'true')

        when: 'Spock runs an integration specification, a subclass of an abstract integration specification and a specification that needs no MongoDB'
        final results = runIntegrationTests(RUNNING_SERVER_SPECIFICATIONS + SUBCLASS_SPECIFICATIONS)

        then: 'the specification that needs no MongoDB passes'
        results.testsSucceededCount == 1
        results.testsFailedCount == 0

        and: 'both integration specifications fail before the driver can reach another server that a configured URL lists'
        with(failures(results)) {
            keySet() == ['ApplicationSpec', 'SubclassSpec'] as Set
            values()*.class.toSet() == [IllegalStateException] as Set
            values()*.message.toSet() == ['The integration tests use the MongoDB on localhost:27017, as the mongodbUseRunningServer system property is true, but nothing listens there. Start MongoDB on localhost:27017, or leave the property unset to have a container started.'] as Set
        }

        and: 'no container is started'
        StartMongoGrailsIntegrationExtension.dbContainer == null
    }

    @RestoreSystemProperties
    @Requires({ new StartMongoGrailsIntegrationExtension().mongoAlreadyRunning })
    void 'with mongodbUseRunningServer the integration specifications are given the MongoDB listening on localhost:27017'() {
        given: 'an integration test run that asks for the MongoDB on localhost:27017, where MongoDB listens'
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty('mongodbUseRunningServer', 'true')

        when: 'Spock runs an integration specification and a specification that needs no MongoDB'
        final results = runIntegrationTests(RUNNING_SERVER_SPECIFICATIONS)

        then: 'both pass, without a container'
        results.testsSucceededCount == 2
        results.testsFailedCount == 0
        results.containersFailedCount == 0
        StartMongoGrailsIntegrationExtension.dbContainer == null
    }

    @RestoreSystemProperties
    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    void 'without mongodbUseRunningServer a container is started and given to the application'() {
        given: 'an integration test run'
        System.setProperty('is.grails.integration.test', 'true')

        when:
        extension.start()

        then: 'the application is given the container, without a database'
        val container = StartMongoGrailsIntegrationExtension.dbContainer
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

    @RestoreSystemProperties
    void 'the integration specifications fail with the reason when the container cannot be started, and the others run'() {
        given: 'an integration test run with a MongoDB version that Docker refuses without asking a registry'
        System.setProperty('is.grails.integration.test', 'true')
        System.setProperty(AbstractMongoGrailsExtension.MONGO_VERSION_PROPERTY, 'no such version')

        when: 'Spock runs an integration specification, a subclass of an abstract integration specification and a specification that needs no MongoDB'
        final results = runIntegrationTests(SPECIFICATIONS + SUBCLASS_SPECIFICATIONS)

        then: 'the specification that needs no MongoDB passes'
        results.testsSucceededCount == 1
        results.testsFailedCount == 0

        and: 'both integration specifications fail with why MongoDB is missing'
        with(failures(results)) {
            keySet() == ['ApplicationSpec', 'SubclassSpec'] as Set
            values()*.class.toSet() == [IllegalStateException] as Set
            values()*.message.toSet() == ['The MongoDB container for the integration tests could not be started. Make Docker available, or set the mongodbUseRunningServer system property to true to use a MongoDB on localhost:27017.'] as Set
            values()*.cause.every()
        }
    }

    @RestoreSystemProperties
    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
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

    private static EmbeddedSpecRunner.SummarizedEngineExecutionResults runIntegrationTests(String specifications = SPECIFICATIONS) {
        // a run of its own, in which Spock starts, uses and stops only this extension
        final runner = new EmbeddedSpecRunner(
                throwFailure: false,
                extensionClasses: [StartMongoGrailsIntegrationExtension],
                configClasses: [RunnerConfiguration],
                inheritParentExtensions: false
        )
        runner.addClassImport('grails.testing.mixin.integration.Integration')
        runner.addClassImport(StartMongoGrailsIntegrationExtension)
        runner.runWithImports(specifications)
    }

    /**
     * The exceptions that failed the specifications of a run, by the name of the specification
     */
    private static Map<String, Throwable> failures(EmbeddedSpecRunner.SummarizedEngineExecutionResults results) {
        results.containerEvents().failed().list().collectEntries { event ->
            [(event.testDescriptor.displayName): event.getRequiredPayload(TestExecutionResult).throwable.get()]
        }
    }
}
