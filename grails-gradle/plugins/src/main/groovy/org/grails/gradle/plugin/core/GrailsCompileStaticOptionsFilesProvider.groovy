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

import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.regex.Pattern

import groovy.transform.CompileStatic

import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.process.CommandLineArgumentProvider

import grails.util.BuildSettings

/**
 * Supplies {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILES} to forked application and test JVMs,
 * listing the {@code grails-compile-static.properties} file of the project and each dependent Grails
 * project plugin so development reloading finds a plugin's options even when its
 * {@code layout.buildDirectory} differs from the application's.
 *
 * <p>The raw file paths stay {@link Internal} so absolute machine paths do not poison task build
 * cache keys, while {@link #normalizedOptIns} exposes each options file's project-relative path,
 * normalized {@code project.directory}/{@code classes.directory} paths, and effective artefact
 * opt-ins as an {@link Input} so cacheable tasks such as {@code Test} invalidate when reload
 * options change without any bytecode change. A build that sets
 * {@link BuildSettings#COMPILE_STATIC_OPTIONS_FILES} directly on the task keeps its value, and
 * {@link #normalizedOptIns} tracks those explicitly configured files as well.</p>
 *
 * @since 9.0
 */
@CompileStatic
class GrailsCompileStaticOptionsFilesProvider implements CommandLineArgumentProvider {

    @Internal
    final File projectDir

    @Internal
    final Provider<File> workingDir

    @Internal
    final FileCollection optionsFiles

    @Internal
    final Map<String, ?> taskSystemProperties

    @Input
    final Provider<List<String>> normalizedOptIns

    GrailsCompileStaticOptionsFilesProvider(File projectDir,
                                            FileCollection optionsFiles,
                                            Map<String, ?> taskSystemProperties,
                                            Provider<File> workingDir = null) {
        this.projectDir = projectDir
        this.workingDir = workingDir
        this.optionsFiles = optionsFiles
        this.taskSystemProperties = taskSystemProperties
        this.normalizedOptIns = buildNormalizedOptIns(projectDir, workingDir, optionsFiles, taskSystemProperties)
    }

    @Override
    Iterable<String> asArguments() {
        if (taskSystemProperties.containsKey(BuildSettings.COMPILE_STATIC_OPTIONS_FILES)) {
            return []
        }
        List<String> files = optionsFiles.files.collect { File file -> file.absolutePath }
        files.isEmpty() ? [] : ["-D${BuildSettings.COMPILE_STATIC_OPTIONS_FILES}=${files.join(File.pathSeparator)}".toString()]
    }

    private static Provider<List<String>> buildNormalizedOptIns(File baseDir,
                                                                Provider<File> workingDirProvider,
                                                                FileCollection optionsFiles,
                                                                Map<String, ?> systemProps) {
        optionsFiles.elements.map { Set<FileSystemLocation> locations ->
            if (systemProps.containsKey(BuildSettings.COMPILE_STATIC_OPTIONS_FILES)) {
                File resolveBase = workingDirProvider?.getOrNull() ?: baseDir
                List<File> explicitFiles = GrailsCompileStaticOptionsFilesProvider.parseExplicitOptionsFiles(
                        resolveBase, systemProps.get(BuildSettings.COMPILE_STATIC_OPTIONS_FILES))
                return GrailsCompileStaticOptionsFilesProvider.normalizeOptionsFiles(baseDir, explicitFiles)
            }
            List<File> resolvedFiles = locations.collect { FileSystemLocation location -> location.asFile }
            GrailsCompileStaticOptionsFilesProvider.normalizeOptionsFiles(baseDir, resolvedFiles)
        }
    }

    private static List<File> parseExplicitOptionsFiles(File baseDir, Object rawValue) {
        String configured = rawValue?.toString()
        if (!configured) {
            return Collections.<File> emptyList()
        }
        List<File> files = []
        for (String entry : configured.split(Pattern.quote(File.pathSeparator))) {
            if (!entry) {
                continue
            }
            File file = new File(entry)
            files.add(file.absolute ? file : new File(baseDir, entry))
        }
        files
    }

    private static List<String> normalizeOptionsFiles(File baseDir, List<File> files) {
        Path basePath = canonicalPath(baseDir)
        List<String> entries = []
        for (File file : files) {
            String relativeFile = safeNormalizePath(basePath, file)
            try {
                file.toPath()
            } catch (InvalidPathException ignored) {
                entries.add("${relativeFile}|invalid".toString())
                continue
            }
            if (!file.isFile()) {
                entries.add("${relativeFile}|missing".toString())
                continue
            }
            Properties options = new Properties()
            try {
                file.withReader('UTF-8') { Reader reader -> options.load(reader) }
            } catch (IOException | IllegalArgumentException ignored) {
                entries.add("${relativeFile}|invalid".toString())
                continue
            }
            String owner = options.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT)
            String normalizedOwner
            if (!owner) {
                normalizedOwner = '<missing>'
            } else {
                try {
                    normalizedOwner = normalizePath(basePath, new File(owner))
                } catch (InvalidPathException ignored) {
                    entries.add("${relativeFile}|invalid".toString())
                    continue
                }
            }
            String classesDir = options.getProperty(BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES)
            String normalizedClasses
            if (!classesDir) {
                normalizedClasses = '<missing>'
            } else {
                try {
                    normalizedClasses = normalizePath(basePath, new File(classesDir))
                } catch (InvalidPathException ignored) {
                    normalizedClasses = '<invalid>'
                }
            }
            List<String> parts = [
                    relativeFile,
                    "${BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT}=${normalizedOwner}".toString(),
                    "${BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES}=${normalizedClasses}".toString()
            ]
            List<String> optionKeys = options.stringPropertyNames()
                    .findAll { String key ->
                        key != BuildSettings.COMPILE_STATIC_OPTIONS_PROJECT &&
                                key != BuildSettings.COMPILE_STATIC_OPTIONS_CLASSES
                    }
                    .sort()
            for (String key : optionKeys) {
                parts.add("${key}=${options.getProperty(key)}".toString())
            }
            entries.add(parts.join('|'))
        }
        entries.sort()
    }

    private static String safeNormalizePath(Path basePath, File target) {
        try {
            return normalizePath(basePath, target)
        } catch (InvalidPathException ignored) {
            return target.name
        }
    }

    private static String normalizePath(Path basePath, File target) {
        String relative = GrailsProjectOutputDirProvider.relativePath(basePath, canonicalPath(target))
        relative != null ? relative : target.name
    }

    private static Path canonicalPath(File file) {
        file.toPath()
        try {
            return file.canonicalFile.toPath().normalize()
        } catch (IOException ignored) {
            return file.toPath().toAbsolutePath().normalize()
        }
    }
}
