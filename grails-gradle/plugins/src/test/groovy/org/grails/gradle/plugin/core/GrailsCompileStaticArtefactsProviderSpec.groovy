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

import grails.util.BuildSettings
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification

/**
 * Unit tests for {@link GrailsCompileStaticArtefactsProvider}, verifying that the nested
 * {@code grails { compileStatic { controllers / services / tagLibs / interceptors } }} opt-ins are translated
 * into the expected {@code -D} system properties for the Groovy compiler worker JVM.
 *
 * @since 8.0
 */
class GrailsCompileStaticArtefactsProviderSpec extends Specification {

    private static GrailsCompileStaticOptions options() {
        Project project = ProjectBuilder.builder().build()
        new GrailsExtension(project).compileStatic
    }

    void 'no arguments are emitted and no entries are configured when the opt-ins are unset (the default)'() {
        given:
        GrailsCompileStaticArtefactsProvider provider = new GrailsCompileStaticArtefactsProvider(options())

        expect:
        provider.asArguments().toList() == []
        provider.configuredOptIns.isEmpty()
    }

    void 'an artefact type explicitly set to false emits a false system property so it overrides ambient JVM properties'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.services.set(false)
        GrailsCompileStaticArtefactsProvider provider = new GrailsCompileStaticArtefactsProvider(compileStatic)

        expect:
        provider.asArguments().toList() == ["-D${BuildSettings.COMPILE_STATIC_SERVICES}=false".toString()]
        provider.configuredOptIns == [(BuildSettings.COMPILE_STATIC_SERVICES): false]
    }

    void 'the controllers opt-in is published as a system property'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.controllers.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() ==
                ["-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString()]
    }

    void 'the services opt-in is published as a system property'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.services.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() ==
                ["-D${BuildSettings.COMPILE_STATIC_SERVICES}=true".toString()]
    }

    void 'the taglibs opt-in is published as a system property'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.tagLibs.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() ==
                ["-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=true".toString()]
    }

    void 'the interceptors opt-in is published as a system property'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.interceptors.set(true)

        expect: 'the name the compiler reads, which is written out in another module'
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() ==
                ['-Dgrails.compile.artefacts.interceptors.static=true']
    }

    void 'interceptors can be held back from the all shortcut'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.all.set(true)
        compileStatic.interceptors.set(false)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=false".toString()
        ]
    }

    void 'all opt-ins are published when enabled'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.controllers.set(true)
        compileStatic.services.set(true)
        compileStatic.tagLibs.set(true)
        compileStatic.interceptors.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true".toString()
        ]
    }

    void 'the all shortcut publishes every artefact opt-in'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.all.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true".toString()
        ]
    }

    void 'the all shortcut combines with an individual opt-in without duplicates'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.all.set(true)
        compileStatic.controllers.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true".toString()
        ]
    }

    void 'an artefact type set to false is held back from the all shortcut'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.all.set(true)
        compileStatic.services.set(false)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=false".toString(),
                "-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=true".toString(),
                "-D${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=true".toString()
        ]
    }

    void 'every artefact type can be held back from the all shortcut'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.with {
            all = true
            controllers = false
            services = false
            tagLibs = false
            interceptors = false
        }

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=false".toString(),
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=false".toString(),
                "-D${BuildSettings.COMPILE_STATIC_TAGLIBS}=false".toString(),
                "-D${BuildSettings.COMPILE_STATIC_INTERCEPTORS}=false".toString()
        ]
    }

    void 'an artefact type set to true is published where the all shortcut is off'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        compileStatic.all.set(false)
        compileStatic.services.set(true)

        expect:
        new GrailsCompileStaticArtefactsProvider(compileStatic).asArguments().toList() == [
                "-D${BuildSettings.COMPILE_STATIC_SERVICES}=true".toString()
        ]
    }

    void 'the provider reads the options lazily so it reflects values set after construction'() {
        given:
        GrailsCompileStaticOptions compileStatic = options()
        GrailsCompileStaticArtefactsProvider provider = new GrailsCompileStaticArtefactsProvider(compileStatic)

        expect: 'nothing yet'
        provider.asArguments().toList() == []

        when: 'the opt-in is enabled after the provider was created'
        compileStatic.controllers.set(true)

        then: 'the provider now publishes it'
        provider.asArguments().toList() == ["-D${BuildSettings.COMPILE_STATIC_CONTROLLERS}=true".toString()]
    }
}
