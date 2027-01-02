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
 * A changed test source declares one or more classes (see {@link SelectionContext#classesOf}), each of them one of: a
 * test the index ran, which runs in the tasks its source directory belongs to (the same name can exist as a unit and an
 * integration test); test support the index saw tests execute (a helper, an abstract base), which runs those tests; or
 * a class the index never saw. When the index knows none of them, an added file or one named like a test runs by name,
 * because it is most likely a test newer than the index, and anything else is unmapped: selecting a helper by name
 * would match no test and let the task pass without running anything. A deleted test source selects nothing.
 */
@CompileStatic
@PackageScope
class TestSourceRule implements SelectionRule {

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.TEST_SOURCE)
        String name = match?.className(context.settings.sourceExtensions)
        if (!name) {
            return false
        }
        if (change.deleted) {
            return true
        }
        boolean known = false
        context.classesOf(match).each { String declared ->
            if (context.index.isTest(declared)) {
                match.taskPaths.each { String taskPath -> context.select(declared, taskPath, 'changed on the branch') }
                known = true
                return
            }
            Set<String> users = context.index.testsCovering(declared)
            if (users) {
                users.each { String test -> context.select(test, "uses ${SelectionSettings.simpleName(declared)}".toString()) }
                known = true
            }
        }
        if (known) {
            return true
        }
        if (change.added || context.settings.looksRunnable(name)) {
            String why = change.added ? 'added on the branch' : 'changed on the branch, not in the index'
            match.taskPaths.each { String taskPath -> context.select(name, taskPath, why) }
            return true
        }
        context.unmapped(change.path)
        true
    }
}
