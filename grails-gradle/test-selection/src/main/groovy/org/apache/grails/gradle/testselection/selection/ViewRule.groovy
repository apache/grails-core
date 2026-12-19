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
 * A view under {@code views/<controller>/} (a GSP, JSON or markup view) runs the tests that execute
 * {@code <Controller>Controller}, and the tests named after it. Layouts, shared templates, other files under the views
 * directory, and the views of a controller the index does not know run the browser tests of the project.
 */
@CompileStatic
@PackageScope
class ViewRule implements SelectionRule {

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.VIEWS)
        if (!match) {
            return false
        }
        String origin = SelectionContext.origin(change)
        String controller = match.viewController()
        if (controller) {
            String controllerName = controller + 'Controller'
            Set<String> controllerClasses = context.index.classes.keySet().findAll { String c ->
                SelectionSettings.simpleName(c).equalsIgnoreCase(controllerName)
            } as Set<String>
            controllerClasses.each { String c ->
                String simple = SelectionSettings.simpleName(c)
                context.index.testsCovering(c).each { String test -> context.select(test, "view of ${simple}${origin}".toString()) }
                context.testsNamedAfter(c).each { String test -> context.select(test, "named after ${simple}".toString()) }
            }
            if (controllerClasses) {
                return true
            }
        }
        context.selectBrowserTests(match.project, change.path, "shared view ${change.path}${origin}".toString())
        true
    }
}
