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
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.layout.DirKind

/**
 * A file whose change can affect any test runs everything: build logic and the other full-run patterns (see
 * {@link SelectionSettings#isFullRunPath}), a project's configuration directories, its main resources (but the views,
 * message bundles and assets among them, which a framework's rules map), and the resources of its test tasks.
 */
@CompileStatic
@PackageScope
class FullRunPathRule implements SelectionRule {

    private static final long serialVersionUID = 1L

    /** The reason of the full run, followed by the files. */
    static final String REASON = 'build, configuration or resources changed'

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        if (!context.settings.isFullRunPath(change.path) && !inFullRunDir(context.layout, change.path)) {
            return false
        }
        context.runEverything(change.path, REASON)
        true
    }

    private static boolean inFullRunDir(BuildLayout layout, String path) {
        if (layout.find(path, DirKind.CONFIG) || layout.find(path, DirKind.TEST_RESOURCE)) {
            return true
        }
        layout.find(path, DirKind.RESOURCE) &&
                !layout.find(path, DirKind.VIEWS) && !layout.find(path, DirKind.I18N) && !layout.find(path, DirKind.ASSETS)
    }
}
