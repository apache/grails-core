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

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString

/**
 * The directories of every project in a build, which tell test selection what a changed file is: the source of a
 * production class or of a test class (and which test tasks run it), a view, an asset, a message bundle, configuration,
 * or a resource.
 *
 * <p>A file is resolved through the longest directory of the asked kind that contains it, across every project, so a
 * nested project ({@code libs/testing/support}) is told apart from the project around it without any assumption about how
 * project directories are named. Every path is relative to the build's root directory, with {@code /} separators: the
 * same form as the paths of the changed files.</p>
 *
 * <p><b>Stable format.</b> Written as JSON by {@link #toJson()} and read back by {@link #fromJson(String)} and
 * {@link #load(File)}, a public contract for a step that reviews a selection against the build: the keys are
 * {@code version} (currently {@value #VERSION}; another version is refused) and {@code projects}, each with the
 * {@code path}, {@code dir}, {@code sourceDirs}, {@code resourceDirs}, {@code viewsDirs}, {@code assetsDirs},
 * {@code i18nDirs}, {@code configDirs} and {@code testTasks} ({@code path}, {@code sourceDirs}, {@code resourceDirs})
 * of {@link ProjectLayout} and {@link TestTaskLayout}. A version change marks an incompatible change; keys may be
 * added.</p>
 */
@CompileStatic
@EqualsAndHashCode
@ToString(includeNames = true, includePackage = false)
class BuildLayout implements Serializable {

    private static final long serialVersionUID = 1L

    static final int VERSION = 1

    List<ProjectLayout> projects = []

    /** The project with the given Gradle path, or null. */
    ProjectLayout project(String projectPath) {
        projects.find { ProjectLayout project -> project.path == projectPath }
    }

    /** The project whose directory holds the path, the most deeply nested one when project directories nest; null when none does. */
    ProjectLayout projectContaining(String path) {
        String file = normalize(path)
        ProjectLayout found = null
        for (ProjectLayout project : projects) {
            String dir = normalize(project.dir)
            if ((dir.isEmpty() || file.startsWith(dir + '/')) && (found == null || dir.length() > normalize(found.dir).length())) {
                found = project
            }
        }
        found
    }

    /**
     * The longest directory of the given kind, of any project, that contains the path; null when none does. For the
     * test kinds the match names every task that lists the directory.
     */
    DirMatch find(String path, DirKind kind) {
        String file = normalize(path)
        String bestDir = null
        ProjectLayout bestProject = null
        Set<String> taskPaths = new TreeSet<>()
        for (ProjectLayout project : projects) {
            if (kind == DirKind.TEST_SOURCE || kind == DirKind.TEST_RESOURCE) {
                for (TestTaskLayout task : project.testTasks) {
                    for (String candidate : (kind == DirKind.TEST_SOURCE ? task.sourceDirs : task.resourceDirs)) {
                        String dir = normalize(candidate)
                        if (!contains(dir, file)) {
                            continue
                        }
                        if (bestDir == null || dir.length() > bestDir.length()) {
                            bestDir = dir
                            bestProject = project
                            taskPaths = new TreeSet<>([task.path])
                        } else if (dir == bestDir) {
                            taskPaths.add(task.path)
                        }
                    }
                }
            } else {
                for (String candidate : project.dirs(kind)) {
                    String dir = normalize(candidate)
                    if (contains(dir, file) && (bestDir == null || dir.length() > bestDir.length())) {
                        bestDir = dir
                        bestProject = project
                    }
                }
            }
        }
        bestDir == null ? null : new DirMatch(bestProject, kind, bestDir, file.substring(bestDir.length() + 1), taskPaths)
    }

    /** The paths of every test task of every project. */
    Set<String> testTaskPaths() {
        Set<String> paths = new TreeSet<>()
        for (ProjectLayout project : projects) {
            project.testTasks.each { TestTaskLayout task -> paths.add(task.path) }
        }
        paths
    }

    String toJson() {
        JsonOutput.prettyPrint(JsonOutput.toJson([
                version: VERSION,
                projects: projects.collect { ProjectLayout project -> project.toMap() },
        ]))
    }

    static BuildLayout fromJson(String json) {
        read(json, 'build layout')
    }

    static BuildLayout load(File file) {
        read(file.getText('UTF-8'), file.toString())
    }

    /** {@code :app:integrationTest} to {@code integrationTest}. */
    static String taskName(String taskPath) {
        taskPath.substring(taskPath.lastIndexOf(':') + 1)
    }

    /** {@code :app:integrationTest} to {@code :app}, and {@code :test} to {@code :}. */
    static String projectPathOf(String taskPath) {
        int colon = taskPath.lastIndexOf(':')
        colon > 0 ? taskPath.substring(0, colon) : ':'
    }

    /** A directory or file path relative to the root in canonical form: single {@code /} separators, no {@code ./} prefix, no trailing slash. */
    static String normalize(String path) {
        String normalized = (path ?: '').replace('\\', '/').replaceAll('/{2,}', '/')
        while (normalized.startsWith('./')) {
            normalized = normalized.substring(2)
        }
        while (normalized.endsWith('/')) {
            normalized = normalized.substring(0, normalized.length() - 1)
        }
        normalized == '.' ? '' : normalized
    }

    static List<String> strings(Object value) {
        ((value ?: []) as List).collect { Object item -> item as String }
    }

    private static boolean contains(String dir, String file) {
        !dir.isEmpty() && file.startsWith(dir + '/')
    }

    private static BuildLayout read(String json, String source) {
        Map<String, Object> map = (Map<String, Object>) new JsonSlurper().parseText(json)
        if ((map.version as Integer) != VERSION) {
            throw new IllegalArgumentException("${source} is build layout version ${map.version}, expected ${VERSION}")
        }
        new BuildLayout(projects: ((map.projects ?: []) as List<Map<String, Object>>).collect { Map<String, Object> project -> ProjectLayout.fromMap(project) })
    }
}
