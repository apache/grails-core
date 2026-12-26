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
package org.grails.gradle.plugin.core

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome

/**
 * The tasks that run the packaged application have nothing to run in a Grails plugin, whose executable jar is
 * disabled. The plugin's own jar is written to the path that archive would have had, so they once read the output of
 * the {@code jar} task without depending on it, and failed a build that ran them in every project.
 */
class GrailsPluginGradlePluginTraceSpec extends GradleSpecification {

    void 'a plugin is not traced for a native image, and does not fail a build that traces the application'() {
        given:
            setupTestResourceProject('plugin-trace')

        when: 'the jar is built too, as it is for the application that uses the plugin'
            BuildResult result = executeTask('jar', ['traceNativeMetadata'])

        then:
            result.task(':jar').outcome == TaskOutcome.SUCCESS
            result.task(':traceNativeMetadata').outcome == TaskOutcome.SKIPPED
    }

    void 'no AOT cache is trained for a plugin, even where one is asked for in every project'() {
        given:
            setupTestResourceProject('plugin-trace')

        when:
            BuildResult result = executeTask('jar', ['extractAotCacheApplication', 'trainAotCache'])

        then:
            result.task(':jar').outcome == TaskOutcome.SUCCESS
            result.task(':extractAotCacheApplication').outcome == TaskOutcome.SKIPPED
            result.task(':trainAotCache').outcome == TaskOutcome.SKIPPED
    }

    void 'a plugin that builds an executable jar again is traced as an application is'() {
        given: 'one with a name of its own, since the plugin jar has taken the default one'
            GradleRunner runner = setupTestResourceProject('plugin-trace')
            new File(runner.projectDir, 'build.gradle') << '''
                bootJar {
                    enabled = true
                    archiveClassifier = 'boot'
                    mainClass = 'demo.Greeting'
                }
                grails.nativeMetadata.javaExecutable = 'no-graalvm-here'
                '''.stripIndent()

        when:
            BuildResult result = runner.withArguments('traceNativeMetadata').forwardOutput().buildAndFail()

        then: 'which gets as far as looking for the agent'
            result.task(':bootJar').outcome == TaskOutcome.SUCCESS
            result.output.contains('has no native-image-agent')
    }
}
