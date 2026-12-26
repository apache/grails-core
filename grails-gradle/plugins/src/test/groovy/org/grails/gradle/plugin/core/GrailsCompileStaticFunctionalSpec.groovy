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
package org.grails.gradle.plugin.core

/**
 * Covers where the {@code grails { compileStatic { } }} opt-ins for artefacts are published in a build.
 *
 * @since 9.0
 */
class GrailsCompileStaticFunctionalSpec extends GradleSpecification {

    void 'the opt-ins reach the compiler of the build and the JVM running the application, with #arguments'() {
        given:
        setupTestResourceProject('compile-static-artefacts')

        when:
        String output = executeTask('inspectCompileStatic', arguments).output

        then: 'the application compiles a changed class again as the build would'
        String published = types.collect { "-Dgrails.compile.artefacts.${it}.static=true" }
        output.contains("COMPILER=${published}")
        output.contains("RUNNING_APPLICATION=${published}")

        where:
        arguments                                        | types
        []                                               | []
        ['-PfixtureInterceptors=true']                   | ['interceptors']
        ['-PfixtureAll=true']                            | ['controllers', 'interceptors', 'services', 'taglibs']
        ['-PfixtureAll=true', '-PfixtureInterceptors=false'] | ['controllers', 'services', 'taglibs']
    }
}
