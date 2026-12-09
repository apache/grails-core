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

import groovy.transform.CompileStatic

import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.compile.AbstractCompile

import grails.plugins.metadata.PluginDefinition
import grails.util.Environment
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter

/**
 * Reconciles compiler-written plugin descriptors ({@code META-INF/grails/plugins.imports} and
 * {@code META-INF/grails/plugins/<name>/plugin.properties}) after incremental compilation.
 *
 * <p>When the only change is a deleted plugin or artefact source file that nothing else depends on,
 * Gradle's incremental Groovy compiler deletes the {@code .class} file and returns without invoking
 * {@code groovyc}, so {@code PluginDescriptorTransformation} never runs. This action detects any
 * missing class listed in a generated descriptor and reconciles the descriptors from the remaining
 * classes on disk, removing stale artefact entries, plugin directories, and {@code plugins.imports}
 * when the last plugin is gone.</p>
 *
 * <p>On ordinary incremental builds where every listed class still exists, this action performs only
 * file-existence checks and avoids rescanning bytecode.</p>
 *
 * @since 9.0
 */
@CompileStatic
class ReconcilePluginDescriptors implements Action<Task> {

    private static final String REGISTERED = 'grailsReconcilePluginDescriptors'
    private static final List<String> CONFIG_FILE_NAMES = ['plugin.yml', 'plugin.groovy']

    private final Provider<Directory> destinationDirectory
    private final Provider<String> pluginVersion
    private final File configDirectory

    ReconcilePluginDescriptors(Provider<Directory> destinationDirectory, Provider<String> pluginVersion, File configDirectory) {
        this.destinationDirectory = destinationDirectory
        this.pluginVersion = pluginVersion
        this.configDirectory = configDirectory
    }

    static void register(AbstractCompile task, Provider<String> pluginVersion, File configDirectory) {
        if (task.extensions.extraProperties.has(REGISTERED)) {
            return
        }
        task.extensions.extraProperties.set(REGISTERED, true)
        task.doLast(new ReconcilePluginDescriptors(task.destinationDirectory, pluginVersion, configDirectory))
    }

    @Override
    void execute(Task task) {
        File classesDir = destinationDirectory.get().asFile
        File importsFile = new File(classesDir, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)
        if (!importsFile.isFile()) {
            return
        }
        List<String> lines = importsFile.readLines('UTF-8')
        if (!lines || lines.first() != PluginDescriptorWriter.GENERATED_HEADER) {
            return
        }
        List<String> pluginNames = lines.drop(1).collect { it.trim() }.findAll()
        if (!hasStaleEntries(classesDir, pluginNames)) {
            return
        }

        String version = pluginVersion?.orNull?.trim() ?: null
        String grailsVersion = Environment.grailsVersion
        String defaultGrailsVersion = grailsVersion ? '>=' + grailsVersion : null
        List<PluginDefinition> definitions = PluginDescriptorWriter.scan(Collections.singleton(classesDir))
                .definitions(version, grailsVersion, defaultGrailsVersion)
        List<File> configFiles = configDirectory != null
                ? CONFIG_FILE_NAMES.collect { String name -> new File(configDirectory, name) }
                : List.<File>of()
        List<String> keptNames = definitions
                ? PluginDescriptorWriter.writeDescriptors(definitions, configFiles, classesDir)
                : List.<String>of()

        for (String previousName : pluginNames) {
            if (previousName ==~ /[A-Za-z0-9][A-Za-z0-9._-]*/ && !previousName.contains('..') && !keptNames.contains(previousName)) {
                new File(classesDir, PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + previousName).deleteDir()
            }
        }
        if (!keptNames) {
            Files.deleteIfExists(importsFile.toPath())
        }
    }

    private static boolean hasStaleEntries(File classesDir, List<String> pluginNames) {
        if (pluginNames.isEmpty()) {
            return true
        }
        for (String name : pluginNames) {
            String prefix = PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + name + '/'
            File descriptorFile = new File(classesDir, prefix + PluginDescriptorWriter.PLUGIN_JSON_FILE)
            if (!descriptorFile.isFile()) {
                descriptorFile = new File(classesDir, prefix + PluginDescriptorWriter.PLUGIN_PROPERTIES_FILE)
            }
            if (!descriptorFile.isFile()) {
                return true
            }
            PluginDefinition definition
            try {
                definition = descriptorFile.withReader('UTF-8') { Reader reader ->
                    PluginDefinition.read(name, reader)
                }
            }
            catch (IOException | IllegalArgumentException ignored) {
                return true
            }
            if (!classFileExists(classesDir, definition.pluginClass)) {
                return true
            }
            for (List<String> artefactClasses : definition.artefactsByType.values()) {
                for (String artefactClass : artefactClasses) {
                    if (!classFileExists(classesDir, artefactClass)) {
                        return true
                    }
                }
            }
        }
        false
    }

    private static boolean classFileExists(File classesDir, String className) {
        new File(classesDir, className.replace('.' as char, '/' as char) + '.class').isFile()
    }
}
