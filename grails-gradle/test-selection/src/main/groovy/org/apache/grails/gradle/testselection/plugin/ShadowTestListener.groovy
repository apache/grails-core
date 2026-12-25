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
import org.apache.grails.gradle.testselection.shadow.ShadowTaskResult
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult

/**
 * Records, in shadow mode, which test classes a test task ran and which failed, and writes them with what the selection
 * would have run as a {@link ShadowTaskResult} when the task's tests finish, failing or not.
 */
@CompileStatic
class ShadowTestListener implements TestListener {

    private final String taskPath
    private final boolean narrowed
    private final List<String> selected
    private final File output
    private final Set<String> executed = new TreeSet<>()
    private final Set<String> failed = new TreeSet<>()

    ShadowTestListener(String taskPath, boolean narrowed, List<String> selected, File output) {
        this.taskPath = taskPath
        this.narrowed = narrowed
        this.selected = new ArrayList<String>(selected)
        this.output = output
    }

    @Override
    void beforeSuite(TestDescriptor suite) {
        if (suite.parent == null) {
            synchronized (this) {
                executed.clear()
                failed.clear()
            }
        }
    }

    @Override
    void afterSuite(TestDescriptor suite, TestResult result) {
        if (suite.parent == null) {
            write()
        } else if (suite.className && result.resultType == TestResult.ResultType.FAILURE) {
            // a class that fails as a whole, in a setup method or a static initializer
            record(suite.className, true)
        }
    }

    @Override
    void beforeTest(TestDescriptor test) {
    }

    @Override
    void afterTest(TestDescriptor test, TestResult result) {
        if (test.className && result.resultType != TestResult.ResultType.SKIPPED) {
            record(test.className, result.resultType == TestResult.ResultType.FAILURE)
        }
    }

    private synchronized void record(String className, boolean failure) {
        String test = ShadowTaskResult.outermost(className)
        executed.add(test)
        if (failure) {
            failed.add(test)
        }
    }

    private synchronized void write() {
        ShadowTaskResult result = new ShadowTaskResult(taskPath: taskPath, narrowed: narrowed, selected: new TreeSet<String>(selected),
                executed: new TreeSet<String>(executed), failed: new TreeSet<String>(failed))
        output.parentFile.mkdirs()
        output.setText(result.toJson(), 'UTF-8')
    }
}
