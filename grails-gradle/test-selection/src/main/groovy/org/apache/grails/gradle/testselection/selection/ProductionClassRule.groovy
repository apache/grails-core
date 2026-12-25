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
 * A production class (a Grails artefact or any other main source) runs every test the index says executes it, and
 * every test named after it. A deleted class runs the tests that executed it. A modified class the index has no test
 * for counts towards {@link SelectionSettings#unindexedLimit}.
 */
@CompileStatic
@PackageScope
class ProductionClassRule implements SelectionRule {

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        DirMatch match = context.layout.find(change.path, DirKind.SOURCE)
        String className = match?.className(context.settings.sourceExtensions)
        if (!className) {
            return false
        }
        String simple = SelectionSettings.simpleName(className)
        Set<String> covering = context.index.testsCovering(className)
        covering.each { String test -> context.select(test, "executes ${className}${SelectionContext.origin(change)}".toString()) }
        context.testsNamedAfter(className).each { String test -> context.select(test, "named after ${simple}".toString()) }
        if (covering.isEmpty() && !change.added && !change.deleted) {
            context.unindexed.add(className)
        }
        true
    }
}
