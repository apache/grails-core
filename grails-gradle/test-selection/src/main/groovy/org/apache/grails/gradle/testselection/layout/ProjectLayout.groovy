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
package org.apache.grails.gradle.testselection.layout

import groovy.transform.CompileStatic
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString

/**
 * Where one Gradle project keeps the files test selection reasons about.
 *
 * <p>Every directory is relative to the build's root directory, with {@code /} separators, so it can be compared with
 * the paths a diff reports. {@link #sourceDirs} and {@link #resourceDirs} are the main source set's, as Gradle has them.
 * The other kinds ({@link #viewsDirs}, {@link #assetsDirs}, {@link #i18nDirs}, {@link #configDirs}) are added by the
 * layout contributions of the frameworks the project uses (see {@link #addDirs}); a directory may be listed again by
 * what it holds, which decides the rule a change to it is given.</p>
 */
@CompileStatic
@EqualsAndHashCode
@ToString(includeNames = true, includePackage = false)
class ProjectLayout implements Serializable {

    private static final long serialVersionUID = 1L

    /** The Gradle project path: {@code :} for the root project, {@code :libs-testing-support} for a nested one. */
    String path
    /** The project directory: empty for the root project, {@code libs/testing/support} for a nested one. */
    String dir = ''
    List<String> sourceDirs = []
    List<String> resourceDirs = []
    List<String> viewsDirs = []
    List<String> assetsDirs = []
    List<String> i18nDirs = []
    List<String> configDirs = []
    List<TestTaskLayout> testTasks = []

    /**
     * Adds directories of the given kind, relative to the project directory {@link #dir}. A directory already listed is
     * not added twice. The test kinds belong to the test tasks and cannot be added here.
     *
     * @return this layout
     */
    ProjectLayout addDirs(DirKind kind, String... relativeDirs) {
        if (kind == DirKind.TEST_SOURCE || kind == DirKind.TEST_RESOURCE) {
            throw new IllegalArgumentException("The directories of a test task are not added to the project: ${kind}")
        }
        List<String> dirs = dirs(kind)
        String base = BuildLayout.normalize(dir)
        for (String relative : relativeDirs) {
            String resolved = base ? "${base}/${BuildLayout.normalize(relative)}".toString() : BuildLayout.normalize(relative)
            if (!dirs.any { String existing -> BuildLayout.normalize(existing) == resolved }) {
                dirs.add(resolved)
            }
        }
        this
    }

    /** The directories of the given kind; for the test kinds, those of every test task. */
    List<String> dirs(DirKind kind) {
        switch (kind) {
            case DirKind.SOURCE: return sourceDirs
            case DirKind.RESOURCE: return resourceDirs
            case DirKind.VIEWS: return viewsDirs
            case DirKind.ASSETS: return assetsDirs
            case DirKind.I18N: return i18nDirs
            case DirKind.CONFIG: return configDirs
            case DirKind.TEST_SOURCE: return testTasks.collectMany { TestTaskLayout task -> task.sourceDirs }
            case DirKind.TEST_RESOURCE: return testTasks.collectMany { TestTaskLayout task -> task.resourceDirs }
        }
        throw new IllegalArgumentException("Unknown directory kind ${kind}")
    }

    Map<String, Object> toMap() {
        [
                path: path,
                dir: dir,
                sourceDirs: sourceDirs,
                resourceDirs: resourceDirs,
                viewsDirs: viewsDirs,
                assetsDirs: assetsDirs,
                i18nDirs: i18nDirs,
                configDirs: configDirs,
                testTasks: testTasks.collect { TestTaskLayout task -> task.toMap() },
        ] as Map<String, Object>
    }

    static ProjectLayout fromMap(Map<String, Object> map) {
        new ProjectLayout(path: map.path as String,
                dir: (map.dir ?: '') as String,
                sourceDirs: BuildLayout.strings(map.sourceDirs),
                resourceDirs: BuildLayout.strings(map.resourceDirs),
                viewsDirs: BuildLayout.strings(map.viewsDirs),
                assetsDirs: BuildLayout.strings(map.assetsDirs),
                i18nDirs: BuildLayout.strings(map.i18nDirs),
                configDirs: BuildLayout.strings(map.configDirs),
                testTasks: ((map.testTasks ?: []) as List<Map<String, Object>>).collect { Map<String, Object> task -> TestTaskLayout.fromMap(task) })
    }
}
