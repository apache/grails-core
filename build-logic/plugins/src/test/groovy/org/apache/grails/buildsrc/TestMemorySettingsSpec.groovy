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
package org.apache.grails.buildsrc

import groovy.json.JsonSlurper

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import spock.lang.Specification
import spock.lang.TempDir

/**
 * The memory report's settings script, gradle/test-memory.settings.gradle, applied to a build whose project has two
 * Test tasks, run by a JUnit Platform engine of the fixture's own: each test class it is given keeps 24 MiB and drops
 * 160 MiB, and KilledCheck has its JVM killed, which then cannot log its exit. The project compiles Groovy in a compiler
 * daemon with a heap of 256 MiB, and its tests with a forked javac.
 */
class TestMemorySettingsSpec extends Specification {

    private static final File SETTINGS_SCRIPT = new File('../../gradle/test-memory.settings.gradle').canonicalFile

    @TempDir
    File projectDir

    def setup() {
        // The script lies where every build of the repository applies it from.
        write('gradle/test-memory.settings.gradle', SETTINGS_SCRIPT.text)
        write('settings.gradle', '''
            apply from: file('gradle/test-memory.settings.gradle')
            rootProject.name = 'memory-fixture'
            include 'lib'
            buildCache {
                local {
                    directory = file('build-cache')
                }
            }
        ''')
        write('lib/build.gradle', """
            plugins {
                id 'groovy'
            }

            dependencies {
                implementation localGroovy()
                testImplementation files(${platformJars().collect { "'${it.absolutePath.replace('\\', '/')}'" }.join(', ')})
            }

            tasks.withType(GroovyCompile).configureEach {
                groovyOptions.forkOptions.memoryMaximumSize = '256m'
            }

            tasks.withType(JavaCompile).configureEach {
                options.fork = true
            }

            tasks.withType(Test).configureEach {
                useJUnitPlatform()
                maxHeapSize = '96m'
            }

            tasks.named('test', Test) {
                forkEvery = 1
                include 'fixture/FirstCheck.class', 'fixture/SecondCheck.class'
            }

            tasks.register('integrationTest', Test) {
                testClassesDirs = sourceSets.test.output.classesDirs
                classpath = sourceSets.test.runtimeClasspath
                include 'fixture/KilledCheck.class'
            }
        """)
        write('lib/src/main/groovy/fixture/Lib.groovy', 'package fixture; class Lib { String name }')
        write('lib/src/test/java/fixture/FirstCheck.java', 'package fixture; public class FirstCheck {}')
        write('lib/src/test/java/fixture/SecondCheck.java', 'package fixture; public class SecondCheck {}')
        write('lib/src/test/java/fixture/KilledCheck.java', 'package fixture; public class KilledCheck {}')
        write('lib/src/test/resources/META-INF/services/org.junit.platform.engine.TestEngine', 'fixture.AllocatingEngine')
        write('lib/src/test/java/fixture/AllocatingEngine.java', '''
            package fixture;

            import org.junit.platform.engine.EngineDiscoveryRequest;
            import org.junit.platform.engine.EngineExecutionListener;
            import org.junit.platform.engine.ExecutionRequest;
            import org.junit.platform.engine.TestDescriptor;
            import org.junit.platform.engine.TestEngine;
            import org.junit.platform.engine.TestExecutionResult;
            import org.junit.platform.engine.UniqueId;
            import org.junit.platform.engine.discovery.ClassSelector;
            import org.junit.platform.engine.support.descriptor.ClassSource;
            import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
            import org.junit.platform.engine.support.descriptor.EngineDescriptor;

            public class AllocatingEngine implements TestEngine {

                static byte[][] kept;

                public String getId() {
                    return "allocating";
                }

                public TestDescriptor discover(EngineDiscoveryRequest request, UniqueId id) {
                    EngineDescriptor engine = new EngineDescriptor(id, "allocating");
                    for (ClassSelector selector : request.getSelectorsByType(ClassSelector.class)) {
                        if (selector.getClassName().endsWith("Check")) {
                            engine.addChild(new AbstractTestDescriptor(id.append("class", selector.getClassName()), selector.getClassName(),
                                    ClassSource.from(selector.getClassName())) {
                                public Type getType() {
                                    return Type.TEST;
                                }
                            });
                        }
                    }
                    return engine;
                }

                public void execute(ExecutionRequest request) {
                    EngineExecutionListener listener = request.getEngineExecutionListener();
                    TestDescriptor root = request.getRootTestDescriptor();
                    listener.executionStarted(root);
                    for (TestDescriptor test : root.getChildren()) {
                        listener.executionStarted(test);
                        if (test.getDisplayName().endsWith("KilledCheck")) {
                            kill();
                        }
                        kept = new byte[24][];
                        for (int i = 0; i < 24; i++) {
                            kept[i] = new byte[1 << 20];
                        }
                        for (int i = 0; i < 160; i++) {
                            byte[] garbage = new byte[1 << 20];
                            garbage[i] = 1;
                        }
                        listener.executionFinished(test, TestExecutionResult.successful());
                    }
                    listener.executionFinished(root, TestExecutionResult.successful());
                }

                // As the system kills a process, the OOM killer or a timeout: the JVM writes nothing more.
                private static void kill() {
                    String pid = String.valueOf(ProcessHandle.current().pid());
                    try {
                        new ProcessBuilder(System.getProperty("os.name").startsWith("Windows")
                                ? new String[] {"taskkill", "/F", "/PID", pid}
                                : new String[] {"kill", "-9", pid}).start().waitFor();
                        Thread.sleep(60000);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        ''')
    }

    void 'every Test task of a project logs the garbage collections of each of its JVMs, next to a task.json naming it'() {
        when: 'as CI runs them, going on after a failed task'
        BuildResult result = runner('test', 'integrationTest', '--continue', '-PtestMemoryReport').buildAndFail()

        then:
        result.task(':lib:test').outcome == TaskOutcome.SUCCESS
        result.task(':lib:integrationTest').outcome == TaskOutcome.FAILED

        and: 'the test task, whose two test classes ran in a JVM each'
        taskJson('test') == [format: 1, build: 'root', task: ':lib:test', maxHeapSize: '96m', maxParallelForks: 1, forkEvery: 1]
        List<File> testLogs = gcLogs('test')
        testLogs.size() == 2
        testLogs.every { it.text.contains('Heap Max Capacity: 96M') }
        testLogs.every { it.text.contains('Pause Young') }
        testLogs.every { exitRecorded(it) }

        and: 'the other Test task of the same project, whose JVM was killed, in a directory of its own'
        taskJson('integrationTest').task == ':lib:integrationTest'
        List<File> integrationLogs = gcLogs('integrationTest')
        integrationLogs.size() == 1
        integrationLogs[0].text.contains('Heap Max Capacity: 96M')
        !exitRecorded(integrationLogs[0])
    }

    void 'a later run of a Test task replaces the logs of the earlier one'() {
        given:
        build('test', '-PtestMemoryReport')
        new File(projectDir, 'lib/build/test-memory/test/gc-1-earlier.log').text = 'an earlier log'

        when:
        build('test', '--rerun', '-PtestMemoryReport')

        then:
        gcLogs('test').size() == 2
        !new File(projectDir, 'lib/build/test-memory/test/gc-1-earlier.log').exists()
    }

    void 'nothing is logged without the property, nor with the property set to false'() {
        when:
        build('test', *arguments)

        then:
        !new File(projectDir, 'lib/build/test-memory').exists()

        where:
        arguments << [[], ['-PtestMemoryReport=false']]
    }

    void 'the GRAILS_TEST_MEMORY_REPORT environment variable turns it on as the property does'() {
        when:
        runner('test').withEnvironment(System.getenv() + [GRAILS_TEST_MEMORY_REPORT: 'true']).build()

        then:
        gcLogs('test').size() == 2
    }

    void 'the Test tasks of an included build, such as build-logic, are named after the directory of that build'() {
        given:
        write('settings.gradle', '''
            apply from: file('gradle/test-memory.settings.gradle')
            rootProject.name = 'memory-fixture'
            includeBuild 'other'
        ''')
        write('other/settings.gradle', '''
            apply from: file('../gradle/test-memory.settings.gradle')
            rootProject.name = 'other'
            include 'lib'
        ''')
        new File(projectDir, 'lib').renameTo(new File(projectDir, 'other/lib'))

        when:
        build(':other:lib:test', '-PtestMemoryReport')

        then:
        Map task = new JsonSlurper().parse(new File(projectDir, 'other/lib/build/test-memory/test/task.json')) as Map
        task.build == 'other'
        task.task == ':lib:test'
        new File(projectDir, 'other/lib/build/test-memory/test').listFiles().count { it.name.startsWith('gc-') } == 2
    }

    void 'the logs are written when the configuration is reused from the configuration cache'() {
        given:
        List<String> tasks = ['compileGroovy', '--rerun', 'test', '--rerun', '--configuration-cache', '-PtestMemoryReport']
        BuildResult first = build(*tasks)
        new File(projectDir, 'lib/build/test-memory').deleteDir()
        new File(projectDir, 'build/compile-memory').deleteDir()

        when:
        BuildResult result = build(*tasks)

        then:
        first.output.contains('Configuration cache entry stored.')
        result.output.contains('Reusing configuration cache.')
        taskJson('test').task == ':lib:test'
        gcLogs('test').size() == 2
        compileWindow('groovyc', ':lib:compileGroovy').end >= compileWindow('groovyc', ':lib:compileGroovy').start
        compilerLogs('groovyc').size() == 1
    }

    void 'the compiler daemons log their collections, and each compile task when it ran, in the build that ran it'() {
        when:
        build('compileGroovy', 'compileTestJava', '-PtestMemoryReport')

        then: 'one log for each daemon, with the time of each line and the heap limit of the daemon'
        File groovyc = compilerLogs('groovyc').first()
        groovyc.text.contains('Heap Max Capacity: 256M')
        groovyc.readLines().find { it.contains('Using ') } =~ /^\[[0-9.]+s\]\[\d+ms\]\[info\]\[gc\s*\] Using /
        compilerLogs('javac').size() == 1

        and: 'when each compile task ran, in the build that build.json names'
        Map build = new JsonSlurper().parse(new File(projectDir, 'build/compile-memory/build.json')) as Map
        build.build == 'root'
        Map groovy = compileWindow('groovyc', ':lib:compileGroovy')
        Map java = compileWindow('javac', ':lib:compileTestJava')
        [groovy, java].every { it.build == build.started && it.start >= build.started && it.end >= it.start }
    }

    void 'the compiler daemons are the ones the build starts without the switch'() {
        when: 'with a heap limit of their own, so that no daemon of an earlier build can serve them'
        write('lib/gradle.properties', "compilerHeap=${heap}m")
        file('lib/build.gradle').text = file('lib/build.gradle').text.replace("memoryMaximumSize = '256m'", "memoryMaximumSize = compilerHeap")
        BuildResult on = build('compileGroovy', 'compileTestGroovy', '--info', '-PtestMemoryReport')
        new File(projectDir, 'lib/build').deleteDir()
        write('lib/gradle.properties', "compilerHeap=${heap + 1}m")
        BuildResult off = build('compileGroovy', 'compileTestGroovy', '--info')

        then:
        daemonsStarted(on, "${heap}m") == daemonsStarted(off, "${heap + 1}m")
        daemonsStarted(on, "${heap}m") == 1

        and: 'the same heap limit, which the switch leaves alone'
        compilerLogs('groovyc').first().text.contains("Heap Max Capacity: ${heap}M")

        where:
        heap = 320
    }

    void 'a compile that runs out of heap leaves the collections it logged'() {
        given: 'a class too large for a compiler daemon of 48 MiB'
        file('lib/build.gradle').text = file('lib/build.gradle').text.replace("memoryMaximumSize = '256m'", "memoryMaximumSize = '48m'")
        write('lib/src/main/groovy/fixture/Large.groovy',
                'package fixture\nclass Large {\n' + (1..4000).collect { "    String m${it}(String a) { a + '${it}' + a.reverse() }" }.join('\n') + '\n}')

        when:
        BuildResult result = runner('compileGroovy', '-PtestMemoryReport').buildAndFail()

        then: 'the parser reports the heap it ran out of as a failed parse'
        result.task(':lib:compileGroovy').outcome == TaskOutcome.FAILED
        File log = compilerLogs('groovyc').first()
        log.text.contains('Heap Max Capacity: 48M')
        log.readLines().any { it =~ /Pause Full .*->4\dM\(48M\)/ }
        compileWindow('groovyc', ':lib:compileGroovy').end == null
    }

    void 'a compile result cached with the switch on serves a build with the switch off'() {
        given:
        build('compileGroovy', 'compileTestJava', '--build-cache', '-PtestMemoryReport')
        new File(projectDir, 'lib/build').deleteDir()

        when:
        BuildResult result = build('compileGroovy', 'compileTestJava', '--build-cache')

        then:
        result.task(':lib:compileGroovy').outcome == TaskOutcome.FROM_CACHE
        result.task(':lib:compileTestJava').outcome == TaskOutcome.FROM_CACHE
    }

    void 'a Test task taken from the build cache brings the logs of the run that was cached'() {
        given:
        build('test', '--build-cache', '-PtestMemoryReport')
        new File(projectDir, 'lib/build').deleteDir()

        when:
        BuildResult result = build('test', '--build-cache', '-PtestMemoryReport')

        then:
        result.task(':lib:test').outcome == TaskOutcome.FROM_CACHE
        taskJson('test').task == ':lib:test'
        gcLogs('test').size() == 2
    }

    private BuildResult build(String... arguments) {
        runner(arguments).build()
    }

    private GradleRunner runner(String... arguments) {
        GradleRunner.create()
                .withProjectDir(projectDir)
                .withArguments(arguments.toList() + ['--offline', '--stacktrace'])
                .withEnvironment(System.getenv().findAll { it.key != 'GRAILS_TEST_MEMORY_REPORT' })
    }

    private Map compileWindow(String compiler, String task) {
        new JsonSlurper().parse(new File(projectDir, "build/compile-memory/tasks/${compiler}${task.replace(':', '_')}.json")) as Map
    }

    private List<File> compilerLogs(String compiler) {
        (new File(projectDir, 'build/compile-memory').listFiles() ?: [] as File[])
                .findAll { it.name ==~ /${compiler}-\d+\.log/ }
    }

    // The compiler daemons a build started, told apart by their heap limit.
    private static int daemonsStarted(BuildResult result, String heap) {
        result.output.readLines().count { it.contains('Started Gradle worker daemon') && it.contains("maxHeapSize=${heap}") }
    }

    private File file(String path) {
        new File(projectDir, path)
    }

    private Map taskJson(String task) {
        new JsonSlurper().parse(new File(projectDir, "lib/build/test-memory/${task}/task.json")) as Map
    }

    private List<File> gcLogs(String task) {
        (new File(projectDir, "lib/build/test-memory/${task}").listFiles() ?: [] as File[])
                .findAll { it.name.startsWith('gc-') && it.name.endsWith('.log') }
                .sort { it.name }
    }

    // The heap summary a JVM logs when it exits: gc,heap,exit before JDK 24, gc,exit since.
    private static boolean exitRecorded(File log) {
        log.readLines().any { it =~ /\[gc,(heap,)?exit\s*\] Heap$/ }
    }

    private void write(String path, String text) {
        File file = new File(projectDir, path)
        file.parentFile.mkdirs()
        file.text = text.stripIndent().trim() + '\n'
    }

    // The JUnit Platform of this spec's own classpath, for the fixture's engine: the fixture builds offline.
    private static List<File> platformJars() {
        System.getProperty('java.class.path').split(File.pathSeparator)
                .collect { new File(it) }
                .findAll { it.name ==~ /(junit-platform-(commons|engine|launcher)|opentest4j|apiguardian-api)-.*\.jar/ }
    }
}
