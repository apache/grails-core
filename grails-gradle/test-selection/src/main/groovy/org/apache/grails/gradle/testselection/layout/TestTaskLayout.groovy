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
 * One test task of a {@link ProjectLayout}: its Gradle path and the directories its test classes and resources come
 * from. Several tasks may list the same directory (a task that reruns a source set under another configuration); a
 * test source under it then belongs to each of them.
 *
 * <p>Directories are relative to the build's root directory, with {@code /} separators.</p>
 */
@CompileStatic
@EqualsAndHashCode
@ToString(includeNames = true, includePackage = false)
class TestTaskLayout implements Serializable {

    private static final long serialVersionUID = 1L

    /** The task path, e.g. {@code :app:integrationTest}. */
    String path
    List<String> sourceDirs = []
    List<String> resourceDirs = []

    /** The task's name, the last segment of its path: {@code integrationTest}. */
    String taskName() {
        BuildLayout.taskName(path)
    }

    Map<String, Object> toMap() {
        [path: path, sourceDirs: sourceDirs, resourceDirs: resourceDirs] as Map<String, Object>
    }

    static TestTaskLayout fromMap(Map<String, Object> map) {
        new TestTaskLayout(path: map.path as String,
                sourceDirs: BuildLayout.strings(map.sourceDirs),
                resourceDirs: BuildLayout.strings(map.resourceDirs))
    }
}
