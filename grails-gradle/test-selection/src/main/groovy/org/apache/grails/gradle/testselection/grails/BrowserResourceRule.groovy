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
package org.apache.grails.gradle.testselection.grails

import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.layout.DirKind
import org.apache.grails.gradle.testselection.layout.DirMatch
import org.apache.grails.gradle.testselection.selection.ChangedFile
import org.apache.grails.gradle.testselection.selection.SelectionContext
import org.apache.grails.gradle.testselection.selection.SelectionRule

/**
 * An asset or a message bundle, which coverage cannot attribute to a class, runs the browser tests of its project (or
 * every browser test, for a project without any).
 */
@CompileStatic
class BrowserResourceRule implements SelectionRule {

    private static final long serialVersionUID = 1L

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.ASSETS) ?: context.layout.find(change.path, DirKind.I18N)
        if (!match) {
            return false
        }
        context.selectBrowserTests(match.project, change.path, "browser-visible change ${change.path}".toString())
        true
    }
}
