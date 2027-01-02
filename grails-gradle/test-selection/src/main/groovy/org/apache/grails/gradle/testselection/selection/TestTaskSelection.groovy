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
package org.apache.grails.gradle.testselection.selection

import java.util.function.Predicate

import groovy.transform.CompileStatic
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString

/**
 * What a {@link TestSelection} does to one test task: narrow it to its selected test classes, skip it because none is
 * selected, leave it whole, or, in shadow mode, run it whole and record what the selection would have run.
 *
 * <p>{@link #describe()} and {@link #describeDropped()} are the lines a build logs for the task, in a stable form that a
 * CI log parser may rely on:</p>
 * <ul>
 *   <li>{@code Test selection: :app:test narrowed to 3 selected test classes}</li>
 *   <li>{@code Test selection: :app:test has no selected test classes, skipping}</li>
 *   <li>{@code Test selection: :app:test runs every test class (<reason>)}, where the reason of a task outside the
 *   selection is {@code the task is outside the selection, which was made for the group of :tools}</li>
 *   <li>{@code Test selection: :app:test runs every test class in shadow mode; the selection would run 3}, or
 *   {@code ... the selection would skip it}, or {@code ... the selection would run every test class too (<reason>)}</li>
 *   <li>{@code Test selection: :app:test drops 2 selected test classes with no source on this branch: a.BSpec, a.CSpec}</li>
 * </ul>
 */
@CompileStatic
@EqualsAndHashCode
@ToString(includeNames = true, includePackage = false)
class TestTaskSelection implements Serializable {

    private static final long serialVersionUID = 1L

    private static final String PREFIX = 'Test selection: '

    /** What happens to the task. */
    enum Outcome {
        /** The task runs only {@link #tests}. */
        NARROWED,
        /** No test class of the task is selected; the task is skipped. */
        SKIPPED,
        /** The task runs every test class. */
        FULL,
        /** Shadow mode: the task runs every test class, and records the ones outside the selection. */
        SHADOW
    }

    /** The task's path, {@code :app:integrationTest}. */
    String taskPath
    Outcome outcome
    /** Whether the selection narrows the task (in shadow mode: would narrow it); false when it runs every test class. */
    boolean narrowed
    /** Why the task runs every test class when it is not narrowed; otherwise the selection's reason. */
    String reason
    /** The test classes the task runs, or in shadow mode would run, when narrowed. */
    List<String> tests = []
    /** Selected test classes left out because their source is not on this branch. */
    List<String> dropped = []

    /**
     * Decides what the selection does to the task. A task the selection does not {@link TestSelection#covers cover}
     * (a task of another group's project) runs every test class: the selection says nothing about its tests, so
     * skipping it for having none selected would lose them.
     *
     * @param selection the selection being applied
     * @param taskPath the task's path
     * @param hasSource whether a selected test class still has a source file; null when the task's source directories
     *        are unknown, which keeps every selected test
     * @param ownFilter whether the task already narrows itself with test name patterns, which a selection can only widen
     * @param shadow whether the selection is only recorded, not applied
     */
    static TestTaskSelection decide(TestSelection selection, String taskPath, Predicate<String> hasSource, boolean ownFilter, boolean shadow) {
        TestTaskSelection decision = new TestTaskSelection(taskPath: taskPath, reason: selection.reason)
        if (!selection.covers(taskPath)) {
            String group = selection.describeGroup()
            decision.reason = "the task is outside the selection${group ? ", which was made for ${group}" : ''}".toString()
        } else if (!selection.narrows(taskPath)) {
            decision.reason = selection.selective ? 'unit tests are not narrowed by this selection' : selection.reason
        } else if (ownFilter) {
            decision.reason = 'the task filters its tests by name itself, which a selection cannot narrow'
        } else {
            decision.narrowed = true
            List<String> selected = selection.testsFor(taskPath)
            decision.dropped = hasSource == null ? [] : selected.findAll { String test -> !hasSource.test(test) }
            decision.tests = selected - decision.dropped
        }
        if (shadow) {
            decision.outcome = Outcome.SHADOW
        } else if (!decision.narrowed) {
            decision.outcome = Outcome.FULL
        } else {
            decision.outcome = decision.tests ? Outcome.NARROWED : Outcome.SKIPPED
        }
        decision
    }

    /** Whether the task runs; false only when it is skipped. */
    boolean runs() {
        outcome != Outcome.SKIPPED
    }

    /** The line logged for the task. */
    String describe() {
        switch (outcome) {
            case Outcome.NARROWED:
                return "${PREFIX}${taskPath} narrowed to ${tests.size()} selected test classes".toString()
            case Outcome.SKIPPED:
                return "${PREFIX}${taskPath} has no selected test classes, skipping".toString()
            case Outcome.FULL:
                return "${PREFIX}${taskPath} runs every test class (${reason})".toString()
            default:
                String would = !narrowed ? "would run every test class too (${reason})" :
                        tests ? "would run ${tests.size()}" : 'would skip it'
                return "${PREFIX}${taskPath} runs every test class in shadow mode; the selection ${would}".toString()
        }
    }

    /** The line logged for the selected test classes left out for lack of a source file; null when there are none. */
    String describeDropped() {
        dropped ? "${PREFIX}${taskPath} drops ${dropped.size()} selected test classes with no source on this branch: ${dropped.join(', ')}".toString() : null
    }

    /** A copy that shares no state with this one. */
    TestTaskSelection copy() {
        new TestTaskSelection(taskPath: taskPath, outcome: outcome, narrowed: narrowed, reason: reason,
                tests: new ArrayList<String>(tests), dropped: new ArrayList<String>(dropped))
    }
}
