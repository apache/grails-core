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

/**
 * Anything no earlier rule took, including a file outside every project, is unmapped. An unmapped file runs
 * everything, unless {@link SelectionSettings#unmappedFiles} leaves it for a later step to review.
 */
@CompileStatic
@PackageScope
class UnmappedRule implements SelectionRule {

    @Override
    boolean apply(ChangedFile change, SelectionContext context) {
        context.unmapped(change.path)
        true
    }
}
