/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.grails.gradle.plugin.i18n

import grails.plugins.metadata.PluginDefinition
import grails.util.GrailsNameUtils
import groovy.transform.CompileStatic

import org.gradle.api.DefaultTask
import org.gradle.api.InvalidUserDataException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Writes the message-bundle descriptor an artifact contributes to Spring Boot's message source.
 *
 * <p>Grails applications and plugins both ship their bundles at the root of their jar, so at runtime
 * the only way to find them used to be a {@code classpath*:*.properties} scan. That scan is what
 * GraalVM native images cannot do, and it also costs start-up time on the JVM. Recording the answer
 * at build time removes the scan: the descriptor is read back through an exact-name
 * {@code ClassLoader.getResources} lookup, which works in a native image and needs no wildcard
 * resource metadata.</p>
 *
 * <p>The generated {@code META-INF/grails/i18n.properties} is an internal build format, never
 * hand-authored:</p>
 *
 * <pre><code>format.version=1
 * artifact.type=plugin
 * artifact.name=spring-security-core
 * artifact.version=8.0.0
 * basenames=spring-security-core,spring-security-core-validation
 * locales=de,fr</code></pre>
 *
 * <p>The file-name interpretation itself lives in {@link I18nBundleIndex}, which also documents the
 * base-name/locale convention and how to override it.</p>
 *
 * @since 8.0
 */
@DisableCachingByDefault(because = 'Writing a handful of lines is cheaper than a build-cache round trip')
@CompileStatic
abstract class GenerateI18nDescriptorTask extends DefaultTask {

    /** Path of the generated descriptor within the artifact. */
    static final String DESCRIPTOR_PATH = 'META-INF/grails/i18n.properties'

    /** Directory prefix for per-plugin descriptors when a module ships bundles for multiple plugins. */
    static final String PLUGIN_DESCRIPTORS_PREFIX = 'META-INF/grails/plugins/'

    /** File name for per-plugin i18n descriptors under {@link #PLUGIN_DESCRIPTORS_PREFIX}. */
    static final String PLUGIN_DESCRIPTOR_FILE = 'i18n.properties'

    /** Descriptor format version, so a future reader can reject an artifact it does not understand. */
    static final String FORMAT_VERSION = '1'

    /** {@code artifact.type} for an application. */
    static final String TYPE_APPLICATION = 'application'

    /** {@code artifact.type} for a plugin. */
    static final String TYPE_PLUGIN = 'plugin'

    /**
     * The bundle sources, normally {@code grails-app/i18n}.
     *
     * <p>Only the file <em>names</em> matter, never the contents — {@code native2ascii} and the
     * {@code EscapeUnicode} filter rewrite bundle contents but leave names alone, so this task reads
     * the sources directly and never has to wait for, or read back, the processed resources.</p>
     */
    @InputFiles
    @SkipWhenEmpty
    @IgnoreEmptyDirectories
    @PathSensitive(PathSensitivity.NAME_ONLY)
    abstract DirectoryProperty getBundleDirectory()

    /** Either {@link #TYPE_APPLICATION} or {@link #TYPE_PLUGIN}. */
    @Input
    abstract Property<String> getArtifactType()

    /**
     * The application or plugin name; for a plugin it also constrains the permitted base names. A plugin's
     * name is the one in {@link #getPluginImports()} when the compiler wrote one, and this otherwise.
     */
    @Input
    abstract Property<String> getArtifactName()

    /**
     * The {@code META-INF/grails/plugins.imports} the compiler wrote beside a plugin's classes. The plugin's
     * name is declared in code, by {@code @GrailsPluginDescriptor}, so it is read from there.
     *
     * @since 10.0
     */
    @InputFiles
    @Optional
    @PathSensitive(PathSensitivity.NONE)
    abstract ConfigurableFileCollection getPluginImports()

    /** The artifact version, recorded for diagnostics only — it plays no part in ordering. */
    @Input
    @Optional
    abstract Property<String> getArtifactVersion()

    /** Base names declared through {@code grails { i18n { basenames } }}. */
    @Input
    abstract ListProperty<String> getDeclaredBasenames()

    /** Directory contributed to {@code processResources}; holds {@link #DESCRIPTOR_PATH}. */
    @OutputDirectory
    abstract DirectoryProperty getOutputDirectory()

    @TaskAction
    void generate() {
        List<String> fileNames = []
        bundleDirectory.get().asFile.listFiles()?.each { File file ->
            if (file.file && file.name.endsWith(I18nBundleIndex.PROPERTIES_SUFFIX)) {
                fileNames << file.name
            }
        }

        I18nBundleIndex index = I18nBundleIndex.from(fileNames, declaredBasenames.get())
        File outDir = outputDirectory.get().asFile
        clearGeneratedDescriptors(outDir)

        if (index.empty) {
            return
        }

        String type = artifactType.get()
        if (type != TYPE_PLUGIN) {
            writeDescriptor(new File(outDir, DESCRIPTOR_PATH), type, artifactName.get(), index)
            return
        }

        List<String> declaredPlugins = declaredPluginNames()
        List<String> allowedPlugins = declaredPlugins ?: [artifactName.get()]
        Map<String, String> ownerByBasename = resolveBundleOwners(index.basenames, allowedPlugins)
        Map<String, List<String>> filesByOwner = groupFilesByOwner(fileNames, index.basenames, ownerByBasename)

        if (filesByOwner.size() == 1) {
            String owner = filesByOwner.keySet().first()
            writeDescriptor(new File(outDir, DESCRIPTOR_PATH), type, owner, index)
            return
        }

        filesByOwner.each { String owner, List<String> ownerFiles ->
            I18nBundleIndex ownerIndex = I18nBundleIndex.from(ownerFiles, declaredBasenames.get())
            String normalizedOwner = PluginDefinition.normalizePluginName(owner)
            File pluginDescriptor = new File(outDir, "${PLUGIN_DESCRIPTORS_PREFIX}${normalizedOwner}/${PLUGIN_DESCRIPTOR_FILE}")
            writeDescriptor(pluginDescriptor, type, owner, ownerIndex)
        }
    }

    private void writeDescriptor(File descriptor, String type, String name, I18nBundleIndex index) {
        descriptor.parentFile.mkdirs()
        StringBuilder text = new StringBuilder()
        text << '# Generated by the Grails Gradle plugin. Do not edit.\n'
        text << "format.version=${FORMAT_VERSION}\n"
        text << "artifact.type=${type}\n"
        text << "artifact.name=${name}\n"
        if (artifactVersion.present && artifactVersion.get()) {
            text << "artifact.version=${artifactVersion.get()}\n"
        }
        text << "basenames=${index.basenames.join(',')}\n"
        text << "locales=${index.locales.join(',')}\n"
        descriptor.setText(text.toString(), 'UTF-8')
    }

    private static void clearGeneratedDescriptors(File outDir) {
        File single = new File(outDir, DESCRIPTOR_PATH)
        if (single.exists()) {
            single.delete()
        }
        File pluginsDir = new File(outDir, PLUGIN_DESCRIPTORS_PREFIX)
        if (pluginsDir.isDirectory()) {
            pluginsDir.listFiles()?.each { File child ->
                if (child.isDirectory()) {
                    File pluginDescriptor = new File(child, PLUGIN_DESCRIPTOR_FILE)
                    if (pluginDescriptor.exists()) {
                        pluginDescriptor.delete()
                    }
                    deleteIfEmpty(child)
                }
            }
            deleteIfEmpty(pluginsDir)
        }
        deleteIfEmpty(single.parentFile)
    }

    private static void deleteIfEmpty(File dir) {
        if (dir != null && dir.isDirectory()) {
            File[] children = dir.listFiles()
            if (children != null && children.length == 0) {
                dir.delete()
            }
        }
    }

    private List<String> declaredPluginNames() {
        Set<String> names = new LinkedHashSet<>()
        pluginImports.files.findAll { File file -> file.isFile() }
                .sort { File a, File b -> a.path <=> b.path }
                .each { File file ->
                    file.readLines('UTF-8').each { String line ->
                        int commentIdx = line.indexOf('#')
                        String trimmed = (commentIdx >= 0 ? line.substring(0, commentIdx) : line).trim()
                        if (trimmed) {
                            names.add(GrailsNameUtils.getScriptName(trimmed))
                        }
                    }
                }
        names.toList()
    }

    /**
     * Associates every plugin base name with its owning declared plugin ({@code <plugin-name>} or
     * {@code <plugin-name>-*}, longest match first) and rejects any bundle outside every declared
     * plugin's namespace.
     *
     * <p>Spring Boot's {@code ResourceBundleMessageSource} resolves a base name to the first matching
     * resource on the classpath, so two plugins sharing a base name would shadow one another instead
     * of both contributing. Plugin names are already unique within an application, so namespacing
     * base names on the plugin name makes collisions impossible while still allowing a plugin to ship
     * several logical bundles.</p>
     */
    private static Map<String, String> resolveBundleOwners(List<String> basenames, List<String> pluginNames) {
        Map<String, String> ownerByBasename = new LinkedHashMap<>()
        List<String> offenders = []
        for (String base : basenames) {
            String owner = pluginNames.findAll { String pluginName ->
                base == pluginName || base.startsWith(pluginName + '-')
            }.max { String pluginName -> pluginName.length() }
            if (owner != null) {
                ownerByBasename.put(base, owner)
            }
            else {
                offenders.add(base)
            }
        }
        if (offenders) {
            if (pluginNames.size() == 1) {
                String pluginName = pluginNames.first()
                throw new InvalidUserDataException("""\
Plugin '${pluginName}' ships message bundles outside its own namespace: \
${offenders.collect { "'${it}${I18nBundleIndex.PROPERTIES_SUFFIX}'" }.join(', ')}.
A plugin's base names must be '${pluginName}' or '${pluginName}-*' so they cannot collide with an \
application's bundles or another plugin's. Spring resolves a base name to the first match on the \
classpath, so a colliding bundle is silently shadowed rather than merged.
Rename '${offenders.first()}${I18nBundleIndex.PROPERTIES_SUFFIX}' to \
'${pluginName}${I18nBundleIndex.PROPERTIES_SUFFIX}', or to \
'${pluginName}-<name>${I18nBundleIndex.PROPERTIES_SUFFIX}' if the plugin ships more than one bundle. \
Locale variants follow the base name, so '${pluginName}_fr${I18nBundleIndex.PROPERTIES_SUFFIX}'.
${I18nBundleIndex.UPGRADE_REFERENCE}""")
            }
            String namespaces = pluginNames.collect { "'${it}' / '${it}-*'" }.join(', ')
            throw new InvalidUserDataException("""\
Plugins [${pluginNames.join(', ')}] ship message bundles outside their declared namespaces: \
${offenders.collect { "'${it}${I18nBundleIndex.PROPERTIES_SUFFIX}'" }.join(', ')}.
Each bundle's base name must match one of the module's declared plugins (${namespaces}) so it \
cannot collide with an application's bundles or another plugin's.
${I18nBundleIndex.UPGRADE_REFERENCE}""")
        }
        ownerByBasename
    }

    private static Map<String, List<String>> groupFilesByOwner(
            List<String> fileNames,
            List<String> basenames,
            Map<String, String> ownerByBasename) {
        Map<String, List<String>> filesByOwner = new TreeMap<>()
        for (String fileName : fileNames) {
            String stem = fileName.endsWith(I18nBundleIndex.PROPERTIES_SUFFIX) ?
                    fileName.substring(0, fileName.length() - I18nBundleIndex.PROPERTIES_SUFFIX.length()) : fileName
            String matchingBasename = basenames.findAll { String base ->
                stem == base || stem.startsWith(base + '_')
            }.max { String base -> base.length() }
            if (matchingBasename != null) {
                String owner = ownerByBasename.get(matchingBasename)
                if (owner != null) {
                    filesByOwner.computeIfAbsent(owner) { [] }.add(fileName)
                }
            }
        }
        filesByOwner
    }
}
