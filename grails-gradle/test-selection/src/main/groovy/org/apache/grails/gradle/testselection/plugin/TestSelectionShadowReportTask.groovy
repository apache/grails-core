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

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.shadow.ShadowReport
import org.apache.grails.gradle.testselection.shadow.ShadowTaskResult
import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask

/**
 * Aggregates what the test tasks of the projects of an aggregator's group recorded in shadow mode
 * ({@code -Pgrails.test.selection.shadow}) into {@link #getReportJson()} and {@link #getReportMarkdown()}
 * ({@code build/test-selection-shadow.json} and {@code .md} of the aggregator): the test classes that ran, those the
 * selection would have left out, and the failures among them. In shadow mode every test task of the group is finalized
 * by this task, so it runs after failing tests too.
 */
@CompileStatic
@UntrackedTask(because = 'it aggregates whatever the test tasks recorded last')
abstract class TestSelectionShadowReportTask extends DefaultTask {

    /** The {@code build/test-selection-shadow} directory of every project of the group. */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    abstract ConfigurableFileCollection getShadowResults()

    @OutputFile
    abstract RegularFileProperty getReportJson()

    @OutputFile
    abstract RegularFileProperty getReportMarkdown()

    @Input
    abstract Property<Boolean> getGithubActions()

    /** The reporting hooks, run with a copy of the report once it is written. */
    @Internal
    List<Action<? super ShadowReport>> hooks = []

    @TaskAction
    void report() {
        ShadowReport report = new ShadowReport()
        for (File dir : shadowResults.files) {
            File[] files = dir.listFiles()
            for (File file : (files ?: new File[0]).sort { File f -> f.name }) {
                if (file.file && file.name.endsWith('.json')) {
                    report.add(ShadowTaskResult.fromJson(file.getText('UTF-8')))
                }
            }
        }
        if (report.tasks.isEmpty()) {
            logger.warn('Test selection shadow report: no test task recorded a shadow result; run the test tasks with ' +
                    '-Pgrails.test.selection=<file> -Pgrails.test.selection.shadow')
        }
        String json = report.toJson()
        String markdown = report.toMarkdown()
        write(reportJson.get().asFile, json)
        write(reportMarkdown.get().asFile, markdown)
        logger.lifecycle(markdown)
        if (githubActions.get()) {
            GitHubActions.summary(System.getenv(), markdown)
        }
        Hooks.run(hooks, { ShadowReport.fromJson(json) }, logger, 'onShadowReport')
    }

    private static void write(File file, String text) {
        file.parentFile.mkdirs()
        file.setText(text, 'UTF-8')
    }
}
