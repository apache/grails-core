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
package org.grails.boot.internal

import java.nio.charset.StandardCharsets

import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider

import groovy.transform.CompileStatic
import org.codehaus.groovy.control.CompilerConfiguration

import org.springframework.util.ClassUtils

/**
 * Helper for recompiling Java code at runtime
 *
 * @author Graeme Rocher
 * @since 3.0.3
 */
@CompileStatic
class JavaCompiler {

    static boolean isAvailable() {
        ClassUtils.isPresent('javax.tools.JavaCompiler', JavaCompiler.classLoader) &&
                ToolProvider.getSystemJavaCompiler() != null
    }

    static boolean recompile(CompilerConfiguration config, File... files) {
        if (!files) {
            return true
        }
        javax.tools.JavaCompiler compiler = ToolProvider.getSystemJavaCompiler()
        if (compiler == null) {
            return false
        }
        if (config.targetDirectory != null) {
            config.targetDirectory.mkdirs()
        }
        compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8).withCloseable { StandardJavaFileManager sfm ->
            List<String> options = buildOptions(config)
            javax.tools.JavaCompiler.CompilationTask compileTask = compiler.getTask(
                    null, sfm, null, options, null, sfm.getJavaFileObjects(files))
            Boolean.TRUE == compileTask.call()
        }
    }

    /**
     * Compiles Java source files and returns structured diagnostics instead of printing them to stderr.
     */
    static CompilationResult compile(CompilerConfiguration config, File... files) {
        if (!files) {
            return new CompilationResult(true, Collections.<Diagnostic<? extends JavaFileObject>>emptyList())
        }
        javax.tools.JavaCompiler compiler = ToolProvider.getSystemJavaCompiler()
        if (compiler == null) {
            return new CompilationResult(false, Collections.<Diagnostic<? extends JavaFileObject>>emptyList())
        }
        if (config.targetDirectory != null) {
            config.targetDirectory.mkdirs()
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>()
        compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8).withCloseable { StandardJavaFileManager sfm ->
            List<String> options = buildOptions(config)
            javax.tools.JavaCompiler.CompilationTask compileTask = compiler.getTask(
                    null, sfm, diagnostics, options, null, sfm.getJavaFileObjects(files))
            boolean ok = Boolean.TRUE == compileTask.call()
            new CompilationResult(ok, Collections.unmodifiableList(new ArrayList<>(diagnostics.diagnostics)))
        }
    }

    private static List<String> buildOptions(CompilerConfiguration config) {
        List<String> options = []
        if (config.targetDirectory != null) {
            options.add('-d')
            options.add(config.targetDirectory.absolutePath)
        }
        Set<String> classpathEntries = new LinkedHashSet<>()
        if (config.targetDirectory != null) {
            classpathEntries.add(config.targetDirectory.absolutePath)
        }
        if (config.classpath) {
            classpathEntries.addAll(config.classpath)
        }
        addClassLoaderEntries(Thread.currentThread().contextClassLoader, classpathEntries)
        String systemClasspath = System.getProperty('java.class.path')
        if (systemClasspath) {
            classpathEntries.add(systemClasspath)
        }
        if (classpathEntries) {
            options.add('-classpath')
            options.add(classpathEntries.join(File.pathSeparator))
        }
        options
    }

    private static void addClassLoaderEntries(ClassLoader loader, Set<String> classpathEntries) {
        for (ClassLoader current = loader; current != null; current = current.parent) {
            if (current instanceof URLClassLoader) {
                for (URL url : ((URLClassLoader) current).URLs) {
                    if (url != null && url.protocol == 'file') {
                        try {
                            classpathEntries.add(new File(url.toURI()).absolutePath)
                        }
                        catch (URISyntaxException | IllegalArgumentException ignored) {
                        }
                    }
                }
            }
        }
    }

    @CompileStatic
    static class CompilationResult {

        final boolean success
        final List<Diagnostic<? extends JavaFileObject>> diagnostics

        CompilationResult(boolean success, List<Diagnostic<? extends JavaFileObject>> diagnostics) {
            this.success = success
            this.diagnostics = diagnostics
        }
    }
}
