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

import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.transform.CompileStatic
import groovy.transform.ToString

/**
 * A file matched to the directory of a {@link BuildLayout} that holds it: the longest directory of the asked
 * {@link DirKind} that contains the file, the project that lists it, and the file's path below it.
 */
@CompileStatic
@ToString(includeNames = true, includePackage = false, excludes = ['project'])
class DirMatch {

    /** The view types the controller rule applies to: GSP, JSON views and markup views. */
    static final List<String> CONTROLLER_VIEW_EXTENSIONS = ['gsp', 'gson', 'gml'].asImmutable()

    private static final Pattern TEMPLATE = Pattern.compile('((?:[^/]+/)*)_([^/]+)\\.gsp')

    final ProjectLayout project
    final DirKind kind
    /** The matched directory, relative to the root. */
    final String dir
    /** The file's path below {@link #dir}. */
    final String relativePath
    /** For a test directory, every task that lists it; empty for the other kinds. */
    final Set<String> taskPaths

    DirMatch(ProjectLayout project, DirKind kind, String dir, String relativePath, Set<String> taskPaths) {
        this.project = project
        this.kind = kind
        this.dir = dir
        this.relativePath = relativePath
        this.taskPaths = Collections.unmodifiableSet(new TreeSet<String>(taskPaths))
    }

    /**
     * The class a source file declares by the source-set convention: {@code com/example/Foo.groovy} below a source
     * directory is {@code com.example.Foo}. Null when the file's extension is not one of the given ones.
     */
    String className(Collection<String> extensions) {
        int dot = relativePath.lastIndexOf('.')
        if (dot <= 0 || !extensions.contains(relativePath.substring(dot + 1))) {
            return null
        }
        relativePath.substring(0, dot).replace('/', '.')
    }

    /**
     * The controller a view belongs to: {@code book/show.gsp} below a views directory is {@code book}. Null for a
     * layout, a view at the top of the views directory, a directory whose name starts with {@code _}, or a file that is
     * not a GSP, JSON or markup view.
     */
    String viewController() {
        int slash = relativePath.indexOf('/')
        if (kind != DirKind.VIEWS || slash <= 0) {
            return null
        }
        String controller = relativePath.substring(0, slash)
        int dot = relativePath.lastIndexOf('.')
        String extension = dot > slash ? relativePath.substring(dot + 1) : ''
        boolean shared = controller.startsWith('_') || controller == 'layouts'
        !shared && CONTROLLER_VIEW_EXTENSIONS.contains(extension) ? controller : null
    }

    /**
     * The path a GSP template is rendered by: {@code account/_search.gsp} below a views directory is
     * {@code /account/search}. Null for anything but a GSP template.
     */
    String templatePath() {
        if (kind != DirKind.VIEWS) {
            return null
        }
        Matcher m = TEMPLATE.matcher(relativePath)
        m.matches() ? '/' + m.group(1) + m.group(2) : null
    }
}
