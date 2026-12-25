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
package org.apache.grails.gradle.testselection.selection

import groovy.transform.CompileStatic
import groovy.transform.ToString
import org.apache.grails.gradle.testselection.layout.BuildLayout

/**
 * The projects of a build that belong to another group than the one a selection is made for, so that a change to them
 * is left to that group's own selection.
 *
 * <p>A build may be split into groups of projects, each with an aggregator project whose {@code selectTests} selects
 * for the group only. A changed file belongs to the project with the most deeply nested directory that holds it. When
 * that is a foreign project (one whose aggregator is another project that aggregates), the file is outside the group:
 * no selection rule sees it, and the selection lists it in {@link TestSelection#outsideGroupFiles}. So a foreign project
 * nested in a member's directory is foreign, and a member nested in a foreign project's directory is a member.</p>
 *
 * <p>Every other file is inside the group and goes through the rules: the files of the group's own projects, of projects
 * that belong to no group or do not apply the plugin (which the group's layout does not know, so they are unmapped),
 * and the files of the root project's own directory, such as the root build scripts and {@code gradle/**}, which no
 * group owns. A build script inside a foreign project is outside the group like any other file of that project.</p>
 *
 * <p>Every path is relative to the build's root directory, with {@code /} separators.</p>
 */
@CompileStatic
@ToString(includeNames = true, includePackage = false)
class ProjectGroups {

    /** The path of the aggregator project whose group the selection is for; null when not known. */
    String aggregator
    /** The directory of every project of the build, by project path: empty for the root project. */
    Map<String, String> projectDirs = new TreeMap<>()
    /** The projects of other groups, by project path, to the path of the aggregator of each. */
    Map<String, String> foreignProjects = new TreeMap<>()

    /**
     * The foreign project the file belongs to: the project with the most deeply nested directory that holds the file,
     * when it is foreign. Null when the file is inside the group, including a file of the root project's own directory.
     */
    String foreignProjectOf(String path) {
        String file = BuildLayout.normalize(path)
        String owner = null
        int ownerDirLength = -1
        for (Map.Entry<String, String> project : projectDirs.entrySet()) {
            String dir = BuildLayout.normalize(project.value)
            if (!dir.isEmpty() && file.startsWith(dir + '/') && dir.length() > ownerDirLength) {
                owner = project.key
                ownerDirLength = dir.length()
            }
        }
        owner != null && foreignProjects.containsKey(owner) ? owner : null
    }

    /** Whether the file belongs to a project of another group. */
    boolean isOutside(String path) {
        foreignProjectOf(path) != null
    }
}
