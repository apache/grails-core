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
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter

/**
 * Reconciles compiler-written plugin descriptors ({@code META-INF/grails/plugins.imports} and
 * {@code META-INF/grails/plugins/<name>/plugin.json}) after incremental compilation.
 *
 * <p>When the only change is a deleted plugin or artefact source file that nothing else depends on,
 * Gradle's incremental Groovy compiler deletes the {@code .class} file and returns without invoking
 * {@code groovyc}, so {@code PluginDescriptorTransformation} never runs. This action removes what is
 * gone from the descriptors the compiler wrote: the artefacts without a class file, the plugins
 * without one, and {@code plugins.imports} when the last plugin is gone.</p>
 *
 * <p>It only removes. Everything else in a descriptor (the plugin version, the resolved version ranges,
 * the configuration files beside it) stays as the compiler wrote it, because the build cannot derive it
 * again: the Grails version a plugin is compiled against is the one on its compile class path, not the
 * one of this Gradle plugin. Nothing else can be out of date either, since a compilation that runs
 * {@code groovyc} writes the descriptors itself.</p>
 *
 * <p>On ordinary builds where every listed class still exists, this action performs only file-existence
 * checks and writes nothing.</p>
 *
 * @since 10.0
 */
@CompileStatic
class ReconcilePluginDescriptors implements Action<Task> {

    private static final String REGISTERED = 'grailsReconcilePluginDescriptors'

    private final Provider<Directory> destinationDirectory

    ReconcilePluginDescriptors(Provider<Directory> destinationDirectory) {
        this.destinationDirectory = destinationDirectory
    }

    static void register(AbstractCompile task) {
        if (task.extensions.extraProperties.has(REGISTERED)) {
            return
        }
        task.extensions.extraProperties.set(REGISTERED, true)
        task.doLast(new ReconcilePluginDescriptors(task.destinationDirectory))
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

        boolean stale = false
        List<PluginDefinition> kept = []
        List<File> gone = []
        for (String pluginName : lines.drop(1).collect { String line -> line.trim() }.findAll()) {
            File pluginDir = new File(classesDir, PluginDescriptorWriter.PLUGIN_DESCRIPTORS_PREFIX + pluginName)
            PluginDefinition.Builder published = new File(pluginDir, PluginDescriptorWriter.PLUGIN_JSON_FILE)
                    .withReader('UTF-8') { Reader reader -> PluginDefinition.readBuilder(pluginName, reader) }
            Map<String, List<String>> present = published.artefactsByType.collectEntries { String type, List<String> names ->
                [(type): names.findAll { String name -> classFileExists(classesDir, name) }]
            }
            stale |= present != published.artefactsByType
            published.artefactsByType = present
            // building checks the name and the class, and nothing is deleted until every descriptor has been read
            PluginDefinition definition = published.build()
            if (classFileExists(classesDir, definition.pluginClass)) {
                kept.add(definition)
            }
            else {
                gone.add(pluginDir)
            }
        }

        gone.each { File pluginDir -> pluginDir.deleteDir() }
        if (!kept) {
            Files.delete(importsFile.toPath())
        }
        else if (stale || gone) {
            PluginDescriptorWriter.writeDescriptors(kept, List.<File>of(), classesDir)
        }
    }

    private static boolean classFileExists(File classesDir, String className) {
        new File(classesDir, className.replace('.' as char, '/' as char) + '.class').isFile()
    }
}
