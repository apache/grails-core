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

import java.time.Instant
import javax.inject.Inject

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.index.TestIndex
import org.apache.grails.gradle.testselection.index.TestIndexBuilder
import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.process.ExecOperations

/**
 * Folds the per-test execution data the test tasks of the projects of an aggregator's group recorded with
 * {@code -Pgrails.test.index} ({@code build/test-index/<task name>/<test class>.exec}) into the test index,
 * {@link #getIndexJson()} ({@code build/test-index.json} of the aggregator), with the commit of the checkout. It fails
 * when nothing was recorded.
 *
 * <p>{@link TestSelectionExtension#onIndex} runs a reporting action with the new index, or a {@code doLast} action can
 * read {@link #getIndexJson()} with {@link TestIndex#load(File)}.</p>
 */
@CompileStatic
@UntrackedTask(because = 'it records the commit of the git checkout and reads whatever the test tasks recorded last')
abstract class TestIndexTask extends DefaultTask {

    private static final String EXEC_SUFFIX = '.exec'

    /** The {@code build/test-index} directory of every project of the group. */
    @Internal
    abstract SetProperty<ResolvedArtifactResult> getRecordings()

    /** The build's root directory, where git runs. */
    @Internal
    abstract DirectoryProperty getRootDirectory()

    /** The test index. */
    @OutputFile
    abstract RegularFileProperty getIndexJson()

    /** The reporting hooks, run with a copy of the index once it is written. */
    @Internal
    List<Action<? super TestIndex>> hooks = []

    @Inject
    abstract ExecOperations getExecOperations()

    @TaskAction
    void buildIndex() {
        Map<String, File> taskDirs = new TreeMap<>()
        for (ResolvedArtifactResult recording : recordings.get()) {
            ComponentIdentifier id = recording.id.componentIdentifier
            if (!(id instanceof ProjectComponentIdentifier)) {
                continue
            }
            String projectPath = ((ProjectComponentIdentifier) id).projectPath
            File[] dirs = recording.file.listFiles()
            for (File dir : (dirs ?: new File[0])) {
                if (dir.directory && dir.listFiles()?.any { File f -> f.name.endsWith(EXEC_SUFFIX) }) {
                    taskDirs.put("${projectPath == ':' ? '' : projectPath}:${dir.name}".toString(), dir)
                }
            }
        }
        if (taskDirs.isEmpty()) {
            throw new GradleException('No per-test coverage was recorded: run the test tasks with -Pgrails.test.index first, ' +
                    'in projects that apply the org.apache.grails.gradle.test-selection plugin and belong to the group of this aggregator')
        }
        TestIndex index = TestIndexBuilder.build(taskDirs, headCommit(), Instant.now(), rootDirectory.get().asFile)
        String json = index.toJson()
        File output = indexJson.get().asFile
        output.parentFile.mkdirs()
        output.setText(json, 'UTF-8')
        logger.lifecycle("Test index: ${index.tests.size()} test classes over ${taskDirs.keySet().join(', ')}, " +
                "${index.classes.size()} classes -> ${output}")
        Hooks.run(hooks, { TestIndex.fromJson(json) }, logger, 'onIndex')
    }

    private String headCommit() {
        try {
            return new ExecGitCommands(execOperations, rootDirectory.get().asFile).run(['rev-parse', 'HEAD']).trim()
        } catch (Exception e) {
            logger.warn("Test index: cannot read the commit of the checkout (${e.message}); the index records none, " +
                    'so only a selection from a list of changed files can use it')
            return null
        }
    }
}
