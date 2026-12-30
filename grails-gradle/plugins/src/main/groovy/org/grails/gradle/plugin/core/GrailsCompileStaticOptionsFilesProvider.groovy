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

import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Internal
import org.gradle.process.CommandLineArgumentProvider

import grails.util.BuildSettings

/**
 * Supplies {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILES} to forked application and test JVMs,
 * listing the {@code grails-compile-static.properties} file of the project and every Grails subproject
 * in the build so development reloading finds a plugin's options even when its
 * {@code layout.buildDirectory} differs from the application's.
 *
 * <p>Both fields are marked {@link Internal} (matching {@link GrailsAppBaseDirProvider} and
 * {@link GrailsProjectOutputDirProvider}) so absolute machine paths do not poison task build cache keys.
 * A build that sets {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILES} directly on the task keeps its
 * value.</p>
 *
 * @since 9.0
 */
@CompileStatic
class GrailsCompileStaticOptionsFilesProvider implements CommandLineArgumentProvider {

    @Internal
    final Provider<List<String>> optionsFiles

    @Internal
    final Map<String, ?> taskSystemProperties

    GrailsCompileStaticOptionsFilesProvider(Provider<List<String>> optionsFiles,
                                            Map<String, ?> taskSystemProperties) {
        this.optionsFiles = optionsFiles
        this.taskSystemProperties = taskSystemProperties
    }

    @Override
    Iterable<String> asArguments() {
        if (taskSystemProperties.containsKey(BuildSettings.COMPILE_STATIC_OPTIONS_FILES)) {
            return []
        }
        List<String> files = optionsFiles.getOrElse([])
        files.isEmpty() ? [] : ["-D${BuildSettings.COMPILE_STATIC_OPTIONS_FILES}=${files.join(File.pathSeparator)}".toString()]
    }
}
