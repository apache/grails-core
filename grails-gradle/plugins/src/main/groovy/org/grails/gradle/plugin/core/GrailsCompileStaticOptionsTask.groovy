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

import groovy.transform.CompileStatic

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

import grails.util.BuildSettings

/**
 * Records the {@code grails { compileStatic { } }} opt-ins for artefacts a project is compiled with in its build
 * directory, for development reloading.
 *
 * <p>The JVM running an application compiles the changed classes of the application and of every exploded plugin.
 * Each of these projects has opt-ins of its own, so they cannot be system properties of that JVM.</p>
 *
 * @since 9.0
 */
@CompileStatic
@DisableCachingByDefault(because = 'Writing a short file is cheaper than a cache round trip')
abstract class GrailsCompileStaticOptionsTask extends DefaultTask {

    @Nested
    abstract Property<GrailsCompileStaticArtefactsProvider> getArtefacts()

    /**
     * Effective {@code -Dgrails.compile.artefacts.*.static} values supplied directly on
     * {@code compileGroovy.groovyOptions.forkOptions.jvmArgs}. Applied beneath explicit DSL
     * values from {@link #getArtefacts()} so compiler-only flags still reach development reloading
     * without shadowing an ambient JVM property when neither the DSL nor compiler JVM args set a type.
     */
    @Optional
    @Input
    abstract MapProperty<String, Boolean> getCompilerOptIns()

    /**
     * The directory of the project, with forward slashes. A build directory can be configured to be one that another
     * project would look in as well, so the file says which project it is about.
     */
    @Input
    abstract Property<String> getProjectDirectory()

    /**
     * The compiled classes directory of the project's main Groovy sources, with forward slashes, so
     * development reloading targets the exact output directory independently of where this file is placed.
     */
    @Optional
    @Input
    abstract Property<String> getClassesDirectory()

    @OutputFile
    abstract RegularFileProperty getOutputFile()

    @TaskAction
    void writeOptions() {
        List<String> lines = ["${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${projectDirectory.get()}".toString()]
        String classesDir = classesDirectory.getOrNull()
        if (classesDir) {
            lines.add("${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classesDir}".toString())
        }
        Map<String, Boolean> effective = new LinkedHashMap<>(compilerOptIns.getOrElse([:]))
        effective.putAll(artefacts.get().configuredOptIns)
        effective.each { String property, Boolean optedIn ->
            lines.add("${property}=${optedIn}".toString())
        }
        outputFile.get().asFile.setText(lines.join('\n') + '\n', 'UTF-8')
    }
}
