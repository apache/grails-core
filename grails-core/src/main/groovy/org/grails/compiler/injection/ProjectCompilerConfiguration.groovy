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
package org.grails.compiler.injection

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import org.codehaus.groovy.control.CompilerConfiguration

import grails.util.BuildSettings

/**
 * The configuration development reloading compiles a changed class with. It carries the
 * {@code grails { compileStatic { } }} opt-ins of the project the class belongs to, which the Grails Gradle plugin
 * records in the build directory of that project: the application and its exploded plugins are compiled in one JVM, and
 * the opt-ins of one do not apply to the others.
 *
 * @since 9.0
 */
@Slf4j
@CompileStatic
class ProjectCompilerConfiguration extends CompilerConfiguration {

    private final Properties options

    /**
     * @param configuration the configuration to compile with
     * @param options what the project of the changed class recorded, see {@link #recordedOptions}
     */
    ProjectCompilerConfiguration(CompilerConfiguration configuration, Properties options) {
        super(configuration)
        this.options = options
    }

    /**
     * Returns a copy of this configuration targeting {@code targetDirectory} while keeping the same recorded opt-ins.
     */
    ProjectCompilerConfiguration withTargetDirectory(File targetDirectory) {
        ProjectCompilerConfiguration copy = new ProjectCompilerConfiguration(this, options)
        copy.setTargetDirectory(targetDirectory)
        copy
    }

    /**
     * Whether an opt-in applies to a class compiled with the given configuration: as its project recorded it, else,
     * as when the build compiles it, as the system property of that name says.
     */
    static boolean isOptedIn(CompilerConfiguration configuration, String property) {
        String recorded = configuration instanceof ProjectCompilerConfiguration ?
                ((ProjectCompilerConfiguration) configuration).options.getProperty(property) : null
        recorded != null ? Boolean.parseBoolean(recorded) : Boolean.getBoolean(property)
    }

    /**
     * What the build of a project recorded in its {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILE}.
     *
     * @param project the canonical directory of the project
     * @param classesDirectory the directory the classes of the project were loaded from, or null where that is not
     * known: the build directory is one of those above it
     * @return the options, empty for a project that recorded none, as one built with an earlier version of Grails
     */
    static Properties recordedOptions(File project, File classesDirectory) {
        File canonicalProject = project.canonicalFile
        List<File> buildDirectories = []
        for (File directory = classesDirectory?.canonicalFile; directory != null; directory = directory.parentFile) {
            buildDirectories << directory
        }
        String targetDirectory = System.getProperty(BuildSettings.PROJECT_TARGET_DIR)
        if (targetDirectory) {
            File directory = new File(targetDirectory)
            buildDirectories << (directory.absolute ? directory : new File(canonicalProject, targetDirectory))
        }
        buildDirectories << new File(canonicalProject, 'build')

        for (File buildDirectory in buildDirectories) {
            Properties options = load(buildDirectory)
            // the build directory of another project can be found from this one too
            if (projectOf(options) == canonicalProject) {
                return options
            }
        }
        new Properties()
    }

    /**
     * The project whose build recorded that it compiles its Groovy classes to a directory.
     *
     * @param classesDirectory a directory classes were loaded from
     * @return the directory of the project, or null where no build recorded that
     */
    static File projectCompiledTo(File classesDirectory) {
        if (classesDirectory == null) {
            return null
        }
        File canonicalClasses = classesDirectory.canonicalFile
        for (File directory = canonicalClasses; directory != null; directory = directory.parentFile) {
            Properties options = load(directory)
            File recorded = classesOf(options)
            if (recorded != null && recorded == canonicalClasses) {
                return projectOf(options)
            }
        }
        null
    }

    /**
     * The Groovy classes directory recorded in the given options, or {@code null} when none was recorded.
     */
    static File classesDirectory(Properties options) {
        classesOf(options)
    }

    /**
     * The Java classes directory recorded in the given options, or {@code null} when none was recorded.
     */
    static File javaClassesDirectory(Properties options) {
        javaClassesOf(options)
    }

    private static File projectOf(Properties options) {
        String project = options?.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT)
        project ? new File(project).canonicalFile : null
    }

    private static File classesOf(Properties options) {
        String classes = options?.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES)
        classes ? new File(classes).canonicalFile : null
    }

    private static File javaClassesOf(Properties options) {
        String classes = options?.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_JAVA_CLASSES)
        classes ? new File(classes).canonicalFile : null
    }

    private static Properties load(File buildDirectory) {
        File file = new File(buildDirectory, BuildSettings.COMPILE_STATIC_OPTIONS_FILE)
        Properties options = new Properties()
        if (file.file) {
            try {
                file.withReader('UTF-8') { Reader reader -> options.load(reader) }
                projectOf(options)
                classesOf(options)
                javaClassesOf(options)
            }
            catch (IOException | IllegalArgumentException e) {
                log.warn('Ignoring the compileStatic options in [{}], which cannot be read: {}', file, e.message)
                return new Properties()
            }
        }
        options
    }
}
