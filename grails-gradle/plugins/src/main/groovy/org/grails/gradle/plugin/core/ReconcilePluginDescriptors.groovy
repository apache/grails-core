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
package org.grails.gradle.plugin.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

import groovy.transform.CompileStatic

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.GroovySourceDirectorySet
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.compile.CompileOptions
import org.gradle.api.tasks.compile.GroovyCompile
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.process.CommandLineArgumentProvider

import grails.plugins.metadata.PluginDefinition
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter

/**
 * Reconciles compiler-written plugin descriptors ({@code META-INF/grails/plugins.imports} and
 * {@code META-INF/grails/plugins/<name>/plugin.json}) after incremental compilation.
 *
 * <p>In mixed source sets javac stages resolved declarations in its generated sources. The
 * Groovy task owns the single published index and applies package filters across both outputs.
 * Keep the compiler's version ranges even when a deletion runs no compiler.</p>
 *
 * @since 10.0
 */
@CompileStatic
class ReconcilePluginDescriptors implements Action<Task> {

    private final Provider<Directory> destinationDirectory
    private final Provider<Directory> javaClasses
    private final Provider<Directory> staged
    private final FileCollection sourceImports

    ReconcilePluginDescriptors(Provider<Directory> destinationDirectory, Provider<Directory> javaClasses = null,
                               Provider<Directory> staged = null, FileCollection sourceImports = null) {
        this.destinationDirectory = destinationDirectory
        this.javaClasses = javaClasses
        this.staged = staged
        this.sourceImports = sourceImports
    }

    static void register(Project project) {
        SourceSetContainer sets = project.extensions.getByType(SourceSetContainer)
        project.tasks.withType(JavaCompile).configureEach { JavaCompile task ->
            SourceSet source = sets.find { SourceSet candidate -> candidate.compileJavaTaskName == task.name }
            if (source == null) {
                return
            }
            GroovySourceDirectorySet groovy = source.extensions.findByType(GroovySourceDirectorySet)
            Provider<Boolean> mixed = groovy != null ? project.provider { !groovy.empty } : project.provider { false }
            FileCollection handAuthoredImports = autoConfigImportsFiles(project, source)
            task.options.compilerArgumentProviders.add(
                    new JavaPluginDescriptorOptions(mixed, handAuthoredImports, task.options))
        }
        project.tasks.withType(GroovyCompile).configureEach { GroovyCompile task ->
            SourceSet source = sets.find { SourceSet candidate -> candidate.getCompileTaskName('groovy') == task.name }
            if (source == null) {
                task.doLast(new ReconcilePluginDescriptors(task.destinationDirectory))
                return
            }
            def javac = project.tasks.named(source.compileJavaTaskName, JavaCompile)
            Provider<Directory> classes = javac.flatMap { JavaCompile c -> c.destinationDirectory }
            Provider<Directory> metadata = javac.flatMap { JavaCompile c -> c.options.generatedSourceOutputDirectory }
            FileCollection imports = autoConfigImportsFiles(project, source)
            task.inputs.files(classes, metadata, imports).withPropertyName('grailsPluginMetadata')
                    .withPathSensitivity(PathSensitivity.RELATIVE)
            task.doLast(new ReconcilePluginDescriptors(task.destinationDirectory, classes, metadata, imports))
        }
    }

    private static FileCollection autoConfigImportsFiles(Project project, SourceSet source) {
        Provider<Directory> buildDirectory = project.layout.buildDirectory
        project.files(project.provider {
            Path buildPath = buildDirectory.get().asFile.toPath().toAbsolutePath().normalize()
            source.resources.srcDirs
                    .findAll { File dir -> !dir.toPath().toAbsolutePath().normalize().startsWith(buildPath) }
                    .collect { File dir -> new File(dir, PluginDescriptorWriter.AUTO_CONFIG_IMPORTS_PATH) }
        })
    }

    @Override
    void execute(Task task) {
        File output = destinationDirectory.get().asFile
        File javaDir = javaClasses?.orNull?.asFile
        File stage = staged?.orNull?.asFile
        File index = new File(output, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)
        List<String> local = generatedNames(index)
        List<String> javaNames = stage ? generatedNames(new File(stage, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)) : []
        if (!local && !javaNames) {
            return
        }

        def scan = javaDir?.isDirectory() ? PluginDescriptorWriter.scan([output, javaDir] as Set<File>) : null
        List<PluginDefinition> kept = []
        List<File> gone = []
        boolean changed = false
        for (String name : (local + javaNames).toSorted().unique()) {
            File dir = new File(output, PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + name)
            File origin = javaNames.contains(name) ? new File(stage, PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + name) : dir
            PluginDefinition.Builder published = readDescriptor(origin, name)
            if (origin != dir && local.contains(name)) {
                String other = readDescriptor(dir, name).pluginClass
                if (other != published.pluginClass && classFileExists(output, other)) {
                    throw new IllegalArgumentException("Duplicate Grails plugin name '${name}' declared by ${other} and ${published.pluginClass}")
                }
            }
            if (!classFileExists(origin == dir ? output : javaDir, published.pluginClass)) {
                gone.add(dir)
                continue
            }
            Map<String, List<String>> present = scan != null ?
                    scan.includedArtefacts(published.basePackages, published.pluginExcludes) :
                    published.artefactsByType.collectEntries { String type, List<String> names ->
                        [(type): names.findAll { String className -> classFileExists(output, className) }]
                    }
            changed |= origin != dir || present != published.artefactsByType
            published.artefactsByType = present
            kept.add(published.build())
        }

        gone.each { File dir -> dir.deleteDir() }
        if (!kept) {
            Files.deleteIfExists(index.toPath())
        }
        else if (changed || gone) {
            PluginDescriptorWriter.writeDescriptors(kept, List.<File>of(), output)
            for (String name : javaNames) {
                String prefix = PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + name + '/'
                for (String config : PluginDescriptorWriter.PLUGIN_CONFIG_FILES) {
                    File from = new File(stage, prefix + config)
                    File target = new File(output, prefix + config)
                    if (from.isFile()) {
                        Files.copy(from.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                    else {
                        Files.deleteIfExists(target.toPath())
                    }
                }
            }
        }
        boolean hasSourceImports = sourceImports != null && sourceImports.files.any { File file -> file.isFile() }
        if (!hasSourceImports) {
            PluginDescriptorWriter.writeAutoConfigurationImports(kept, output)
        }
    }

    @CompileStatic
    private static final class JavaPluginDescriptorOptions implements CommandLineArgumentProvider {

        private final Provider<Boolean> mixed
        private final FileCollection autoConfigImports
        private final CompileOptions options

        JavaPluginDescriptorOptions(Provider<Boolean> mixed, FileCollection autoConfigImports, CompileOptions options) {
            this.mixed = mixed
            this.autoConfigImports = autoConfigImports
            this.options = options
        }

        @Input
        Provider<Boolean> getMixed() {
            mixed
        }

        @InputFiles
        @Optional
        @PathSensitive(PathSensitivity.RELATIVE)
        FileCollection getAutoConfigImports() {
            autoConfigImports
        }

        @Internal
        CompileOptions getOptions() {
            options
        }

        @Override
        Iterable<String> asArguments() {
            if (options.annotationProcessorPath == null || options.annotationProcessorPath.empty) {
                return List.<String>of()
            }
            if (mixed.get()) {
                return ['-Agrails.plugin.stageDescriptors=true']
            }
            List<String> existing = autoConfigImports.files
                    .findAll { File file -> file.isFile() }
                    .sort { File a, File b -> a.path <=> b.path }*.absolutePath
            if (existing) {
                return ["-Agrails.plugin.autoConfigImports=${existing.join(File.pathSeparator)}".toString()]
            }
            List.<String>of()
        }
    }

    private static List<String> generatedNames(File index) {
        List<String> lines = index.isFile() ? index.readLines('UTF-8') : []
        lines && lines.first() == PluginDescriptorWriter.GENERATED_HEADER ? lines.drop(1).findAll() : []
    }

    private static PluginDefinition.Builder readDescriptor(File dir, String name) {
        new File(dir, PluginDescriptorWriter.PLUGIN_JSON_FILE).withReader('UTF-8') { Reader reader ->
            PluginDefinition.readBuilder(name, reader)
        }
    }

    private static boolean classFileExists(File classesDir, String className) {
        new File(classesDir, className.replace('.' as char, '/' as char) + '.class').isFile()
    }
}
