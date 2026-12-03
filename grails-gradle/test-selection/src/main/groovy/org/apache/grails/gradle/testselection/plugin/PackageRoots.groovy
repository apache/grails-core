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

import groovy.transform.CompileStatic

/**
 * Derives the JaCoCo {@code includes} a project's index recording uses when the build does not set them: the package
 * roots of the project's own source directories, cut to their first two segments.
 *
 * <p>A test executes classes of the projects its project depends on as well as its own, and those almost always share
 * the organisation's package prefix: {@code com/acme/store/Book.groovy} gives {@code com.acme.*}, which also
 * covers {@code com.acme.common}. A package of one segment gives itself ({@code app1.*}), and a class in the default
 * package its own name and its nested classes. Only the first two directory levels below each source directory are
 * read. No source at all gives an empty list, which JaCoCo reads as every class.</p>
 */
@CompileStatic
final class PackageRoots {

    /** The extensions of the source files whose directories name packages. */
    static final List<String> SOURCE_EXTENSIONS = ['java', 'groovy', 'kt', 'scala'].asImmutable()

    private PackageRoots() {
    }

    /** The JaCoCo include patterns for the classes in the given source directories, sorted; empty when there are none. */
    static List<String> derive(Collection<File> sourceDirs) {
        Set<String> roots = new TreeSet<>()
        for (File dir : sourceDirs) {
            for (File child : children(dir)) {
                if (child.file && isSource(child)) {
                    String name = child.name.substring(0, child.name.lastIndexOf('.'))
                    roots.add(name)
                    roots.add(name + '$*')
                } else if (child.directory && isPackageName(child.name)) {
                    List<File> grandChildren = children(child)
                    if (grandChildren.any { File f -> f.file && isSource(f) }) {
                        roots.add(child.name + '.*')
                    }
                    grandChildren.findAll { File f -> f.directory && isPackageName(f.name) }.each { File f ->
                        roots.add("${child.name}.${f.name}.*".toString())
                    }
                }
            }
        }
        roots.findAll { String root -> !coveredByShorter(root, roots) }.toList()
    }

    private static boolean coveredByShorter(String root, Set<String> roots) {
        int firstDot = root.indexOf('.')
        firstDot > 0 && root.endsWith('.*') && root.indexOf('.', firstDot + 1) > 0 && roots.contains(root.substring(0, firstDot) + '.*')
    }

    private static List<File> children(File dir) {
        File[] files = dir.listFiles()
        files == null ? [] : files.toList().sort { File f -> f.name }
    }

    private static boolean isSource(File file) {
        int dot = file.name.lastIndexOf('.')
        dot > 0 && SOURCE_EXTENSIONS.contains(file.name.substring(dot + 1))
    }

    private static boolean isPackageName(String name) {
        if (name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) {
            return false
        }
        for (int i = 1; i < name.length(); i++) {
            if (!Character.isJavaIdentifierPart(name.charAt(i))) {
                return false
            }
        }
        true
    }
}
