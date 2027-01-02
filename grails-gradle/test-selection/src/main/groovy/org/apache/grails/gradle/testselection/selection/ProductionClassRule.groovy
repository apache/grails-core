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

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.DirMatch

/**
 * A production source file (any main source) runs every test the index says executes a class compiled from it, and
 * every test named after one of them: the classes its class files name it as their source, whatever their names, and
 * the class its path names (see {@link SelectionContext#classesOf}). A deleted file runs the tests that executed its
 * classes. A modified file none of whose classes the index has a test for runs everything when one of its classes is
 * one whose use coverage cannot record ({@link org.apache.grails.gradle.testselection.index.TestIndex#unrecordable}: a
 * class with no code, or one that declares constants): no recorded test can show what depends on it. Any other such
 * file has code that no test ran, which a full run does not run either: it counts towards
 * {@link SelectionSettings#unindexedLimit}, and the class its path names is listed in
 * {@link TestSelection#unindexedClasses}. An added file is remembered, so that a change that adds classes and selects
 * nothing at all runs everything.
 *
 * <p>A class only startup tests execute (every test that executed it was the first test class of a test JVM, see
 * {@link org.apache.grails.gradle.testselection.index.TestIndex#startupTests}) is code that runs while a test JVM
 * starts, which every later test of that JVM depends on without executing it: it selects every indexed test of the
 * tasks those tests ran in.</p>
 *
 * <p>The tests named after a class ({@link SelectionSettings#NAMED_TESTS}), the startup classes
 * ({@link SelectionSettings#STARTUP_CLASSES}) and the files coverage cannot record
 * ({@link SelectionSettings#UNRECORDABLE_CLASSES}) are defaults a build can turn off: then a class selects only the
 * tests that executed it, a startup class only the startup tests that executed it, and such a file counts towards
 * {@link SelectionSettings#unindexedLimit} like any other file no test reaches.</p>
 */
@CompileStatic
@PackageScope
class ProductionClassRule implements SelectionRule {

    private static final long serialVersionUID = 1L

    /** The reason a modified file whose classes coverage cannot record makes everything run. */
    static final String UNRECORDABLE = 'coverage cannot record what depends on these files: their classes have no code, ' +
            'or declare constants that compilers copy into the classes that use them'

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.SOURCE)
        String className = match?.className(context.settings.sourceExtensions)
        if (!className) {
            return false
        }
        String origin = SelectionContext.origin(change)
        boolean reached = false
        context.classesOf(match).each { String declared ->
            Set<String> covering = context.index.testsCovering(declared)
            reached = reached || !covering.isEmpty()
            if (covering && context.settings.isOn(SelectionSettings.STARTUP_CLASSES) &&
                    covering.every { String test -> context.index.isStartupTest(test) }) {
                Set<String> tasks = new TreeSet<String>(covering.collectMany { String test -> context.index.tasksOf(test) })
                tasks.each { String taskPath ->
                    context.index.testsOf(taskPath).each { String test ->
                        context.select(test, taskPath, "only startup executes ${declared}${origin}".toString())
                    }
                }
            } else {
                covering.each { String test -> context.select(test, "executes ${declared}${origin}".toString()) }
            }
            String simple = SelectionSettings.simpleName(declared)
            context.testsNamedAfter(declared).each { String test -> context.select(test, "named after ${simple}".toString()) }
        }
        if (!reached && !change.added && !change.deleted) {
            if (context.settings.isOn(SelectionSettings.UNRECORDABLE_CLASSES) && context.index.unrecordableIn(match.relativePath)) {
                context.runEverything(change.path, UNRECORDABLE)
            } else {
                context.unindexed.add(className)
            }
        }
        if (change.added) {
            context.addedClasses.add(className)
        }
        true
    }
}
