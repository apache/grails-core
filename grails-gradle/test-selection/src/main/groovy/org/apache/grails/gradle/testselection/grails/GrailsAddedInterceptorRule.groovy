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
 * An interceptor added under a {@code grails-app} source directory (a class named {@code *Interceptor}) runs
 * everything. Grails applies an interceptor to the requests it matches by convention, so it changes what existing
 * controllers do without any other file of the change referencing it, and no test the index knows has executed it. An
 * interceptor renamed or moved there counts as added. Any other added artefact (a controller, a service, a tag
 * library, a domain class) only takes effect through code that uses it, and is left to the production-class rule, as
 * is a modified or deleted interceptor.
 */
@CompileStatic
class GrailsAddedInterceptorRule implements SelectionRule {

    private static final long serialVersionUID = 1L

    private static final String SUFFIX = 'Interceptor'

    /** The reason of the full run, followed by the files. */
    static final String REASON = 'an added interceptor matches requests by convention, without any other file changing'

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        if (!change.added) {
            return false
        }
        DirMatch match = context.layout.find(change.path, DirKind.SOURCE)
        String className = match?.className(context.settings.sourceExtensions)
        if (className == null || !className.endsWith(SUFFIX) || !inGrailsApp(match.dir)) {
            return false
        }
        context.runEverything(change.path, REASON)
        true
    }

    private static boolean inGrailsApp(String dir) {
        "/${dir}/".contains('/grails-app/')
    }
}
