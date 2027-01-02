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
import org.apache.grails.gradle.testselection.index.TestIndexBuilder
import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

/**
 * Runs before a test task records per-test execution data: the recorder appends, so the directory is emptied first;
 * the task's classpath is written to it, where {@code testIndex} finds the class files of the classes the tests
 * executed, and the source files they name ({@value TestIndexBuilder#CLASSPATH_FILE}); and a warning is logged when
 * the task runs test classes in parallel inside one JVM, which the index cannot tell apart. When the project's JaCoCo
 * includes are derived from its own package roots, the roots of the build's own classes on the task's classpath are
 * added to them (see {@link PackageRoots#ofClasspath}), so that a test records the classes of every project of the
 * build it runs.
 */
@CompileStatic
class PrepareIndexRecording implements Action<Task> {

    private final File indexDir
    private final String parallelWarning
    private final JacocoTaskExtension derivedIncludes
    private final File buildRoot

    /**
     * @param indexDir the task's index directory
     * @param parallelWarning the warning to log, or null when the task does not run test classes in parallel
     * @param derivedIncludes the task's JaCoCo extension when its includes are the project's own package roots, which
     * the roots of the build's classes on the classpath widen; null when the build set the includes
     * @param buildRoot the build's root directory
     */
    PrepareIndexRecording(File indexDir, String parallelWarning, JacocoTaskExtension derivedIncludes, File buildRoot) {
        this.indexDir = indexDir
        this.parallelWarning = parallelWarning
        this.derivedIncludes = derivedIncludes
        this.buildRoot = buildRoot
    }

    @Override
    void execute(Task task) {
        if (indexDir.exists() && !indexDir.deleteDir()) {
            throw new IllegalStateException("Cannot empty the test index directory ${indexDir}")
        }
        indexDir.mkdirs()
        if (task instanceof Test) {
            Set<File> classpath = ((Test) task).classpath.files
            new File(indexDir, TestIndexBuilder.CLASSPATH_FILE).setText(classpath*.absolutePath.join('\n') + '\n', 'UTF-8')
            if (derivedIncludes != null && derivedIncludes.includes) {
                derivedIncludes.includes = PackageRoots.ofClasspath(derivedIncludes.includes, classpath, buildRoot)
            }
        }
        if (parallelWarning) {
            task.logger.warn(parallelWarning)
        }
    }
}
