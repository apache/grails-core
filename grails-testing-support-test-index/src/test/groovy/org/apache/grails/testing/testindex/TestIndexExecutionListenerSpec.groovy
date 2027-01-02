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
package org.apache.grails.testing.testindex

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

import org.jacoco.agent.rt.RT
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.TestSource
import org.junit.platform.engine.UniqueId
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor
import org.junit.platform.engine.support.descriptor.ClassSource
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.core.LauncherConfig
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.junit.platform.launcher.listeners.SummaryGeneratingListener
import org.junit.platform.launcher.listeners.TestExecutionSummary
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import static org.apache.grails.testing.testindex.TestIndexExecutionListener.DIRECTORY_PROPERTY
import static org.apache.grails.testing.testindex.TestIndexExecutionListener.PASSTHROUGH_PROPERTY

@RestoreSystemProperties
class TestIndexExecutionListenerSpec extends Specification {

    static class FirstFixtureSpec extends Specification {

        @Shared
        String shared = RT.hit('first shared')

        void setupSpec() {
            RT.hit('first setupSpec')
        }

        void cleanupSpec() {
            RT.hit('first cleanupSpec')
        }

        void 'a feature'() {
            expect:
            RT.hit('first feature')
        }
    }

    static class SecondFixtureSpec extends Specification {

        void 'a feature'() {
            expect:
            RT.hit('second feature')
        }
    }

    @TempDir
    Path tempDir

    Path index

    void setup() {
        index = tempDir.resolve('index')
        RT.start()
    }

    void cleanup() {
        RT.stop()
    }

    void 'the listener is registered for the JUnit Platform launcher to load'() {
        expect:
        ServiceLoader.load(TestExecutionListener).stream().anyMatch { it.type() == TestIndexExecutionListener }
    }

    void 'each test class is credited with what ran from the end of the class before it to its own end'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final listener = new TestIndexExecutionListener()

        when:
        RT.hit('before the first class')
        final first = launch(listener, FirstFixtureSpec)
        RT.hit('between the classes')
        final second = launch(listener, SecondFixtureSpec)
        RT.hit('after the last class')

        then:
        first.testsSucceededCount == 1
        second.testsSucceededCount == 1
        execFiles() == [FirstFixtureSpec, SecondFixtureSpec].collect { "${it.name}.exec" as String } as Set
        lines(FirstFixtureSpec) == ['before the first class', 'first shared', 'first setupSpec', 'first feature', 'first cleanupSpec']
        lines(SecondFixtureSpec) == ['between the classes', 'second feature']

        and: 'what ran after the last class is left in the agent'
        new String(RT.getAgent().getExecutionData(false), StandardCharsets.UTF_8) == 'after the last class\n'
    }

    void 'the first test class the listener sees start is marked as the startup test of the JVM'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final listener = new TestIndexExecutionListener()

        when:
        launch(listener, FirstFixtureSpec)
        launch(listener, SecondFixtureSpec)
        launch(listener, FirstFixtureSpec)

        then:
        startupMarkers() == ["${FirstFixtureSpec.name}.startup" as String] as Set
        Files.size(index.resolve("${FirstFixtureSpec.name}.startup")) == 0
    }

    void 'every JVM marks its own first test class, and a class first in several JVMs leaves one marker'() {
        given: 'three listeners writing to one directory, as three JVMs of one test task do'
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final first = new TestIndexExecutionListener()
        final second = new TestIndexExecutionListener()
        final third = new TestIndexExecutionListener()

        when:
        final warnings = stderr {
            launch(first, FirstFixtureSpec)
            launch(second, SecondFixtureSpec)
            launch(third, FirstFixtureSpec)
            launch(third, SecondFixtureSpec)
        }

        then:
        startupMarkers() == [FirstFixtureSpec, SecondFixtureSpec].collect { "${it.name}.startup" as String } as Set
        warnings.isEmpty()
        lines(SecondFixtureSpec) == ['second feature', 'second feature']
    }

    void 'a test class that runs again is appended to'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final listener = new TestIndexExecutionListener()

        when:
        launch(listener, SecondFixtureSpec)
        launch(listener, SecondFixtureSpec)

        then:
        lines(SecondFixtureSpec) == ['second feature', 'second feature']
    }

    void 'a nested test class is part of the test class that encloses it'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())

        when:
        final summary = launch(new TestIndexExecutionListener(), JupiterFixtures.OuterTest)

        then:
        summary.testsSucceededCount == 2
        execFiles() == ["${JupiterFixtures.OuterTest.name}.exec" as String] as Set
        lines(JupiterFixtures.OuterTest) as Set == ['outer test', 'inner test'] as Set
    }

    void 'everything drained from the agent is also appended to the passthrough file'() {
        given:
        final passthrough = tempDir.resolve('jacoco/test.exec')
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        System.setProperty(PASSTHROUGH_PROPERTY, passthrough.toString())
        final listener = new TestIndexExecutionListener()

        when:
        RT.hit('before the first class')
        launch(listener, FirstFixtureSpec)
        RT.hit('between the classes')
        launch(listener, SecondFixtureSpec)
        RT.hit('after the last class')

        then:
        Files.readAllLines(passthrough) == lines(FirstFixtureSpec) + lines(SecondFixtureSpec)
        !Files.readAllLines(passthrough).contains('after the last class')
    }

    void 'the passthrough file is not written without the directory property'() {
        given:
        final passthrough = tempDir.resolve('jacoco/test.exec')
        System.setProperty(PASSTHROUGH_PROPERTY, passthrough.toString())

        when:
        launch(new TestIndexExecutionListener(), FirstFixtureSpec)

        then:
        !Files.exists(passthrough)
        RT.drains() == 0
    }

    void 'nothing is recorded and the agent is left alone when the directory property is #description'() {
        given:
        if (directory != null) {
            System.setProperty(DIRECTORY_PROPERTY, directory)
        }

        when:
        final summary = launch(new TestIndexExecutionListener(), FirstFixtureSpec)

        then:
        summary.testsSucceededCount == 1
        !Files.exists(index)
        RT.drains() == 0
        startupMarkers().isEmpty()

        where:
        description | directory
        'not set'   | null
        'blank'     | ' '
    }

    void 'nothing is recorded when the JaCoCo agent is not loaded'() {
        given:
        RT.stop()
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        TestExecutionSummary summary = null

        when:
        final warnings = stderr {
            summary = launch(new TestIndexExecutionListener(), FirstFixtureSpec)
        }

        then:
        summary.testsSucceededCount == 1
        warnings.contains("${DIRECTORY_PROPERTY} is set but the JaCoCo agent is not loaded")
        warnings.contains('JaCoCo agent not started.')
        !Files.exists(index)
    }

    void 'nothing is recorded when the directory cannot be created'() {
        given:
        Files.createFile(index)
        System.setProperty(DIRECTORY_PROPERTY, index.resolve('nested').toString())
        TestExecutionSummary summary = null

        when:
        final warnings = stderr {
            summary = launch(new TestIndexExecutionListener(), FirstFixtureSpec)
        }

        then:
        summary.testsSucceededCount == 1
        warnings.contains('the files cannot be written')
        RT.drains() == 0
    }

    void 'a file or marker that cannot be written is reported and the tests still run'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final listener = new TestIndexExecutionListener()
        Files.delete(index)
        Files.createFile(index)
        TestExecutionSummary summary = null

        when:
        final warnings = stderr {
            summary = launch(listener, SecondFixtureSpec)
        }

        then:
        summary.testsSucceededCount == 1
        warnings.contains("cannot write ${index.resolve("${SecondFixtureSpec.name}.exec")}")
        warnings.contains("cannot write ${index.resolve("${SecondFixtureSpec.name}.startup")}")
    }

    void 'recording stops when the agent cannot be read'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final listener = new TestIndexExecutionListener()
        final first = testClass(FirstFixtureSpec)
        final second = testClass(SecondFixtureSpec)

        when:
        final warnings = stderr {
            listener.executionStarted(first)
            RT.breakAgent()
            listener.executionFinished(first, TestExecutionResult.successful())
            listener.executionStarted(second)
            listener.executionFinished(second, TestExecutionResult.successful())
        }

        then:
        warnings.count('cannot read the JaCoCo agent (java.lang.IllegalStateException: broken agent); not recording') == 1
        RT.drains() == 1
        execFiles() == ["${FirstFixtureSpec.name}.exec" as String] as Set
    }

    void 'test classes that run at the same time are each credited with what ran while they ran, with a single warning'() {
        given:
        final passthrough = tempDir.resolve('test.exec')
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        System.setProperty(PASSTHROUGH_PROPERTY, passthrough.toString())
        final listener = new TestIndexExecutionListener()
        final first = testClass(FirstFixtureSpec)
        final second = testClass(SecondFixtureSpec)
        final third = testClass(JupiterFixtures.OuterTest)

        when:
        final warnings = stderr {
            listener.executionStarted(first)
            RT.hit('first alone')
            listener.executionStarted(second)
            RT.hit('first and second')
            listener.executionFinished(first, TestExecutionResult.successful())
            RT.hit('second alone')
            listener.executionStarted(third)
            RT.hit('second and third')
            listener.executionFinished(second, TestExecutionResult.successful())
            listener.executionFinished(third, TestExecutionResult.successful())
        }

        then:
        lines(FirstFixtureSpec) == ['first alone', 'first and second']
        lines(SecondFixtureSpec) == ['first alone', 'first and second', 'second alone', 'second and third']
        lines(JupiterFixtures.OuterTest) == ['second alone', 'second and third']
        Files.readAllLines(passthrough) == ['first alone', 'first and second', 'second alone', 'second and third']
        warnings.readLines() == [
                "TestIndexExecutionListener: test classes ${FirstFixtureSpec.name} and ${SecondFixtureSpec.name} run at the same time in this JVM," +
                        ' so each is credited with what the other runs; run the test classes of a JVM one after another for an exact test index'
        ]
    }

    void 'the agent is not drained when #description starts or finishes'() {
        given:
        System.setProperty(DIRECTORY_PROPERTY, index.toString())
        final listener = new TestIndexExecutionListener()
        final identifier = identifier(type, source)

        when:
        listener.executionStarted(identifier)
        listener.executionFinished(identifier, TestExecutionResult.successful())

        then:
        RT.drains() == 0
        execFiles().isEmpty()

        where:
        description                          | type                          | source
        'a test with a class source'         | TestDescriptor.Type.TEST      | ClassSource.from(FirstFixtureSpec)
        'a container with a method source'   | TestDescriptor.Type.CONTAINER | MethodSource.from(FirstFixtureSpec.name, 'setupSpec')
        'a test with a method source'        | TestDescriptor.Type.TEST      | MethodSource.from(FirstFixtureSpec.name, 'setupSpec')
        'a container without a source'       | TestDescriptor.Type.CONTAINER | null
    }

    private static TestExecutionSummary launch(TestExecutionListener listener, Class<?> testClass) {
        final summary = new SummaryGeneratingListener()
        final request = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClass(testClass))
                .build()
        // only the listener under test: the one the launcher would load from META-INF/services reads the
        // system properties when it is created, and would record the same classes a second time
        LauncherFactory.create(LauncherConfig.builder().enableTestExecutionListenerAutoRegistration(false).build())
                .execute(request, listener, summary)
        summary.summary
    }

    private static TestIdentifier testClass(Class<?> type) {
        identifier(TestDescriptor.Type.CONTAINER, ClassSource.from(type))
    }

    private static TestIdentifier identifier(TestDescriptor.Type type, TestSource source) {
        final name = source instanceof ClassSource ? ((ClassSource) source).className : 'probe'
        TestIdentifier.from(new AbstractTestDescriptor(UniqueId.forEngine('probe').append('class', name), name, source) {

            @Override
            TestDescriptor.Type getType() {
                type
            }
        })
    }

    private static String stderr(Closure<?> work) {
        final original = System.err
        final buffer = new ByteArrayOutputStream()
        System.setErr(new PrintStream(buffer, true, StandardCharsets.UTF_8))
        try {
            work()
        }
        finally {
            System.setErr(original)
        }
        buffer.toString(StandardCharsets.UTF_8)
    }

    private Set<String> execFiles() {
        files('.exec')
    }

    private Set<String> startupMarkers() {
        files('.startup')
    }

    private Set<String> files(String extension) {
        Files.exists(index) ? Files.list(index).withCloseable { it.collect { it.fileName.toString() }.findAll { it.endsWith(extension) }.toSet() } : [] as Set<String>
    }

    private List<String> lines(Class<?> testClass) {
        Files.readAllLines(index.resolve("${testClass.name}.exec"))
    }
}
