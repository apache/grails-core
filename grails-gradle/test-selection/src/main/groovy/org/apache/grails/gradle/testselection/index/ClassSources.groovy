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
package org.apache.grails.gradle.testselection.index

import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Stream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Opcodes

/**
 * Finds the source file of a class as JaCoCo's reports do: the package directory of the class and the source file its
 * class file names in its {@code SourceFile} attribute, so {@code com.example.Rounding}, declared in
 * {@code Tax.groovy}, is {@code com/example/Tax.groovy}. The class file is looked up in a classpath, directories and
 * jars in their order, as the test JVM that ran the class found it.
 *
 * <p>Opened jars are kept until {@link #close()}.</p>
 */
@CompileStatic
@PackageScope
class ClassSources implements Closeable {

    private static final String CLASS_SUFFIX = '.class'

    private final Map<File, ZipFile> jars = [:]
    private final Map<String, String> found = [:]

    /**
     * The source file of the class, relative to its source directory; null when no class file of that name is on the
     * classpath (a class generated at run time) or it names no source file.
     *
     * @param className the class name, {@code com.example.Rounding}
     * @param classpath the classpath of the test task that ran it
     */
    String sourceOf(String className, List<File> classpath) {
        String known = found.get(className)
        if (known != null) {
            return known
        }
        String entry = "${className.replace('.', '/')}.class".toString()
        for (File root : classpath) {
            byte[] bytes = read(root, entry)
            if (bytes != null) {
                String file = sourceFileOf(bytes)
                if (!file) {
                    return null
                }
                int slash = entry.lastIndexOf('/')
                String source = slash < 0 ? file : entry.substring(0, slash + 1) + file
                found.put(className, source)
                return source
            }
        }
        null
    }

    /** The source file a class file names in its {@code SourceFile} attribute, without a directory; null when none. */
    static String sourceFileOf(byte[] classFile) {
        String[] source = new String[1]
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            void visitSource(String file, String debug) {
                source[0] = file
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES)
        source[0]
    }

    /**
     * Calls the action with the VM name ({@code com/example/Tax}) and the bytes of every class file of the classpath
     * entry, a directory or a jar; {@code module-info} is left out.
     */
    void eachClassFile(File root, Closure<?> action) {
        if (root.directory) {
            Path base = root.toPath()
            Files.walk(base).withCloseable { Stream<Path> paths ->
                paths.filter { Path path -> path.toString().endsWith(CLASS_SUFFIX) && Files.isRegularFile(path) }.sorted().forEach { Path path ->
                    String name = base.relativize(path).toString().replace(File.separatorChar, '/' as char)
                    visit(name, Files.readAllBytes(path), action)
                }
            }
            return
        }
        ZipFile opened = jar(root)
        if (opened == null) {
            return
        }
        opened.entries().toList().findAll { ZipEntry entry -> !entry.directory && entry.name.endsWith(CLASS_SUFFIX) }.each { ZipEntry entry ->
            visit(entry.name, opened.getInputStream(entry).withCloseable { InputStream input -> input.bytes }, action)
        }
    }

    @Override
    void close() {
        jars.values().each { ZipFile jar -> jar?.close() }
        jars.clear()
    }

    private static void visit(String entryName, byte[] bytes, Closure<?> action) {
        String vmName = entryName.substring(0, entryName.length() - CLASS_SUFFIX.length())
        // versioned classes of a multi-release jar repeat a class; the module descriptor is no class of a package
        if (!vmName.startsWith('META-INF/') && !vmName.endsWith('module-info')) {
            action.call(vmName, bytes)
        }
    }

    private byte[] read(File root, String entry) {
        if (root.directory) {
            File classFile = new File(root, entry)
            return classFile.file ? classFile.bytes : null
        }
        ZipFile jar = jar(root)
        ZipEntry zipEntry = jar?.getEntry(entry)
        zipEntry == null ? null : jar.getInputStream(zipEntry).withCloseable { InputStream input -> input.bytes }
    }

    private ZipFile jar(File file) {
        if (!jars.containsKey(file)) {
            ZipFile opened = null
            if (file.file) {
                try {
                    opened = new ZipFile(file)
                } catch (IOException ignored) {
                    // not a jar: nothing on the classpath to find there
                }
            }
            jars.put(file, opened)
        }
        jars.get(file)
    }
}
