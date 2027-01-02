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
package org.apache.grails.gradle.testselection.plugin

import java.nio.file.Files

import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.selection.TestSelection
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.BuildTask
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir

/**
 * Runs fixture builds that apply the plugin with Gradle TestKit. Every build runs with the configuration cache and
 * fails on any configuration cache problem; the fixtures have no repositories and get JUnit, Spock, the JaCoCo agent
 * and the test-index recorder as files (see this project's build script).
 *
 * <p>Spock comes first on the fixtures' test classpath, so the JUnit Platform runs a JVM's Spock specifications
 * before its JUnit Jupiter tests: a task with one Spock specification has that specification as the first test class
 * of its JVM, the startup test of the index. The order of several Spock specifications of one task is the order of
 * their class files on the disk, which no test relies on.</p>
 */
abstract class TestSelectionFunctionalSpec extends Specification {

    static final String PER_PROJECT_PLUGIN = 'org.apache.grails.gradle.test-selection'
    static final String AGGREGATE_PLUGIN = 'org.apache.grails.gradle.test-selection-aggregate'
    static final String GRAILS_PER_PROJECT_PLUGIN = 'org.apache.grails.gradle.grails-test-selection'
    static final String GRAILS_AGGREGATE_PLUGIN = 'org.apache.grails.gradle.grails-test-selection-aggregate'

    static final String RECORDER = path(System.getProperty('testselection.recorder'))
    static final String JACOCO_AGENT = path(System.getProperty('testselection.jacocoAgent'))
    static final List<String> FIXTURE_CLASSPATH = System.getProperty('testselection.fixtureClasspath').split(File.pathSeparator)
            .collect { String p -> path(p) }
            .sort { String p -> p.contains('/spock-core') ? 0 : 1 }

    @Shared
    File testKitDir

    @TempDir
    File tempDir

    File projectDir

    void setupSpec() {
        testKitDir = Files.createTempDirectory('test-selection-testkit').toFile()
        new File(testKitDir, 'gradle.properties').text = 'org.gradle.configuration-cache=true\norg.gradle.configuration-cache.problems=fail\n'
    }

    void cleanupSpec() {
        testKitDir?.deleteDir()
    }

    void setup() {
        projectDir = tempDir.canonicalFile
    }

    File file(String relativePath) {
        File file = new File(projectDir, relativePath)
        file.parentFile.mkdirs()
        file
    }

    void write(String relativePath, String text) {
        file(relativePath).text = text.stripIndent()
    }

    BuildResult run(String... args) {
        runner(args).build()
    }

    BuildResult runAndFail(String... args) {
        runner(args).buildAndFail()
    }

    GradleRunner runner(String... args) {
        GradleRunner.create()
                .withProjectDir(projectDir)
                .withTestKitDir(testKitDir)
                .withPluginClasspath()
                .withArguments(args.toList() + ['--stacktrace', '--warning-mode', 'fail'])
                .forwardOutput()
    }

    String git(String... args) {
        List<String> command = ['git', '-c', 'user.name=Test', '-c', 'user.email=test@example.com', '-c', 'commit.gpgsign=false',
                                '-c', 'tag.gpgsign=false', '-c', 'init.defaultBranch=main', '-c', 'core.hooksPath=' + new File(tempDir, 'no-hooks')]
        command.addAll(args)
        ProcessBuilder builder = new ProcessBuilder(command).directory(projectDir).redirectErrorStream(true)
        builder.environment().put('GIT_CONFIG_NOSYSTEM', '1')
        builder.environment().put('GIT_CONFIG_GLOBAL', new File(tempDir, 'gitconfig').absolutePath)
        Process process = builder.start()
        String output = process.inputStream.text
        assert process.waitFor() == 0: "git ${args.join(' ')} failed: ${output}"
        output
    }

    /** A git repository with everything committed and {@code origin/main} at its HEAD. */
    void initRepository() {
        write('.gitignore', '''\
            build/
            .gradle/
            '''.stripIndent())
        git('init', '-q')
        commitAll('initial')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
    }

    void commitAll(String message) {
        git('add', '-A')
        git('commit', '-q', '-m', message)
    }

    String head() {
        git('rev-parse', 'HEAD').trim()
    }

    /** The dependencies and recorder wiring every fixture project with tests needs. */
    static String fixtureWiring() {
        """\
            dependencies {
                implementation localGroovy()
                testImplementation files(${FIXTURE_CLASSPATH.collect { String p -> "'${p}'" }.join(', ')})
            }
            testSelection {
                recorder = files('${RECORDER}')
            }
            pluginManager.withPlugin('jacoco') {
                dependencies {
                    jacocoAgent files('${JACOCO_AGENT}')
                }
            }
            tasks.withType(Test).configureEach {
                useJUnitPlatform()
            }
            """.stripIndent()
    }

    /** A class that records it ran, and fails when the given file exists. */
    void groovyClass(String dir, String className, String body = '') {
        String pkg = className.substring(0, className.lastIndexOf('.'))
        String simple = className.substring(className.lastIndexOf('.') + 1)
        write("${dir}/${className.replace('.', '/')}.groovy", """\
            package ${pkg}

            class ${simple} {
                ${body}
            }
            """)
    }

    /** A Spock specification of the class under test, which records its name in build/ran.txt when it runs. */
    void spockSpec(String dir, String specName, String calls) {
        String pkg = specName.substring(0, specName.lastIndexOf('.'))
        String simple = specName.substring(specName.lastIndexOf('.') + 1)
        write("${dir}/${specName.replace('.', '/')}.groovy", """\
            package ${pkg}

            import spock.lang.Specification

            class ${simple} extends Specification {
                void 'it runs'() {
                    when:
                    new File('build').mkdirs()
                    new File('build/ran.txt') << '${simple}\\n'
                    ${calls}

                    then:
                    !new File('fail-${simple}').exists()
                }
            }
            """)
    }

    /**
     * A JUnit Jupiter test of the class under test, which records its name in build/ran.txt when it runs, and fails when
     * the file {@code fail-<simple name>} exists or the condition, a Java expression, is false.
     */
    void jupiterTest(String dir, String testName, String condition) {
        String pkg = testName.substring(0, testName.lastIndexOf('.'))
        String simple = testName.substring(testName.lastIndexOf('.') + 1)
        write("${dir}/${testName.replace('.', '/')}.java", """\
            package ${pkg};

            import java.io.File;
            import java.io.FileWriter;
            import java.io.IOException;

            import org.junit.jupiter.api.Test;

            import static org.junit.jupiter.api.Assertions.assertFalse;
            import static org.junit.jupiter.api.Assertions.assertTrue;

            class ${simple} {

                @Test
                void itRuns() throws IOException {
                    new File("build").mkdirs();
                    try (FileWriter writer = new FileWriter("build/ran.txt", true)) {
                        writer.write("${simple}\\n");
                    }
                    assertTrue(${condition});
                    assertFalse(new File("fail-${simple}").exists());
                }
            }
            """)
    }

    /** The test classes that ran since build/ran.txt was last deleted, in any project directory. */
    Set<String> ran(String projectPath = '.') {
        File ranFile = new File(projectDir, "${projectPath}/build/ran.txt")
        ranFile.file ? ranFile.readLines().findAll { it } as Set : [] as Set
    }

    void clearRan(String projectPath = '.') {
        new File(projectDir, "${projectPath}/build/ran.txt").delete()
    }

    /** The selection in the build directory of the aggregator in the given directory. */
    TestSelection selection(String aggregatorDir = '.') {
        TestSelection.load(new File(projectDir, "${aggregatorDir}/build/test-selection.json"))
    }

    /** The index in the build directory of the aggregator in the given directory. */
    TestIndex index(String aggregatorDir = '.') {
        TestIndex.load(new File(projectDir, "${aggregatorDir}/build/test-index.json"))
    }

    static TaskOutcome outcome(BuildResult result, String taskPath) {
        BuildTask task = result.task(taskPath)
        assert task != null: "${taskPath} did not run"
        task.outcome
    }

    private static String path(String value) {
        value?.replace('\\', '/')
    }
}
