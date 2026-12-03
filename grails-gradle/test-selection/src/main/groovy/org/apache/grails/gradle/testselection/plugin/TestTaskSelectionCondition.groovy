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
import org.apache.grails.gradle.testselection.selection.TestTaskSelection
import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.specs.Spec

/**
 * The {@code onlyIf} condition a selection gives a test task. Evaluated when the task is about to run, also when it
 * is up to date and when the configuration cache is reused, it logs what the selection does to the task, runs the
 * {@code onTestTask} hooks, and skips the task when no test class of it is selected.
 */
@CompileStatic
class TestTaskSelectionCondition implements Spec<Task> {

    /** The reason Gradle reports when the task is skipped. */
    static final String REASON = 'the test selection selects test classes of the task'

    private final TestTaskSelection decision
    private final List<Action<? super TestTaskSelection>> hooks

    TestTaskSelectionCondition(TestTaskSelection decision, List<Action<? super TestTaskSelection>> hooks) {
        this.decision = decision
        this.hooks = hooks
    }

    @Override
    boolean isSatisfiedBy(Task task) {
        String dropped = decision.describeDropped()
        if (dropped) {
            task.logger.lifecycle(dropped)
        }
        task.logger.lifecycle(decision.describe())
        Hooks.run(hooks, { decision.copy() }, task.logger, 'onTestTask')
        decision.runs()
    }
}
