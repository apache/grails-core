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
package org.apache.grails.gradle.testselection.shadow

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic

/**
 * The shadow-mode results of every test task of a build: how many test classes ran, how many of them the selection
 * would have left out (the saving), and which of those failed (the escapes, failures the selection would have hidden).
 * A project measures both before it lets a selection narrow its builds.
 *
 * <p><b>Stable format.</b> The JSON {@link #toJson()} writes and {@link #fromJson(String)} reads has the keys
 * {@code version} (currently {@value #VERSION}), {@code executed}, {@code outside}, {@code escapes} (counts of test
 * classes), {@code failedInside}, {@code executedMillis}, {@code wouldRunMillis}, {@code outsideMillis},
 * {@code escapesMillis} (the time of those test classes, in milliseconds), and {@code tasks}, the
 * {@link ShadowTaskResult} of each task. Keys may be added.</p>
 */
@CompileStatic
class ShadowReport implements Serializable {

    private static final long serialVersionUID = 1L

    /** The version of the JSON format. */
    static final int VERSION = 1

    /** The result of each task, by task path. */
    Map<String, ShadowTaskResult> tasks = new TreeMap<>()

    void add(ShadowTaskResult result) {
        tasks.put(result.taskPath, result)
    }

    /** The number of test classes that ran, counted once per task. */
    int executedCount() {
        (int) tasks.values().sum(0) { ShadowTaskResult r -> r.executed.size() }
    }

    /** The number of test classes that ran but would not have run under the selection. */
    int outsideCount() {
        (int) tasks.values().sum(0) { ShadowTaskResult r -> r.outside().size() }
    }

    /** The number of failed test classes the selection would not have run. */
    int escapeCount() {
        (int) tasks.values().sum(0) { ShadowTaskResult r -> r.escapes().size() }
    }

    /** The number of failed test classes the selection would have run too. */
    int caughtCount() {
        (int) tasks.values().sum(0) { ShadowTaskResult r -> r.caught().size() }
    }

    /** The time of every test class that ran, in milliseconds. */
    long executedMillis() {
        (long) tasks.values().sum(0L) { ShadowTaskResult r -> r.millis(r.executed) }
    }

    /** The time of the test classes the selection would have run, in milliseconds. */
    long wouldRunMillis() {
        (long) tasks.values().sum(0L) { ShadowTaskResult r -> r.millis(r.wouldRun()) }
    }

    /** The time of the test classes the selection would have left out, in milliseconds. */
    long outsideMillis() {
        (long) tasks.values().sum(0L) { ShadowTaskResult r -> r.millis(r.outside()) }
    }

    /** The time of the escapes, in milliseconds. */
    long escapesMillis() {
        (long) tasks.values().sum(0L) { ShadowTaskResult r -> r.millis(r.escapes()) }
    }

    /** The share of the time of the test classes that ran that the selection would have left out, 0 when none was taken. */
    double timeSavings() {
        long executed = executedMillis()
        executed ? outsideMillis() / (double) executed : 0d
    }

    /** The share of the test classes that ran that the selection would have left out, 0 when nothing ran. */
    double savings() {
        int executed = executedCount()
        executed ? outsideCount() / (double) executed : 0d
    }

    /** Task path to the failed test classes the selection would not have run, for the tasks that have any. */
    Map<String, Set<String>> escapes() {
        Map<String, Set<String>> escapes = new TreeMap<>()
        tasks.each { String taskPath, ShadowTaskResult result ->
            Set<String> escaped = result.escapes()
            if (escaped) {
                escapes.put(taskPath, escaped)
            }
        }
        escapes
    }

    String toJson() {
        JsonOutput.prettyPrint(JsonOutput.toJson([
                version: VERSION,
                executed: executedCount(),
                outside: outsideCount(),
                escapes: escapeCount(),
                failedInside: caughtCount(),
                executedMillis: executedMillis(),
                wouldRunMillis: wouldRunMillis(),
                outsideMillis: outsideMillis(),
                escapesMillis: escapesMillis(),
                tasks: tasks.values().collect { ShadowTaskResult r -> r.toMap() },
        ]))
    }

    /** A Markdown summary for the build log and artifacts. */
    String toMarkdown() {
        StringBuilder md = new StringBuilder()
        md << '# Test selection shadow report\n\n'
        md << "- Test classes run: ${executedCount()} in ${tasks.size()} tasks, ${seconds(executedMillis())}\n"
        md << "- Outside the selection: ${outsideCount()} (${percent(savings())} would not have run), ${seconds(outsideMillis())} " +
                "(${percent(timeSavings())} of the time)\n"
        md << "- The selection would have run: ${executedCount() - outsideCount()}, ${seconds(wouldRunMillis())}\n"
        md << "- Escapes, failed outside the selection: ${escapeCount()}, ${seconds(escapesMillis())}\n"
        md << "- Failed inside the selection: ${caughtCount()}\n"
        md << '\nTimes are the test classes\' own, in the test JVMs: without Gradle, compilation or the start of a JVM, and added up ' +
                'over parallel forks.\n'
        Map<String, Set<String>> escapes = escapes()
        if (escapes) {
            md << '\n## Escapes\n\n'
            escapes.each { String taskPath, Set<String> tests ->
                tests.each { String test -> md << "- ${taskPath} ${test} (${seconds(tasks[taskPath].millis([test]))})\n" }
            }
        }
        if (tasks) {
            md << '\n## Tasks\n\n'
            md << '| Task | Narrowed | Ran | Would run | Outside | Escapes | Time | Would run, time |\n'
            md << '|---|---|---|---|---|---|---|---|\n'
            tasks.each { String taskPath, ShadowTaskResult r ->
                String wouldRun = r.narrowed ? String.valueOf(r.executed.size() - r.outside().size()) : 'all'
                md << "| ${taskPath} | ${r.narrowed ? 'yes' : 'no'} | ${r.executed.size()} | ${wouldRun} | ${r.outside().size()} | ${r.escapes().size()} | " +
                        "${seconds(r.millis(r.executed))} | ${seconds(r.millis(r.wouldRun()))} |\n"
            }
        }
        md.toString()
    }

    private static String seconds(long millis) {
        "${String.format(Locale.ROOT, '%.1f', millis / 1000d)} s".toString()
    }

    private static String percent(double share) {
        "${String.format(Locale.ROOT, '%.1f', share * 100)}%".toString()
    }

    static ShadowReport fromJson(String json) {
        Map<String, Object> map = (Map<String, Object>) new JsonSlurper().parseText(json)
        if (map.version != null && (map.version as Integer) != VERSION) {
            throw new IllegalArgumentException("Shadow report version ${map.version} is not supported, expected ${VERSION}")
        }
        ShadowReport report = new ShadowReport()
        ((map.tasks ?: []) as List<Map<String, Object>>).each { Map<String, Object> task -> report.add(ShadowTaskResult.fromMap(task)) }
        report
    }

    static ShadowReport load(File file) {
        fromJson(file.getText('UTF-8'))
    }
}
