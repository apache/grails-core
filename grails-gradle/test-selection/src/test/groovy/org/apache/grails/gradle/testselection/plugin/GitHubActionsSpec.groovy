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

import org.apache.grails.gradle.testselection.selection.TestSelection
import spock.lang.Specification
import spock.lang.TempDir

class GitHubActionsSpec extends Specification {

    @TempDir
    File dir

    void 'outside GitHub Actions nothing is written'() {
        when:
        GitHubActions.summary([:], '# Test selection')
        GitHubActions.outputs([:], new TestSelection())

        then:
        dir.list().length == 0
    }

    void 'a full run reports -1 selected and the advisory tasks to run'() {
        given:
        File outputs = new File(dir, 'output')
        File summary = new File(dir, 'summary')
        Map<String, String> env = [(GitHubActions.OUTPUT): outputs.path, (GitHubActions.SUMMARY): summary.path]
        TestSelection selection = new TestSelection(reason: 'no test index')
        selection.recommend(':app:nightlyTest', 'full run')
        selection.recommend(':api:nightlyTest', 'full run')

        when:
        GitHubActions.outputs(env, selection)
        GitHubActions.summary(env, '# Test selection')
        GitHubActions.summary(env, '# Shadow')

        then:
        outputs.text == 'mode=full\nselected=-1\nadvisory=:api:nightlyTest :app:nightlyTest\n'
        summary.text == '# Test selection\n# Shadow\n'
    }

    void 'a selective run reports the number of selected test classes'() {
        given:
        File outputs = new File(dir, 'output')
        TestSelection selection = new TestSelection(mode: TestSelection.MODE_SELECTED)
        selection.select(':app:test', 'a.ASpec', 'why')
        selection.select(':app:integrationTest', 'a.ASpec', 'why')

        when:
        GitHubActions.outputs([(GitHubActions.OUTPUT): outputs.path], selection)

        then:
        outputs.text == 'mode=selected\nselected=2\nadvisory=\n'
    }
}
