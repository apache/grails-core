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
 * What a directory of a {@link ProjectLayout} holds, and so what a change to a file under it can affect.
 */
@CompileStatic
enum DirKind {

    /** A main source directory: {@code src/main/groovy}, {@code grails-app/controllers} and the other artefact directories. */
    SOURCE,
    /** A main resource directory: {@code src/main/resources}, and in a Grails project also its views, i18n and conf. */
    RESOURCE,
    /** A Grails views directory, {@code grails-app/views}. */
    VIEWS,
    /** A directory the browser loads files from: {@code grails-app/assets}, {@code src/main/webapp}. */
    ASSETS,
    /** A Grails message bundle directory, {@code grails-app/i18n}. */
    I18N,
    /** Application configuration, bootstrap and schema: {@code grails-app/conf}, {@code grails-app/init}, {@code grails-app/migrations}. */
    CONFIG,
    /** A source directory of a test task. */
    TEST_SOURCE,
    /** A resource directory of a test task. */
    TEST_RESOURCE
}
