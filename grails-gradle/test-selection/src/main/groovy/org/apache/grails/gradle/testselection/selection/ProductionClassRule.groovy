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
 * A production class (any main source) runs every test the index says executes it, and every test named after it. A
 * deleted class runs the tests that executed it. A modified class the index has no test for counts towards
 * {@link SelectionSettings#unindexedLimit} and is listed in {@link TestSelection#unindexedClasses}; an added class is
 * remembered, so that a change that adds classes and selects nothing at all runs everything.
 *
 * <p>A class only startup tests execute (every test that executed it was the first test class of a test JVM, see
 * {@link org.apache.grails.gradle.testselection.index.TestIndex#startupTests}) is code that runs while a test JVM
 * starts, which every later test of that JVM depends on without executing it: it selects every indexed test of the
 * tasks those tests ran in.</p>
 */
@CompileStatic
@PackageScope
class ProductionClassRule implements SelectionRule {

    private static final long serialVersionUID = 1L

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.SOURCE)
        String className = match?.className(context.settings.sourceExtensions)
        if (!className) {
            return false
        }
        String simple = SelectionSettings.simpleName(className)
        String origin = SelectionContext.origin(change)
        Set<String> covering = context.index.testsCovering(className)
        if (covering && covering.every { String test -> context.index.isStartupTest(test) }) {
            Set<String> tasks = new TreeSet<String>(covering.collectMany { String test -> context.index.tasksOf(test) })
            tasks.each { String taskPath ->
                context.index.testsOf(taskPath).each { String test ->
                    context.select(test, taskPath, "only startup executes ${className}${origin}".toString())
                }
            }
        } else {
            covering.each { String test -> context.select(test, "executes ${className}${origin}".toString()) }
        }
        context.testsNamedAfter(className).each { String test -> context.select(test, "named after ${simple}".toString()) }
        if (covering.isEmpty() && !change.added && !change.deleted) {
            context.unindexed.add(className)
        }
        if (change.added) {
            context.addedClasses.add(className)
        }
        true
    }
}
