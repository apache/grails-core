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
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString
import org.apache.grails.gradle.testselection.layout.BuildLayout

/**
 * What one test task ran in shadow mode, where every test class runs and the selection is only recorded: the test
 * classes it ran, the ones that failed, and the ones the selection would have run.
 *
 * <p>A test class outside the selection would not have run had the selection been applied; one that failed there is an
 * <em>escape</em>, a failure the selection would have hidden. Test classes are outermost classes: a nested class counts
 * as the class around it.</p>
 *
 * <p>Each test class that ran has its duration, in milliseconds: the time from its start to its end in the test JVM,
 * setup included, the nested classes in it too. It leaves out Gradle, compilation and the start of the JVM.</p>
 *
 * <p>Written as JSON by {@link #toJson()}, one file per task, and read back by {@link #fromJson(String)}; a result
 * written before durations were recorded has none.</p>
 */
@CompileStatic
@EqualsAndHashCode
@ToString(includeNames = true, includePackage = false)
class ShadowTaskResult implements Serializable {

    private static final long serialVersionUID = 1L

    /** The version of the JSON format. */
    static final int VERSION = 1

    String taskPath
    /** Whether the selection would have narrowed the task; when false it would have run every test class anyway. */
    boolean narrowed
    /** The test classes the selection would have run, when it narrows the task. */
    Set<String> selected = new TreeSet<>()
    /** The test classes that ran. */
    Set<String> executed = new TreeSet<>()
    /** The test classes with a failing test, or that failed as a whole. */
    Set<String> failed = new TreeSet<>()
    /** The duration of each test class that ran, in milliseconds. */
    Map<String, Long> durations = new TreeMap<>()

    /** The time the test classes took, in milliseconds; a class without a duration counts as none. */
    long millis(Collection<String> tests) {
        (long) tests.sum(0L) { String test -> durations.get(test) ?: 0L }
    }

    /** The test classes the selection would have run: those that ran but are not outside it. */
    Set<String> wouldRun() {
        Set<String> outside = outside()
        new TreeSet<String>(executed.findAll { String test -> !outside.contains(test) })
    }

    /** The test classes that ran but would not have run under the selection. */
    Set<String> outside() {
        narrowed ? new TreeSet<String>(executed.findAll { String test -> !selected.contains(test) }) : new TreeSet<String>()
    }

    /** The failed test classes the selection would not have run. */
    Set<String> escapes() {
        Set<String> outside = outside()
        new TreeSet<String>(failed.findAll { String test -> outside.contains(test) })
    }

    /** The failed test classes the selection would have run too. */
    Set<String> caught() {
        Set<String> outside = outside()
        new TreeSet<String>(failed.findAll { String test -> !outside.contains(test) })
    }

    /** {@code com/example/FooSpec$Nested} or {@code com.example.FooSpec$Nested} to {@code com.example.FooSpec}. */
    static String outermost(String className) {
        String name = className.replace('/', '.')
        int nested = name.indexOf('$')
        nested > 0 ? name.substring(0, nested) : name
    }

    Map<String, Object> toMap() {
        [
                version: VERSION,
                taskPath: taskPath,
                narrowed: narrowed,
                selected: selected.sort(),
                executed: executed.sort(),
                failed: failed.sort(),
                outside: outside().sort(),
                escapes: escapes().sort(),
                durations: new TreeMap<String, Long>(durations),
        ] as Map<String, Object>
    }

    String toJson() {
        JsonOutput.prettyPrint(JsonOutput.toJson(toMap()))
    }

    static ShadowTaskResult fromMap(Map<String, Object> map) {
        if (map.version != null && (map.version as Integer) != VERSION) {
            throw new IllegalArgumentException("Shadow result version ${map.version} is not supported, expected ${VERSION}")
        }
        new ShadowTaskResult(taskPath: map.taskPath as String,
                narrowed: map.narrowed as boolean,
                selected: new TreeSet<String>(BuildLayout.strings(map.selected)),
                executed: new TreeSet<String>(BuildLayout.strings(map.executed)),
                failed: new TreeSet<String>(BuildLayout.strings(map.failed)),
                durations: new TreeMap<String, Long>(((map.durations ?: [:]) as Map<String, Object>).collectEntries { String test, Object millis ->
                    [(test): (millis as Number).longValue()]
                } as Map<String, Long>))
    }

    static ShadowTaskResult fromJson(String json) {
        fromMap((Map<String, Object>) new JsonSlurper().parseText(json))
    }
}
