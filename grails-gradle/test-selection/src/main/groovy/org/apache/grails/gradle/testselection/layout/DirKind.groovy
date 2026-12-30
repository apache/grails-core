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
package org.apache.grails.gradle.testselection.layout

import groovy.transform.CompileStatic

/**
 * What a directory of a {@link ProjectLayout} holds, and so what a change to a file under it can affect. The source and
 * resource directories come from the project's source sets and test tasks; the other kinds are filled by the layout
 * contributions of the frameworks a project uses, and mapped by those frameworks' rules.
 */
@CompileStatic
enum DirKind {

    /** A main source directory, such as {@code src/main/groovy}. */
    SOURCE,
    /** A main resource directory, such as {@code src/main/resources}. */
    RESOURCE,
    /** A directory of server-side views, the templates the application renders. */
    VIEWS,
    /** A directory the browser loads files from: scripts, style sheets, images. */
    ASSETS,
    /** A directory of message bundles, the texts the application shows. */
    I18N,
    /** Application configuration, bootstrap code and database schema, which every test depends on: a change runs everything. */
    CONFIG,
    /** A source directory of a test task. */
    TEST_SOURCE,
    /** A resource directory of a test task. */
    TEST_RESOURCE
}
