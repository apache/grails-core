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

import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Stream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

import groovy.transform.CompileStatic

/**
 * Derives the JaCoCo {@code includes} a project's index recording uses when the build does not set them: the package
 * roots of the project's own source directories, cut to their first two segments, and, when the test task runs, those
 * of the build's own classes on its classpath.
 *
 * <p>{@code com/acme/store/Book.groovy} gives {@code com.acme.*}, which also covers {@code com.acme.common}. A package
 * of one segment gives itself ({@code app1.*}), and a class in the default package its own name and its nested classes.
 * Only the first two directory levels below each source directory are read. No source at all gives an empty list,
 * which JaCoCo reads as every class.</p>
 *
 * <p>A test executes classes of the projects its project depends on as well as its own, and their packages need not
 * share its roots: {@link #ofClasspath} adds the roots of the classes in the class directories and jars of a test
 * task's classpath that are below the build's root directory, which are the build's own projects.</p>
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

    /**
     * The given roots with those of the classes in the classpath entries below the build's root directory, cut the
     * same way, without a root a shorter one covers, sorted.
     */
    static List<String> ofClasspath(Collection<String> roots, Collection<File> classpath, File buildRoot) {
        Set<String> all = new TreeSet<>(roots)
        String root = buildRoot.canonicalPath + File.separator
        classpath.findAll { File entry -> entry.canonicalPath.startsWith(root) }.each { File entry ->
            classNames(entry).each { String vmName -> all.addAll(rootsOf(vmName)) }
        }
        all.findAll { String candidate -> !coveredByShorter(candidate, all) }.toList()
    }

    /** {@code com/acme/store/Book} gives {@code com.acme.*}, {@code app1/Home} {@code app1.*}, {@code Main} itself and its nested classes. */
    private static List<String> rootsOf(String vmName) {
        String[] segments = vmName.split('/')
        if (segments.length == 1) {
            int nested = vmName.indexOf('$')
            String outer = nested > 0 ? vmName.substring(0, nested) : vmName
            return [outer, outer + '$*']
        }
        segments.length == 2 ? ["${segments[0]}.*".toString()] : ["${segments[0]}.${segments[1]}.*".toString()]
    }

    /** The VM names of the classes of a class directory or a jar, without the module and package descriptors. */
    private static Set<String> classNames(File entry) {
        Set<String> names = new TreeSet<>()
        if (entry.directory) {
            Path base = entry.toPath()
            Files.walk(base).withCloseable { Stream<Path> paths ->
                paths.filter { Path path -> Files.isRegularFile(path) }.forEach { Path path ->
                    addClassName(names, base.relativize(path).toString().replace(File.separatorChar, '/' as char))
                }
            }
        } else if (entry.file) {
            try {
                new ZipFile(entry).withCloseable { ZipFile jar ->
                    jar.entries().each { ZipEntry zipEntry -> addClassName(names, zipEntry.name) }
                }
            } catch (IOException ignored) {
                // not a jar: no classes to find there
            }
        }
        names
    }

    private static void addClassName(Set<String> names, String path) {
        if (path.endsWith('.class') && !path.startsWith('META-INF/') && !path.endsWith('module-info.class') && !path.endsWith('package-info.class')) {
            names.add(path.substring(0, path.length() - '.class'.length()))
        }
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
