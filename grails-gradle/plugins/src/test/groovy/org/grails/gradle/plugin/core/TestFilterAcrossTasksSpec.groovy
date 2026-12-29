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

import org.gradle.TaskExecutionRequest
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

/**
 * What of the command line {@link TestFilterAcrossTasks} takes for the filter: the patterns that follow
 * {@code --tests}, and of a test task the ones it was given there and not by its build script.
 */
class TestFilterAcrossTasksSpec extends Specification {

    @TempDir
    File projectDir

    def "the filter of the command line #arguments is #patterns"() {
        given:
        List<TaskExecutionRequest> requests = arguments.collect { List<String> args -> [getArgs: { args }] as TaskExecutionRequest }

        expect:
        TestFilterAcrossTasks.patterns(requests) == patterns

        where:
        arguments                                                                    || patterns
        [['test', '--tests', 'BookSpec']]                                            || ['BookSpec']
        [['test', '--tests=*BookSpec.saves a book']]                                 || ['*BookSpec.saves a book']
        [['test', '--tests', 'A'], ['integrationTest', '--tests', 'A', '--tests=B']] || ['A', 'B']
        [['test', '--info', '--rerun']]                                              || []
        [['test', '--tests']]                                                        || []
        []                                                                           || []
    }

    def "the patterns of a test task are those of --tests, and not those its build script gives its filter"() {
        given:
        Project project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.pluginManager.apply('java')
        Test test = project.tasks.named('test', Test).get()
        test.filter.includeTestsMatching('ByTheBuildScript*')

        expect: 'a task without --tests has none'
        TestFilterAcrossTasks.commandLinePatterns(test) == [] as Set

        when: 'it is given --tests'
        test.setTestNameIncludePatterns(['BookSpec', '*AuthorSpec'])

        then:
        TestFilterAcrossTasks.commandLinePatterns(test) == ['BookSpec', '*AuthorSpec'] as Set
    }
}
