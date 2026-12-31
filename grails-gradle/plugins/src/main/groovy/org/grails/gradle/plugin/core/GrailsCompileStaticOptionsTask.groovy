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
import org.gradle.api.Task
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.CommandLineArgumentProvider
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

    private static final List<String> COMPILE_STATIC_ARTEFACT_PROPERTIES = [
            BuildSettings.COMPILE_STATIC_CONTROLLERS,
            BuildSettings.COMPILE_STATIC_SERVICES,
            BuildSettings.COMPILE_STATIC_TAGLIBS,
            BuildSettings.COMPILE_STATIC_INTERCEPTORS
    ].asImmutable()

    static final Spec<Task> OUTPUT_MATCHES_EFFECTIVE_OPTIONS = new OutputMatchesEffectiveOptionsSpec()

    /**
     * Whether {@code compileGroovy} forks its compiler JVM. When false, compiler JVM arguments and
     * providers are ignored by Gradle, so no artefact opt-ins are recorded.
     */
    @Input
    abstract Property<Boolean> getFork()

    /**
     * Direct JVM arguments configured on {@code compileGroovy.groovyOptions.forkOptions.jvmArgs}.
     */
    @Optional
    @Input
    abstract ListProperty<String> getJvmArgs()

    /**
     * JVM argument providers configured on {@code compileGroovy.groovyOptions.forkOptions.jvmArgumentProviders},
     * kept in compiler order and evaluated lazily when this task executes.
     */
    @Optional
    @Nested
    abstract ListProperty<CommandLineArgumentProvider> getJvmArgumentProviders()

    /**
     * The directory of the project, with forward slashes. A build directory can be configured to be one that another
     * project would look in as well, so the file says which project it is about.
     */
    @Input
    abstract Property<String> getProjectDirectory()

    /**
     * The directory the main Groovy sources of the project are compiled to, with forward slashes. Development
     * reloading writes the changed classes of an exploded plugin there.
     */
    @Optional
    @Input
    abstract Property<String> getClassesDirectory()

    @OutputFile
    abstract RegularFileProperty getOutputFile()

    @TaskAction
    void writeOptions() {
        outputFile.get().asFile.setText(renderOptions(), 'UTF-8')
    }

    String renderOptions() {
        List<String> lines = ["${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${projectDirectory.get()}".toString()]
        String classesDir = classesDirectory.getOrNull()
        if (classesDir) {
            lines.add("${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${classesDir}".toString())
        }
        resolveEffectiveOptIns().each { String property, Boolean optedIn ->
            lines.add("${property}=${optedIn}".toString())
        }
        lines.join('\n') + '\n'
    }

    private Map<String, Boolean> resolveEffectiveOptIns() {
        if (!fork.getOrElse(false)) {
            return Collections.emptyMap()
        }
        List<String> effectiveArgs = []
        List<String> directArgs = jvmArgs.getOrNull()
        if (directArgs) {
            effectiveArgs.addAll(directArgs)
        }
        List<CommandLineArgumentProvider> providers = jvmArgumentProviders.getOrNull()
        if (providers) {
            for (CommandLineArgumentProvider provider : providers) {
                Iterable<?> provided = provider?.asArguments()
                if (provided != null) {
                    for (Object rawArg : provided) {
                        if (rawArg != null) {
                            effectiveArgs.add(rawArg.toString())
                        }
                    }
                }
            }
        }
        extractCompileStaticJvmArgs(effectiveArgs)
    }

    static Map<String, Boolean> extractCompileStaticJvmArgs(List<String> jvmArgs) {
        Map<String, Boolean> optIns = new LinkedHashMap<>()
        if (!jvmArgs) {
            return optIns
        }
        for (String arg : jvmArgs) {
            if (arg == null || !arg.startsWith('-D')) {
                continue
            }
            for (String property : COMPILE_STATIC_ARTEFACT_PROPERTIES) {
                if (arg == "-D${property}") {
                    optIns.put(property, Boolean.FALSE)
                } else if (arg.startsWith("-D${property}=")) {
                    optIns.put(property, Boolean.valueOf(Boolean.parseBoolean(arg.substring(property.length() + 3))))
                }
            }
        }
        optIns
    }

    /**
     * Reads only the recorded artefact opt-in entries from the generated options file, excluding
     * machine-specific project and classes directory paths so callers can track the effective
     * compileStatic settings as a relocatable task input.
     */
    static Map<String, Boolean> readRecordedOptIns(File file) {
        Map<String, Boolean> optIns = new LinkedHashMap<>()
        if (file == null || !file.file) {
            return optIns
        }
        Properties properties = new Properties()
        file.withReader('UTF-8') { Reader reader -> properties.load(reader) }
        for (String property : COMPILE_STATIC_ARTEFACT_PROPERTIES) {
            String value = properties.getProperty(property)
            if (value != null) {
                optIns.put(property, Boolean.valueOf(Boolean.parseBoolean(value)))
            }
        }
        optIns
    }

    @CompileStatic
    private static final class OutputMatchesEffectiveOptionsSpec implements Spec<Task> {

        @Override
        boolean isSatisfiedBy(Task task) {
            GrailsCompileStaticOptionsTask optionsTask = (GrailsCompileStaticOptionsTask) task
            File file = optionsTask.outputFile.get().asFile
            file.file && file.getText('UTF-8') == optionsTask.renderOptions()
        }
    }
}
