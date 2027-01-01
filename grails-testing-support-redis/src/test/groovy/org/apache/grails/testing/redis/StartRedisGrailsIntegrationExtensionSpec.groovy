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
package org.apache.grails.testing.redis

import org.junit.platform.engine.TestExecutionResult
import org.testcontainers.DockerClientFactory
import spock.config.RunnerConfiguration
import spock.lang.Requires
import spock.lang.Specification
import spock.util.EmbeddedSpecRunner
import spock.util.environment.RestoreSystemProperties

@RestoreSystemProperties
class StartRedisGrailsIntegrationExtensionSpec extends Specification {

    // @Integration is not inherited, so SubclassSpec does not carry it itself
    private static final String SPECIFICATIONS = '''
        @Integration
        class ApplicationSpec extends Specification {

            void 'needs Redis'() {
                expect:
                true
            }
        }

        @Integration
        abstract class AbstractIntegrationSpec extends Specification {
        }

        class SubclassSpec extends AbstractIntegrationSpec {

            void 'needs Redis through its base specification'() {
                expect:
                true
            }
        }

        class PlainSpec extends Specification {

            void 'needs no Redis'() {
                expect:
                true
            }
        }
    '''

    StartRedisGrailsIntegrationExtension extension = new StartRedisGrailsIntegrationExtension()

    void setup() {
        System.setProperty('is.grails.integration.test', 'true')
    }

    void cleanup() {
        extension.stop()
    }

    @Requires({ os.linux || !System.getenv().containsKey('CI') })
    @Requires({ DockerClientFactory.instance().dockerAvailable })
    void 'a container of the configured version runs until the integration test run ends'() {
        given:
        final version = System.getProperty('redisContainerVersion', '7.4')

        when: 'the integration test run starts'
        extension.start()

        then:
        final container = StartRedisGrailsIntegrationExtension.redisContainer
        container.running
        container.dockerImageName == "redis:$version"

        when: 'the integration test run ends'
        extension.stop()

        then:
        !container.running
        StartRedisGrailsIntegrationExtension.redisContainer == null
    }

    void 'no container is started outside an integration test run'() {
        given:
        System.clearProperty('is.grails.integration.test')

        when:
        extension.start()

        then:
        StartRedisGrailsIntegrationExtension.redisContainer == null
    }

    void 'no container is started with redisUseRunningServer, and the integration specifications run'() {
        given: 'a version that would fail them if a container were started'
        System.setProperty('redisContainerVersion', 'no such version')
        System.setProperty('redisUseRunningServer', 'true')

        when:
        final results = runIntegrationTests()

        then:
        results.testsSucceededCount == 3
        results.containersFailedCount == 0
        StartRedisGrailsIntegrationExtension.redisContainer == null
    }

    void 'only the integration specifications fail, with the reason, when the container cannot be started'() {
        given: 'a version that Docker refuses without asking a registry'
        System.setProperty('redisContainerVersion', 'no such version')

        when:
        final results = runIntegrationTests()

        then: 'the specification that needs no Redis passes'
        results.testsSucceededCount == 1
        results.testsFailedCount == 0

        and: 'the integration specifications fail with why Redis is missing'
        with(failures(results)) {
            keySet() == ['ApplicationSpec', 'SubclassSpec'] as Set
            values().every { it instanceof IllegalStateException && it.cause }
            values()*.message.every { it.contains('Make Docker available, or set the redisUseRunningServer system property') }
        }
    }

    private static EmbeddedSpecRunner.SummarizedEngineExecutionResults runIntegrationTests() {
        // a run of its own, in which Spock starts, uses and stops only this extension
        final runner = new EmbeddedSpecRunner(
                throwFailure: false,
                extensionClasses: [StartRedisGrailsIntegrationExtension],
                configClasses: [RunnerConfiguration],
                inheritParentExtensions: false
        )
        runner.addClassImport('grails.testing.mixin.integration.Integration')
        runner.runWithImports(SPECIFICATIONS)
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
