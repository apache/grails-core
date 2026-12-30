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

import java.nio.file.InvalidPathException
import java.util.regex.Pattern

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

    private ProjectCompilerConfiguration(CompilerConfiguration configuration, Properties options) {
        super(configuration)
        this.options = options
    }

    /**
     * @param configuration the configuration to compile with
     * @param projectDirectory the directory of the project the changed class belongs to
     * @param classesDirectory optional compiled-classes directory of the project (for example an exploded
     * plugin whose {@code layout.buildDirectory} differs from the application's)
     * @return a copy of the configuration with the opt-ins of the project, or the configuration itself where the
     * project has none recorded, as one built with an earlier version of Grails
     */
    static CompilerConfiguration forProject(CompilerConfiguration configuration, File projectDirectory,
                                            File classesDirectory = null) {
        Properties options = recordedOptions(projectDirectory, classesDirectory, configuration?.targetDirectory)
        options == null ? configuration : new ProjectCompilerConfiguration(configuration, options)
    }

    /**
     * @param projectDirectory the directory of a candidate project
     * @param classesDirectory optional compiled-classes directory of the project
     * @return {@code true} if the project has recorded its {@code compileStatic} options
     */
    static boolean hasRecordedOptions(File projectDirectory, File classesDirectory = null) {
        recordedOptions(projectDirectory, classesDirectory) != null
    }

    /**
     * Returns the compiled classes directory explicitly recorded in a project's
     * {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILE}, or {@code null} when not recorded.
     */
    static File findRecordedClassesDirectory(File projectDirectory, File classesDirectory = null) {
        Properties options = recordedOptions(projectDirectory, classesDirectory)
        String recorded = options?.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES)
        if (!recorded) {
            return null
        }
        try {
            File dir = new File(recorded)
            dir.toPath()
            return dir
        } catch (InvalidPathException e) {
            log.warn('Ignoring invalid recorded classes directory [{}] for project [{}]: {}', recorded, projectDirectory, e.message)
            return null
        }
    }

    /**
     * Whether an opt-in applies to a class compiled with the given configuration: as its project explicitly
     * recorded it ({@code true} or {@code false}), else as the system property of that name says, matching
     * normal build compilation when the DSL option is left unset.
     */
    static boolean isOptedIn(CompilerConfiguration configuration, String property) {
        if (configuration instanceof ProjectCompilerConfiguration) {
            String recorded = ((ProjectCompilerConfiguration) configuration).options.getProperty(property)
            if (recorded != null) {
                return Boolean.parseBoolean(recorded)
            }
        }
        Boolean.getBoolean(property)
    }

    private static Properties recordedOptions(File projectDirectory, File... hintDirectories) {
        String configuredFiles = System.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_FILES)
        if (configuredFiles) {
            for (String path in configuredFiles.split(Pattern.quote(File.pathSeparator))) {
                if (!path) {
                    continue
                }
                Properties options = loadIfOwned(new File(path), projectDirectory)
                if (options != null) {
                    return options
                }
            }
        }
        for (File hintDir in hintDirectories) {
            Properties options = findInAncestors(hintDir, projectDirectory)
            if (options != null) {
                return options
            }
        }
        // The build directory of the application, relative to its project, is commonly that of its plugins as well
        for (String path in [System.getProperty(BuildSettings.PROJECT_TARGET_DIR), 'build']) {
            if (!path) {
                continue
            }
            File buildDirectory = new File(path)
            if (!buildDirectory.absolute) {
                buildDirectory = new File(projectDirectory, path)
            }
            Properties options = loadIfOwned(new File(buildDirectory, BuildSettings.COMPILE_STATIC_OPTIONS_FILE), projectDirectory)
            if (options != null) {
                return options
            }
        }
        null
    }

    private static Properties findInAncestors(File startDir, File projectDirectory) {
        File dir = startDir
        while (dir != null) {
            Properties options = loadIfOwned(new File(dir, BuildSettings.COMPILE_STATIC_OPTIONS_FILE), projectDirectory)
            if (options != null) {
                return options
            }
            dir = dir.parentFile
        }
        null
    }

    private static Properties loadIfOwned(File file, File projectDirectory) {
        if (file == null || projectDirectory == null) {
            return null
        }
        try {
            file.toPath()
        } catch (InvalidPathException e) {
            log.warn('Ignoring invalid compileStatic options file path [{}]: {}', file, e.message)
            return null
        }
        if (!file.file) {
            return null
        }
        Properties options = new Properties()
        try {
            file.withReader('UTF-8') { Reader reader -> options.load(reader) }
        } catch (IOException | IllegalArgumentException e) {
            log.warn('Ignoring unreadable or malformed compileStatic options file [{}]: {}', file, e.message)
            return null
        }
        // A build directory outside the project can be found from another project too
        String owner = options.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT)
        if (!owner) {
            return null
        }
        try {
            File ownerFile = new File(owner)
            ownerFile.toPath()
            return ownerFile.canonicalFile == projectDirectory.canonicalFile ? options : null
        } catch (IOException | InvalidPathException e) {
            log.warn('Ignoring compileStatic options file [{}] with invalid project directory [{}]: {}', file, owner, e.message)
            return null
        }
    }
}
