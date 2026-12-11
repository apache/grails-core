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

import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.compile.CompileOptions
import org.gradle.process.CommandLineArgumentProvider

import grails.util.BuildSettings

/**
 * Gives the Grails annotation processor the version and configuration directory of the Java plugins it
 * writes descriptors for, as the {@code grails.plugin.version} and {@code grails.plugin.configDir}
 * processor options. Nothing is passed when the compilation runs no annotation processor, so javac never
 * warns about options no processor recognized.
 *
 * @since 10.0
 */
@CompileStatic
class JavacPluginVersionProvider implements CommandLineArgumentProvider {

    private final Provider<String> version
    private final File configDirectory
    private final FileCollection configFiles
    private final CompileOptions options

    JavacPluginVersionProvider(Provider<String> version, CompileOptions options) {
        this(version, null, null, options)
    }

    JavacPluginVersionProvider(Provider<String> version, File configDirectory, FileCollection configFiles, CompileOptions options) {
        this.version = version
        this.configDirectory = configDirectory
        this.configFiles = configFiles
        this.options = options
    }

    @Input
    @Optional
    Provider<String> getVersion() {
        version
    }

    @Internal
    File getConfigDirectory() {
        configDirectory
    }

    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    FileCollection getConfigFiles() {
        configFiles
    }

    @Internal
    CompileOptions getOptions() {
        options
    }

    @Override
    Iterable<String> asArguments() {
        boolean processes = options.annotationProcessorPath != null && !options.annotationProcessorPath.empty
        if (!processes) {
            return List.<String>of()
        }
        List<String> args = []
        String value = version.orNull
        if (value) {
            args.add("-A${BuildSettings.PLUGIN_VERSION}=${value}".toString())
        }
        if (configDirectory != null) {
            args.add("-A${BuildSettings.PLUGIN_CONFIG_DIR}=${configDirectory.absolutePath}".toString())
        }
        args
    }
}
