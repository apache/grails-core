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
package org.apache.grails.gradle.testselection.index

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic

/**
 * The test index: which test classes exist, which Gradle test tasks run each one, and which classes each test class
 * executes, inverted so a changed class looks up the tests that exercise it.
 *
 * <p>Built by {@link TestIndexBuilder} from the per-test execution data a full run records under JaCoCo, kept from that
 * run, and read by the test selector of a later build.</p>
 *
 * <p><b>Stable format.</b> The JSON {@link #toJson()} writes and {@link #fromJson(String)} / {@link #load(File)} read
 * is a public contract, for tools that report on an index (the number of tests is the size of {@code tests}, the
 * number of classes the size of {@code classes}) and for steps that review a selection against it. Its keys are
 * {@code version} (currently {@value #VERSION}; another version is refused), {@code commit}, {@code built},
 * {@code tests} (test class to the task paths that ran it), {@code classes} (class to the tests that executed it),
 * {@code startupTests} (the test classes that were the first of a test JVM), {@code sources} (source file to the
 * classes compiled from it) and {@code unrecordable} (source file to the classes of it whose use coverage cannot
 * record); an index written before one of the last three keys existed has none of it. A version change marks an
 * incompatible change; keys may be added.</p>
 */
@CompileStatic
class TestIndex implements Serializable {

    private static final long serialVersionUID = 1L

    static final int VERSION = 1

    /** The commit the index was built from. */
    String commit
    /** When it was built, ISO-8601. */
    String built
    /**
     * Test class FQCN to the Gradle task paths that run it, e.g. {@code :app:integrationTest}. The same name can live in
     * two source sets of a project (a unit and an integration {@code BookSpec}), so a test keeps every task it ran in.
     */
    Map<String, Set<String>> tests = new TreeMap<>()
    /**
     * Class FQCN (outer class, inner and closure classes folded in) to the tests that execute it: production classes and
     * the test support classes the tests share (helpers, abstract bases), never a runnable test itself.
     */
    Map<String, Set<String>> classes = new TreeMap<>()
    /**
     * The test classes that were the first test class of a test JVM. The recorder credits everything a JVM runs before
     * its first test class, and that class's own run, to that class: the start of the test framework and of anything
     * the tests share for the JVM's lifetime, such as an application context. A class only these tests execute is code
     * that runs while a JVM starts, which every later test of the JVM depends on without executing it.
     */
    Set<String> startupTests = new TreeSet<>()
    /**
     * Source file, relative to its source directory ({@code com/example/Tax.groovy}), to the classes of the index
     * compiled from it, tests included: the package directory of each class and the source file its class file names,
     * which is how JaCoCo's reports find the source of a class. A file can declare classes of other names than its own,
     * and more than one. A class whose class file the indexing run did not find is in none.
     */
    Map<String, Set<String>> sources = new TreeMap<>()
    /**
     * Source file, relative to its source directory, to the classes compiled from it whose use coverage cannot record,
     * none of which a test executed in the indexed run: a class with no code (an annotation, an interface without
     * default or static methods and without an initializer) and a class that declares a constant, a static field that
     * is not private and has a constant value, which javac copies into the classes that use it. The build's own
     * classes on the classpath of the indexed test tasks are read for it.
     */
    Map<String, Set<String>> unrecordable = new TreeMap<>()

    /** The tests that execute the class, empty when the index has none. */
    Set<String> testsCovering(String className) {
        classes.get(className) ?: Collections.<String> emptySet()
    }

    /** The classes of the index compiled from the source file, relative to its source directory; empty when it has none. */
    Set<String> classesIn(String sourcePath) {
        sources.get(sourcePath) ?: Collections.<String> emptySet()
    }

    /** The classes of the source file whose use coverage cannot record; empty when it has none. */
    Set<String> unrecordableIn(String sourcePath) {
        unrecordable.get(sourcePath) ?: Collections.<String> emptySet()
    }

    /** Whether the indexed run ran a test class of this name. */
    boolean isTest(String name) {
        tests.containsKey(name)
    }

    /** Whether the test class was the first test class of a test JVM in the indexed run. */
    boolean isStartupTest(String test) {
        startupTests.contains(test)
    }

    /** The task paths that run the test, empty when the index does not know it. */
    Set<String> tasksOf(String test) {
        tests.get(test) ?: Collections.<String> emptySet()
    }

    /** The tests the index knows for the given task. */
    Set<String> testsOf(String taskPath) {
        Set<String> found = new TreeSet<>()
        tests.each { String test, Set<String> tasks ->
            if (tasks.contains(taskPath)) {
                found.add(test)
            }
        }
        found
    }

    /** All task paths that were indexed. */
    Set<String> tasks() {
        Set<String> all = new TreeSet<>()
        tests.values().each { Set<String> tasks -> all.addAll(tasks) }
        all
    }

    /**
     * One index of the shards of an indexing run, each built by its own {@code testIndex} from the test tasks it ran:
     * every test, class, startup test and source file of any shard. A class one shard lists as
     * {@link #unrecordable} is dropped when another shard's test executed its outer class, as {@code testIndex} drops
     * the classes its own tests executed. The shards must be of one commit; the index is as recent as the latest.
     *
     * @throws IllegalArgumentException when the shards are of different commits, or there is none
     */
    static TestIndex merge(Collection<TestIndex> shards) {
        if (shards.isEmpty()) {
            throw new IllegalArgumentException('no test index to merge')
        }
        Set<String> commits = new TreeSet<String>(shards.collect { TestIndex shard -> shard.commit ?: '' })
        if (commits.size() > 1) {
            throw new IllegalArgumentException("the test indexes to merge are of different commits: ${commits.join(', ')}")
        }
        TestIndex merged = new TestIndex(commit: shards.first().commit,
                built: shards.collect { TestIndex shard -> shard.built ?: '' }.max() ?: null)
        shards.each { TestIndex shard ->
            addAll(merged.tests, shard.tests)
            addAll(merged.classes, shard.classes)
            merged.startupTests.addAll(shard.startupTests)
            addAll(merged.sources, shard.sources)
            addAll(merged.unrecordable, shard.unrecordable)
        }
        Set<String> recorded = new HashSet<String>(merged.classes.keySet())
        recorded.addAll(merged.tests.keySet())
        merged.unrecordable.values().each { Set<String> declared ->
            declared.removeAll { String name -> recorded.contains(TestIndexBuilder.outerClassName(name)) }
        }
        merged.unrecordable.values().removeAll { Set<String> declared -> declared.isEmpty() }
        merged
    }

    private static void addAll(Map<String, Set<String>> into, Map<String, Set<String>> from) {
        from.each { String key, Set<String> values -> into.computeIfAbsent(key) { String k -> new TreeSet<String>() }.addAll(values) }
    }

    String toJson() {
        JsonOutput.prettyPrint(JsonOutput.toJson([
                version: VERSION,
                commit: commit,
                built: built,
                tests: tests.collectEntries { String test, Set<String> tasks -> [(test): tasks.sort()] },
                classes: classes.collectEntries { String name, Set<String> covering -> [(name): covering.sort()] },
                startupTests: startupTests.sort(),
                sources: sources.collectEntries { String file, Set<String> declared -> [(file): declared.sort()] },
                unrecordable: unrecordable.collectEntries { String file, Set<String> declared -> [(file): declared.sort()] },
        ]))
    }

    static TestIndex fromJson(String json) {
        read(json, 'test index')
    }

    static TestIndex load(File file) {
        read(file.getText('UTF-8'), file.toString())
    }

    private static TestIndex read(String json, String source) {
        Map<String, Object> map = (Map<String, Object>) new JsonSlurper().parseText(json)
        if ((map.version as Integer) != VERSION) {
            throw new IllegalArgumentException("${source} is test index version ${map.version}, expected ${VERSION}")
        }
        TestIndex index = new TestIndex(commit: map.commit as String, built: map.built as String)
        ((map.tests ?: [:]) as Map<String, List<String>>).each { String test, List<String> tasks ->
            index.tests.put(test, new TreeSet<String>(tasks))
        }
        ((map.classes ?: [:]) as Map<String, List<String>>).each { String name, List<String> covering ->
            index.classes.put(name, new TreeSet<String>(covering))
        }
        index.startupTests.addAll((map.startupTests ?: []) as List<String>)
        ((map.sources ?: [:]) as Map<String, List<String>>).each { String file, List<String> declared ->
            index.sources.put(file, new TreeSet<String>(declared))
        }
        ((map.unrecordable ?: [:]) as Map<String, List<String>>).each { String file, List<String> declared ->
            index.unrecordable.put(file, new TreeSet<String>(declared))
        }
        index
    }
}
