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

    void 'the compiler gets the opt-ins and the project records them, but the JVM running the application gets none, with #arguments'() {
        given:
        setupTestResourceProject('compile-static-artefacts')

        when:
        String output = executeTask('inspectCompileStatic', arguments).output

        then:
        output.contains("COMPILER=${types.collect { "-Dgrails.compile.artefacts.${it}.static=true" }}")

        and: 'that JVM compiles changed classes of exploded plugins too, so it reads what each project recorded'
        output.contains('RUNNING_APPLICATION=[]')
        output.contains("RECORDED=${types}")

        and: 'a plugin records its own, whatever the application has'
        output.contains("PLUGIN_RECORDED=[services]")
        output.contains('OWNERS=[true, true]')

        where:
        arguments                                        | types
        []                                               | []
        ['-PfixtureInterceptors=true']                   | ['interceptors']
        ['-PfixtureAll=true']                            | ['controllers', 'interceptors', 'services', 'taglibs']
        ['-PfixtureAll=true', '-PfixtureInterceptors=false'] | ['controllers', 'services', 'taglibs']
    }
}
