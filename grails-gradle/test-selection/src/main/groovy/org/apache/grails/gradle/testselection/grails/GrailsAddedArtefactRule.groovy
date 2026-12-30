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
 * A class added under a {@code grails-app} source directory runs everything. It is an artefact (a controller, a
 * service, an interceptor, a tag library, a domain class...), which Grails picks up by convention: it can take effect
 * without any other file of the change referencing it, so no test the index knows needs to have executed anything that
 * changed. A class renamed or moved there counts as added. A modified or deleted artefact is left to the
 * production-class rule.
 */
@CompileStatic
class GrailsAddedArtefactRule implements SelectionRule {

    private static final long serialVersionUID = 1L

    /** The reason of the full run, followed by the files. */
    static final String REASON = 'a class added under grails-app takes effect by convention, without any other file changing'

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        if (!change.added) {
            return false
        }
        DirMatch match = context.layout.find(change.path, DirKind.SOURCE)
        if (match == null || match.className(context.settings.sourceExtensions) == null || !inGrailsApp(match.dir)) {
            return false
        }
        context.runEverything(change.path, REASON)
        true
    }

    private static boolean inGrailsApp(String dir) {
        "/${dir}/".contains('/grails-app/')
    }
}
