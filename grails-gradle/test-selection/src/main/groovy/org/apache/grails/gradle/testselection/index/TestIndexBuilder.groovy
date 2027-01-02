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

import java.time.Instant
import java.time.temporal.ChronoUnit

import groovy.transform.CompileStatic
import org.jacoco.core.data.ExecutionData
import org.jacoco.core.data.ExecutionDataReader
import org.jacoco.core.data.IExecutionDataVisitor
import org.jacoco.core.data.ISessionInfoVisitor
import org.jacoco.core.data.SessionInfo

/**
 * Turns the per-test execution data files a test run records under JaCoCo into a {@link TestIndex}.
 *
 * <p>Input layout, one directory per test task: {@code <test class FQCN>.exec}, an empty
 * {@code <test class FQCN>.startup} marker for each test class that was the first of a test JVM, which becomes
 * {@link TestIndex#startupTests}, and {@value #CLASSPATH_FILE}, the task's classpath, one file per line. A class
 * counts as executed by a test when any of its probes was hit. Inner classes and Groovy closure classes
 * ({@code Foo$_closure3}, {@code Foo$Bar}) fold into their outer class, test classes included, because the index is
 * class level and a change to a source file changes all of them together.</p>
 *
 * <p>Each executed class is also filed under its source file in {@link TestIndex#sources}, as the class file found on
 * the task's classpath names it (see {@link ClassSources}): a file can declare classes of other names, and more than
 * one, so a changed file is matched to its classes through it rather than through its name. Without the classpath
 * file, or for a class whose class file is not on it, the class is filed under no source.</p>
 *
 * <p>Every class file the build itself produced (a classpath entry below the build's root directory, a directory or a
 * jar) is read too, once, for the classes whose use coverage cannot record ({@link TestIndex#unrecordable}, see
 * {@link UnrecordableClasses}); without a root directory none is.</p>
 */
@CompileStatic
class TestIndexBuilder {

    /** The classpath of the test task, one file per line, which the plugin writes before the task runs. */
    static final String CLASSPATH_FILE = 'classpath.txt'

    private static final String EXEC_SUFFIX = '.exec'
    private static final String STARTUP_SUFFIX = '.startup'

    /**
     * @param taskDirs task path (e.g. {@code :app:integrationTest}) to the directory holding that task's exec files
     * @param commit the commit the tests ran on
     */
    static TestIndex build(Map<String, File> taskDirs, String commit) {
        build(taskDirs, commit, Instant.now())
    }

    /**
     * @param taskDirs task path (e.g. {@code :app:integrationTest}) to the directory holding that task's exec files
     * @param commit the commit the tests ran on
     * @param built when the index is built, recorded to the second
     */
    static TestIndex build(Map<String, File> taskDirs, String commit, Instant built) {
        build(taskDirs, commit, built, null)
    }

    /**
     * @param taskDirs task path (e.g. {@code :app:integrationTest}) to the directory holding that task's exec files
     * @param commit the commit the tests ran on
     * @param built when the index is built, recorded to the second
     * @param buildRoot the build's root directory: the classpath entries below it are the build's own classes, which
     * are read for {@link TestIndex#unrecordable}; null for none
     */
    static TestIndex build(Map<String, File> taskDirs, String commit, Instant built, File buildRoot) {
        TestIndex index = new TestIndex(commit: commit, built: built.truncatedTo(ChronoUnit.SECONDS).toString())
        ClassSources classSources = new ClassSources()
        UnrecordableClasses unrecordable = new UnrecordableClasses()
        Set<File> scanned = new HashSet<>()
        String root = buildRoot == null ? null : buildRoot.canonicalPath + File.separator
        try {
            taskDirs.each { String taskPath, File dir ->
                List<File> classpath = classpathOf(dir)
                classpath.findAll { File entry -> root != null && scanned.add(entry) && entry.canonicalPath.startsWith(root) }.each { File entry ->
                    classSources.eachClassFile(entry) { String vmName, byte[] bytes -> unrecordable.add(vmName, bytes) }
                }
                // the source of each class this task executed, the empty string for none
                Map<String, String> taskSources = [:]
                File[] files = dir.listFiles({ File f -> f.file && f.name.endsWith(EXEC_SUFFIX) } as FileFilter)
                (files ?: new File[0]).sort { File f -> f.name }.each { File file ->
                    String test = outerClassName(file.name.substring(0, file.name.length() - EXEC_SUFFIX.length()))
                    // the same test name can run in two tasks of a project (unit and integration BookSpec): keep both
                    index.tests.computeIfAbsent(test) { new TreeSet<String>() }.add(taskPath)
                    executedClasses(file).each { String className ->
                        index.classes.computeIfAbsent(className) { new TreeSet<String>() }.add(test)
                        String source = taskSources.computeIfAbsent(className) { String name -> classSources.sourceOf(name, classpath) ?: '' }
                        if (source) {
                            index.sources.computeIfAbsent(source) { new TreeSet<String>() }.add(className)
                        }
                    }
                }
                File[] markers = dir.listFiles({ File f -> f.file && f.name.endsWith(STARTUP_SUFFIX) } as FileFilter)
                (markers ?: new File[0]).each { File marker ->
                    index.startupTests.add(outerClassName(marker.name.substring(0, marker.name.length() - STARTUP_SUFFIX.length())))
                }
            }
        } finally {
            classSources.close()
        }
        // a class a test executed was recorded, whatever it declares
        Set<String> recorded = new HashSet<String>(index.classes.keySet())
        recorded.addAll(index.tests.keySet())
        index.unrecordable.putAll(unrecordable.bySource(recorded))
        // a marker without execution data names a test the index does not know
        index.startupTests.retainAll(index.tests.keySet())
        // the agent instruments the test classes too. A runnable test is not covered by itself, but the test support
        // classes stay: a change to a helper or an abstract base selects the tests that ran it
        index.classes.keySet().removeAll { String name -> index.tests.containsKey(name) }
        index
    }

    /** The classpath the task wrote to its directory before it ran; empty when there is none. */
    private static List<File> classpathOf(File dir) {
        File listing = new File(dir, CLASSPATH_FILE)
        listing.file ? listing.readLines('UTF-8').findAll { String line -> line.trim() }.collect { String line -> new File(line.trim()) } : []
    }

    /** The outer classes of every class the execution data file records a probe hit for. */
    static Set<String> executedClasses(File execFile) {
        Set<String> names = new TreeSet<>()
        execFile.withInputStream { InputStream input ->
            ExecutionDataReader reader = new ExecutionDataReader(input)
            reader.setSessionInfoVisitor({ SessionInfo info -> } as ISessionInfoVisitor)
            reader.setExecutionDataVisitor({ ExecutionData data ->
                if (data.hasHits()) {
                    names.add(outerClassName(data.name))
                }
            } as IExecutionDataVisitor)
            reader.read()
        }
        names
    }

    /** {@code com/example/Foo$_closure1} to {@code com.example.Foo}. */
    static String outerClassName(String vmName) {
        String name = vmName.replace('/', '.')
        int inner = name.indexOf('$')
        inner > 0 ? name.substring(0, inner) : name
    }
}
