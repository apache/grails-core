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
package org.apache.grails.gradle.testselection.plugin

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import org.apache.grails.gradle.testselection.layout.BuildLayout
import org.apache.grails.gradle.testselection.layout.ProjectLayout
import org.apache.grails.gradle.testselection.layout.TestTaskLayout
import org.apache.grails.gradle.testselection.selection.ProjectGroups
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.Dependency
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test

/**
 * Reads one project's {@link ProjectLayout} from its source sets and test tasks, while the build is being configured,
 * and writes and reads the per-project file that carries it to the {@code selectTests} of the aggregators.
 *
 * <p>A test task belongs to the source set whose output classes directories it runs (the same file collection, as the
 * {@code java} plugin, JVM test suites and Grails test phases set it), or failing that to the source set of its own
 * name; a task that matches neither has no source directories, and a change to its sources is unmapped. A test task
 * whose source set's runtime classpath declares a {@code grails-geb} dependency is reported as a browser task; the
 * dependencies are read as declared, nothing is resolved.</p>
 *
 * <p>The per-project file also names the aggregator of the project's group, so that the {@code selectTests} of another
 * group can tell its files apart (see {@link ProjectGroups}).</p>
 */
@CompileStatic
final class LayoutCapture {

    /** The version of the per-project file. */
    static final int VERSION = 1

    private static final String GEB_MODULE = 'grails-geb'

    private LayoutCapture() {
    }

    /**
     * The per-project file's content for the project. Realizes the project's test tasks.
     *
     * @param aggregator the path of the aggregator of the project's group; null when the project is in no group (the
     *        project it names does not apply the aggregate plugin)
     */
    static String captureJson(Project project, String aggregator) {
        ProjectLayout layout = new ProjectLayout(path: project.path, dir: relative(project.rootDir, project.projectDir))
        SourceSetContainer sourceSets = project.extensions.findByType(SourceSetContainer)
        SourceSet main = sourceSets?.findByName(SourceSet.MAIN_SOURCE_SET_NAME)
        if (main != null) {
            layout.sourceDirs = relativeAll(project.rootDir, sourceDirs(main))
            layout.resourceDirs = relativeAll(project.rootDir, main.resources.srcDirs)
        }
        if (new File(project.projectDir, 'grails-app').directory) {
            layout.withGrailsConventions()
        }
        List<String> browserTasks = []
        List<Test> tests = project.tasks.withType(Test).toList().sort { Test test -> test.name }
        for (Test test : tests) {
            SourceSet sourceSet = sourceSetOf(test, sourceSets)
            layout.testTasks.add(new TestTaskLayout(path: test.path,
                    sourceDirs: sourceSet ? relativeAll(project.rootDir, sourceDirs(sourceSet)) : [],
                    resourceDirs: sourceSet ? relativeAll(project.rootDir, sourceSet.resources.srcDirs) : []))
            if (sourceSet && declaresGeb(project, sourceSet)) {
                browserTasks.add(test.path)
            }
        }
        JsonOutput.prettyPrint(JsonOutput.toJson([version: VERSION, project: layout.toMap(), browserTasks: browserTasks, aggregator: aggregator]))
    }

    /** Merges the per-project files into the build's layout and the paths of its browser tasks. */
    static BuildLayout merge(Collection<File> files, Set<String> browserTaskPaths) {
        List<ProjectLayout> projects = []
        for (File file : files) {
            if (!file.file) {
                continue
            }
            Map<String, Object> map = read(file)
            projects.add(ProjectLayout.fromMap((Map<String, Object>) map.project))
            browserTaskPaths.addAll(BuildLayout.strings(map.browserTasks))
        }
        new BuildLayout(projects: projects.sort { ProjectLayout project -> project.path })
    }

    /**
     * The groups of the build as the given aggregator sees them.
     *
     * @param aggregator the path of the aggregator whose group the selection is for
     * @param projectDirs the directory of every project of the build, relative to the root directory, by project path
     * @param group the layout of the group's projects
     * @param otherProjects the per-project files of the projects outside the group that apply the plugin; those that
     *        name another aggregator are the foreign projects
     */
    static ProjectGroups groups(String aggregator, Map<String, String> projectDirs, BuildLayout group, Collection<File> otherProjects) {
        ProjectGroups groups = new ProjectGroups(aggregator: aggregator)
        groups.projectDirs.putAll(projectDirs)
        group.projects.each { ProjectLayout project -> groups.projectDirs.putIfAbsent(project.path, project.dir) }
        for (File file : otherProjects) {
            if (!file.file) {
                continue
            }
            Map<String, Object> map = read(file)
            ProjectLayout project = ProjectLayout.fromMap((Map<String, Object>) map.project)
            groups.projectDirs.putIfAbsent(project.path, project.dir)
            String other = map.aggregator as String
            if (other && other != aggregator) {
                groups.foreignProjects.put(project.path, other)
            }
        }
        groups
    }

    /** The source set the test task runs the classes of, or null. */
    static SourceSet sourceSetOf(Test test, SourceSetContainer sourceSets) {
        if (sourceSets == null) {
            return null
        }
        FileCollection classesDirs = test.testClassesDirs
        sourceSets.find { SourceSet sourceSet -> sourceSet.output.classesDirs.is(classesDirs) } ?: sourceSets.findByName(test.name)
    }

    /** The source set's source directories, without its resource directories. */
    static Set<File> sourceDirs(SourceSet sourceSet) {
        Set<File> resources = sourceSet.resources.srcDirs
        new LinkedHashSet<File>(sourceSet.allSource.srcDirs.findAll { File dir -> !resources.contains(dir) })
    }

    private static boolean declaresGeb(Project project, SourceSet sourceSet) {
        Configuration runtime = project.configurations.findByName(sourceSet.runtimeClasspathConfigurationName)
        runtime != null && runtime.allDependencies.any { Dependency dependency -> dependency.name?.startsWith(GEB_MODULE) }
    }

    /** The file's path relative to the root directory, in the form of {@link BuildLayout#normalize}. */
    static String relative(File rootDir, File file) {
        BuildLayout.normalize(rootDir.toPath().toAbsolutePath().normalize().relativize(file.toPath().toAbsolutePath().normalize()).toString())
    }

    private static List<String> relativeAll(File rootDir, Collection<File> dirs) {
        dirs.collect { File dir -> relative(rootDir, dir) }
    }

    private static Map<String, Object> read(File file) {
        Map<String, Object> map = (Map<String, Object>) new JsonSlurper().parse(file, 'UTF-8')
        if ((map.version as Integer) != VERSION) {
            throw new IllegalArgumentException("${file} is project layout version ${map.version}, expected ${VERSION}")
        }
        map
    }
}
