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

/**
 * What {@link TestSelector} does with a changed file no rule can map to tests, set by
 * {@link SelectionSettings#unmappedFiles}.
 */
@CompileStatic
enum UnmappedFiles {

    /** An unmapped file runs everything: nothing could tell which tests it affects. The default. */
    FULL_RUN,

    /**
     * The selection stays selective and lists the file in {@link TestSelection#unmappedFiles}, for a step after the
     * selector to review: it can add tests with {@link TestSelection#select(String, String, String)}, or run everything
     * with {@link TestSelection#full(String)}. A build that sets this and has no such step under-tests every change
     * to an unmapped file.
     */
    REPORT
}
