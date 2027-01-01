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
package org.apache.grails.core.plugins

import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

import ch.qos.logback.classic.Level
import spock.lang.Specification
import spock.lang.Unroll

import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment

import grails.plugins.exceptions.PluginException
import grails.plugins.metadata.PluginDefinition
import org.apache.grails.core.plugins.filters.ExcludingPluginFilter
import org.apache.grails.core.plugins.filters.IncludingPluginFilter
import org.apache.grails.core.testing.support.LogCapture

class PluginDiscoverySpec extends Specification {

    private static File writePluginDescriptor(File root, String name, String jsonContent) {
        File imports = new File(root, PluginUtils.PLUGINS_IMPORTS_PATH)
        imports.parentFile.mkdirs()
        imports.append("${name}\n")

        File descriptor = new File(root, PluginUtils.getPluginDescriptorPath(name))
        descriptor.parentFile.mkdirs()
        descriptor.setText(jsonContent.stripIndent(), 'UTF-8')
        descriptor
    }

    def 'finds plugin descriptors on the classpath and includes their resources'() {
        when: 'plugin descriptor resources are scanned from the current context class loader'
        def descriptors = PluginUtils.scanPluginDescriptorResources(
                Thread.currentThread().contextClassLoader
        )

        then: 'the core plugin descriptor is among them'
        descriptors.values().any { it.pluginName == 'core' && it.pluginClass == 'org.grails.plugins.CoreGrailsPlugin' }

        and: 'each descriptor is a resource that exists'
        descriptors.keySet().every { it.exists() }
    }

    def 'returns no plugin descriptors when the class loader has no plugins.imports resources'() {
        given: 'a class loader with no Grails plugin descriptors'
        def emptyClassLoader = new URLClassLoader([] as URL[], (ClassLoader) null)

        when: 'plugin descriptor resources are scanned'
        def descriptors = PluginUtils.scanPluginDescriptorResources(emptyClassLoader)

        then: 'no descriptors are found'
        descriptors.isEmpty()
    }

    def 'captures the plugin class and provided class names grouped by artefact type from plugin.json'() {
        given: 'a plugin.json descriptor with class and grouped artefact entries'
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'test', '''
            {
                "schemaVersion": 1,
                "name": "test",
                "version": "1.0.0",
                "class": "com.example.TestGrailsPlugin",
                "artefacts": {
                    "Domain": ["com.example.MyDomainClass"],
                    "Service": ["com.example.MyService"]
                }
            }
        ''')
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when: 'plugin descriptor resources are scanned'
        def descriptors = PluginUtils.scanPluginDescriptorResources(classLoader)

        then: 'the descriptor captures the plugin class and artefact classes without including the plugin class as an artefact'
        descriptors.size() == 1
        with(descriptors.values().first()) {
            pluginName == 'test'
            pluginVersion == '1.0.0'
            pluginClass == 'com.example.TestGrailsPlugin'
            providedClasses == ['com.example.MyDomainClass', 'com.example.MyService']
            artefactsByType == [
                    Domain : ['com.example.MyDomainClass'],
                    Service: ['com.example.MyService']
            ]
        }
        descriptors.keySet().first().exists()

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'fails on a plugin descriptor with an unsupported schemaVersion'() {
        given: 'a descriptor with an unsupported schema version'
        def badDir = File.createTempDir()
        writePluginDescriptor(badDir, 'future', '''
            {
                "schemaVersion": 99,
                "name": "future",
                "version": "1.0.0",
                "class": "com.example.FutureGrailsPlugin"
            }
        ''')
        def classLoader = new URLClassLoader([badDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when: 'plugin descriptor resources are scanned'
        PluginUtils.scanPluginDescriptorResources(classLoader)

        then: 'the broken descriptor fails discovery, naming the format'
        def e = thrown(PluginException)
        e.message.contains('Unsupported plugin descriptor format 99')

        cleanup:
        classLoader?.close()
        badDir.deleteDir()
    }

    def 'fails on a plugin descriptor that names no plugin class'() {
        given: 'a classless descriptor, which a starter plugin used to be'
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'starterMetrics', '''
            {
                "schemaVersion": 1,
                "name": "starterMetrics",
                "version": "2.1.0"
            }
        ''')
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0')

        then:
        def e = thrown(PluginException)
        e.message.contains('starterMetrics')
        e.message.contains('names no plugin class')

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'fails, naming the jar, on a plugin built for an earlier Grails instead of leaving it out'() {
        given: 'a jar described only by the grails-plugin.xml of Grails 9 or earlier, beside a Grails 10 plugin'
        def tempDir = File.createTempDir()
        File earlierJar = new File(tempDir, 'asset-pipeline-grails-5.2.3.jar')
        new JarOutputStream(new FileOutputStream(earlierJar)).withCloseable { jar ->
            jar.putNextEntry(new ZipEntry('META-INF/grails-plugin.xml'))
            jar << '<plugin name="asset-pipeline" version="5.2.3"/>'.getBytes('UTF-8')
            jar.closeEntry()
        }
        File current = new File(tempDir, 'current')
        writePluginDescriptor(current, 'current', '{"schemaVersion":1,"name":"current","class":"com.example.CurrentGrailsPlugin"}\n')
        def classLoader = new URLClassLoader([current, earlierJar]*.toURI()*.toURL() as URL[], (ClassLoader) null)

        when:
        new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0')

        then:
        def e = thrown(PluginException)
        e.message.contains('built for an earlier Grails')
        e.message.contains('asset-pipeline-grails-5.2.3.jar')
        e.message.contains('Use a version of each plugin built for this Grails, or remove the dependency on it.')
        !e.message.contains('current/')

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'a grails-plugin.xml beside a plugins.imports does not stop discovery'() {
        given: 'a class path root with both, such as a jar built for Grails 10 that still carries the old file'
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'both', '{"schemaVersion":1,"name":"both","class":"com.example.AbsentGrailsPlugin"}\n')
        new File(tempDir, 'META-INF/grails-plugin.xml').text = '<plugin name="both"/>'
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0')

        then: 'discovery reads the Grails 10 descriptor, and fails only on its absent class'
        def e = thrown(PluginException)
        !e.message.contains('earlier Grails')
        e.message.contains('cannot be loaded')

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'fails on a plugin descriptor whose plugin class is not on the class path'() {
        given:
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'absent', '{"schemaVersion":1,"name":"absent","version":"1.0","class":"com.example.AbsentGrailsPlugin"}\n')
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0')

        then:
        def e = thrown(PluginException)
        e.message.contains('com.example.AbsentGrailsPlugin')
        e.message.contains('cannot be loaded')

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'fails on a plugin descriptor whose class is not a grails.plugins.Plugin'() {
        given: 'a descriptor naming a class that does not extend Plugin'
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'notAPlugin', '{"schemaVersion":1,"name":"notAPlugin","version":"1.0","class":"java.lang.String"}\n')
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], PluginDiscoverySpec.classLoader)

        when:
        new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0')

        then:
        def e = thrown(PluginException)
        e.message.contains('notAPlugin')
        e.message.contains('java.lang.String')

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'fails on a plugins.imports entry #entry that is not a valid plugin name'() {
        given: 'a plugins.imports file containing an invalid entry'
        def tempDir = File.createTempDir()
        def imports = new File(tempDir, PluginUtils.PLUGINS_IMPORTS_PATH)
        imports.parentFile.mkdirs()
        imports.text = "validPlugin\n${entry}\n"
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when: 'plugin descriptors are scanned'
        PluginUtils.scanPluginDescriptorResources(classLoader)

        then: 'the entry is rejected rather than resolved against the class path'
        def e = thrown(PluginException)
        e.message.contains("Invalid Grails plugin name [${entry}]")

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()

        where:
        entry << ['../evil', 'foo/bar', 'a..b']
    }

    def 'fails on a plugins.imports entry that has no descriptor'() {
        given:
        def tempDir = File.createTempDir()
        def imports = new File(tempDir, PluginUtils.PLUGINS_IMPORTS_PATH)
        imports.parentFile.mkdirs()
        imports.text = 'listedOnly\n'
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when:
        PluginUtils.scanPluginDescriptorResources(classLoader)

        then:
        def e = thrown(PluginException)
        e.message.contains('[listedOnly]')
        e.message.contains(PluginUtils.getPluginDescriptorPath('listedOnly'))

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'path helper methods reject invalid plugin names and config file names'() {
        expect:
        !PluginUtils.isValidPluginName('../evil')
        !PluginUtils.isValidPluginName('foo/bar')
        !PluginUtils.isValidPluginName('a..b')
        !PluginUtils.isValidPluginName('   ')
        PluginUtils.isValidPluginName('spring-security-core')

        when:
        PluginUtils.getPluginDescriptorPath('../evil')
        then:
        thrown(IllegalArgumentException)

        when:
        PluginUtils.getPluginConfigPath('validPlugin', '../secret.yml')
        then:
        thrown(IllegalArgumentException)

        when:
        PluginUtils.getPluginViewsPath('foo/bar')
        then:
        thrown(IllegalArgumentException)
    }

    def 'defaults empty dependsOn version to wildcard and normalizes observe entries of a classpath descriptor'() {
        given: 'a descriptor with an empty dependsOn version and hyphenated observe entries'
        def gcl = new GroovyClassLoader()
        gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class EdgeMetaGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'edgeMeta', '''
            {
                "schemaVersion": 1,
                "name": "edgeMeta",
                "version": "1.0.0",
                "class": "EdgeMetaGrailsPlugin",
                "grailsVersion": "10.0.0 > *",
                "dependsOn": {
                    "core": ""
                },
                "observe": ["spring-security-core", "*", " "]
            }
        ''')
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], gcl)

        when: 'classpath plugins are discovered'
        def plugin = new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0').find { it.name == 'edgeMeta' }

        then: 'empty dependsOn defaults to * and observe normalizes names while preserving *'
        plugin != null
        plugin.getDependentVersion('core') == '*'
        plugin.observedPluginNames as List == ['springSecurityCore', '*']

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'sanitizes blank dependsOn names and normalizes observe entries declared by the annotation'() {
        given: 'a plugin class registered directly whose annotation has edge-case entries'
        def pluginClass = new GroovyClassLoader().parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(
                    name = 'edge-annotated',
                    dependsOn = [':1.0', ' :2.0', 'i18n'],
                    observe = ['spring-security-core', '*', ' ']
            )
            class EdgeAnnotatedDescriptor extends grails.plugins.Plugin { }
        ''')

        when: 'metadata is extracted from the annotation'
        def metadata = PluginUtils.createPluginInfo(pluginClass)

        then: 'blank dependsOn names are ignored, a bare dependency defaults to *, and observe is normalized'
        metadata.name == 'edgeAnnotated'
        metadata.dependsOnNames as List == ['i18n']
        metadata.getDependentVersion('i18n') == '*'
        metadata.observedPluginNames as List == ['springSecurityCore', '*']
    }

    def 'a classpath plugin is described by its descriptor, not by its annotation'() {
        given: 'a plugin class whose annotation and descriptor disagree'
        def gcl = new GroovyClassLoader()
        def pluginClass = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['fromAnnotation'])
            class DescribedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def definition = PluginDefinition.fromJson('described', '''
            {
                "schemaVersion": 1,
                "name": "described",
                "version": "1.0.0",
                "grailsVersion": "10.0.0 > *",
                "class": "DescribedGrailsPlugin",
                "after": ["fromDescriptor"]
            }
        '''.stripIndent())

        when:
        def metadata = PluginUtils.createPluginInfo(pluginClass, definition, null)

        then: 'the compiled descriptor is the single source of the metadata'
        metadata.pluginVersion == '1.0.0'
        metadata.grailsVersionRange == '10.0.0 > *'
        metadata.afterNames as List == ['fromDescriptor']
    }

    def 'a plugin with a descriptor for another class is rejected'() {
        given:
        def pluginClass = new GroovyClassLoader().parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class MismatchedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def definition = new PluginDefinition.Builder(pluginName: 'mismatched', pluginClass: 'com.example.OtherGrailsPlugin').build()

        when:
        PluginUtils.createPluginInfo(pluginClass, definition, null)

        then:
        def e = thrown(PluginException)
        e.message.contains('com.example.OtherGrailsPlugin')
        e.message.contains('MismatchedGrailsPlugin')
    }

    def 'loads namespaced plugin.groovy and fails when both plugin.yml and plugin.groovy exist'() {
        given: 'a plugin with namespaced plugin.groovy, in the class path root of its class'
        def groovyDir = File.createTempDir()
        writePluginDescriptor(groovyDir, 'groovyConfigured',
                '{"schemaVersion":1,"name":"groovyConfigured","version":"1.0.0","class":"GroovyConfiguredGrailsPlugin"}\n')
        new File(groovyDir, PluginUtils.getPluginConfigPath('groovyConfigured', PluginUtils.PLUGIN_GROOVY_CONFIG)).text = 'starter.flag = true\n'
        def groovyLoader = new GroovyClassLoader(new URLClassLoader([groovyDir.toURI().toURL()] as URL[], PluginDiscoverySpec.classLoader))
        groovyLoader.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class GroovyConfiguredGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        and: 'a plugin with both plugin.yml and plugin.groovy'
        def bothDir = File.createTempDir()
        writePluginDescriptor(bothDir, 'clashConfigured',
                '{"schemaVersion":1,"name":"clashConfigured","version":"1.0.0","class":"ClashConfiguredGrailsPlugin"}\n')
        new File(bothDir, PluginUtils.getPluginConfigPath('clashConfigured', PluginUtils.PLUGIN_YML_CONFIG)).text = 'starter:\n  flag: true\n'
        new File(bothDir, PluginUtils.getPluginConfigPath('clashConfigured', PluginUtils.PLUGIN_GROOVY_CONFIG)).text = 'starter.flag = true\n'
        def bothLoader = new GroovyClassLoader(new URLClassLoader([bothDir.toURI().toURL()] as URL[], PluginDiscoverySpec.classLoader))
        bothLoader.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class ClashConfiguredGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        when: 'the plugin.groovy plugin is discovered'
        def plugin = new ClasspathPluginFinder().findClasspathPlugins(groovyLoader, '9.0.0').find { it.name == 'groovyConfigured' }

        then: 'its namespaced plugin.groovy config resource is returned'
        plugin.configResource != null
        plugin.configResource.filename == 'plugin.groovy'
        plugin.configResource.inputStream.text == 'starter.flag = true\n'

        when: 'configuration is read directly for a plugin with both config files'
        PluginUtils.readPluginConfiguration('clashConfigured', bothLoader)

        then: 'reading it fails, naming the plugin'
        def e = thrown(PluginException)
        e.message.contains('clashConfigured')

        when: 'the misconfigured plugin is found on the class path'
        new ClasspathPluginFinder().findClasspathPlugins(bothLoader, '9.0.0')

        then: 'classpath discovery fails too, rather than skipping it'
        thrown(PluginException)

        cleanup:
        groovyLoader?.close()
        bothLoader?.close()
        groovyDir.deleteDir()
        bothDir.deleteDir()
    }

    def 'registers a classpath plugin under its descriptor name and resolves config under that name'() {
        given: 'a plugin class whose annotation declares the logical name bar, with its descriptor and plugin.yml'
        def tempDir = File.createTempDir()
        writePluginDescriptor(tempDir, 'bar', '''
            {
                "schemaVersion": 1,
                "name": "bar",
                "version": "1.0.0",
                "class": "com.example.RenamedSourceGrailsPlugin"
            }
        ''')
        new File(tempDir, PluginUtils.getPluginConfigPath('bar', PluginUtils.PLUGIN_YML_CONFIG)).text = 'bar:\n  enabled: true\n'
        def classLoader = new GroovyClassLoader(new URLClassLoader([tempDir.toURI().toURL()] as URL[], PluginDiscoverySpec.classLoader))
        classLoader.parseClass('''
            package com.example
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'bar')
            class RenamedSourceGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        when: 'classpath plugins are discovered'
        def plugins = new ClasspathPluginFinder().findClasspathPlugins(classLoader, '9.0.0')

        then: 'the plugin registers under the declared name and finds its namespaced plugin.yml'
        def barPlugin = plugins.find { it.pluginClass?.name == 'com.example.RenamedSourceGrailsPlugin' }
        barPlugin != null
        barPlugin.name == 'bar'
        plugins.every { it.name != 'renamedSource' }
        barPlugin.configResource != null
        barPlugin.configResource.inputStream.text.contains('enabled: true')

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'ignores comments and blank lines in plugins.imports'() {
        given: 'a plugins.imports index containing comments and blank lines'
        def tempDir = File.createTempDir()
        def imports = new File(tempDir, PluginUtils.PLUGINS_IMPORTS_PATH)
        imports.parentFile.mkdirs()
        imports.text = '''
            # Generated by Grails
            alpha # inline comment

            beta-starter
        '''.stripIndent()
        def alphaDesc = new File(tempDir, PluginUtils.getPluginDescriptorPath('alpha'))
        alphaDesc.parentFile.mkdirs()
        alphaDesc.text = '{"schemaVersion":1,"name":"alpha","version":"1.0","class":"com.example.AlphaGrailsPlugin"}\n'
        def betaDesc = new File(tempDir, PluginUtils.getPluginDescriptorPath('betaStarter'))
        betaDesc.parentFile.mkdirs()
        betaDesc.text = '{"schemaVersion":1,"name":"betaStarter","version":"1.0","class":"com.example.BetaStarterGrailsPlugin"}\n'
        def classLoader = new URLClassLoader([tempDir.toURI().toURL()] as URL[], (ClassLoader) null)

        when: 'plugin descriptors are scanned'
        def descriptors = PluginUtils.scanPluginDescriptorResources(classLoader)

        then: 'both descriptors are discovered with normalized logical names'
        descriptors.values()*.pluginName == ['alpha', 'betaStarter']
        descriptors.values()*.pluginClass == ['com.example.AlphaGrailsPlugin', 'com.example.BetaStarterGrailsPlugin']

        cleanup:
        classLoader?.close()
        tempDir.deleteDir()
    }

    def 'extracts metadata directly from @GrailsPluginDescriptor without instantiating the class'() {
        given: 'an annotated plugin class whose constructor throws'
        def pluginClass = new GroovyClassLoader().parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(
                    name = 'annotated-plugin',
                    grailsVersion = '9.0.0 > *',
                    after = ['core', 'spring-security-core'],
                    before = ['controllers'],
                    dependsOn = ['i18n:9.0.0 > *'],
                    evict = ['legacy-plugin'],
                    observe = ['services']
            )
            class AnnotatedNonInstantiableDescriptor extends grails.plugins.Plugin {
                AnnotatedNonInstantiableDescriptor() {
                    throw new AssertionError('Constructor must not be invoked when reading @GrailsPluginDescriptor metadata')
                }
            }
        ''')

        when: 'metadata is extracted'
        def metadata = PluginUtils.createPluginInfo(pluginClass)

        then: 'all metadata is extracted from the annotation without calling the constructor'
        metadata.name == 'annotatedPlugin'
        metadata.grailsVersionRange == '9.0.0 > *'
        metadata.afterNames as List == ['core', 'springSecurityCore']
        metadata.beforeNames as List == ['controllers']
        metadata.dependsOnNames as List == ['i18n']
        metadata.getDependentVersion('i18n') == '9.0.0 > *'
        metadata.evictions as List == ['legacyPlugin']
        metadata.observedPluginNames as List == ['services']

        and: 'a class registered directly without a descriptor on its class path has no version'
        metadata.pluginVersion == null
    }

    def 'a plugin class registered directly uses its compiled descriptor from the class path'() {
        given:
        def root = File.createTempDir()
        PluginClassFixtures.compileVersioned(root.toPath(), '4.5.6', 'VersionedProbeGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['other:${plugin.version}'])
            class VersionedProbeGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def loader = PluginClassFixtures.loaderOver(root.toPath())
        def pluginClass = loader.loadClass('VersionedProbeGrailsPlugin')

        when:
        def definition = PluginUtils.definitionOf(pluginClass)

        then: 'the version is the descriptor\'s, and ${plugin.version} resolves to it'
        definition.pluginVersion == '4.5.6'
        definition.dependsOn == [other: '4.5.6']

        cleanup:
        loader?.close()
        root.deleteDir()
    }

    def 'a ${plugin.version} dependency of a plugin without a known version accepts any version'() {
        given:
        def pluginClass = new GroovyClassLoader().parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['other:${plugin.version}'])
            class UnversionedProbeGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        expect:
        PluginUtils.definitionOf(pluginClass).dependsOn == [other: '*']
    }

    def 'resolves ${grails.version} in dependsOn and grailsVersion, falling back when unknown'() {
        when: 'a definition is built with a known Grails version'
        def resolved = PluginDefinition.fromDeclaration(
                'com.example.ThirdPartyGrailsPlugin',
                [
                        grailsVersion: '${grails.version} > 10.0',
                        dependsOn    : ['core:${grails.version} > *', 'self:${plugin.version}']
                ],
                '5.3.0',
                '9.0.0',
                '9.0.0 > *',
                [:]
        )

        then: '${grails.version} and ${plugin.version} both expand independently'
        resolved.pluginVersion == '5.3.0'
        resolved.grailsVersionRange == '9.0.0 > 10.0'
        resolved.dependsOn == [core: '9.0.0 > *', self: '5.3.0']

        when: 'a definition is built without a known Grails version'
        def unknown = PluginDefinition.fromDeclaration(
                'com.example.ThirdPartyGrailsPlugin',
                [
                        grailsVersion: '${grails.version} > 10.0',
                        dependsOn    : ['core:${grails.version} > *']
                ],
                '5.3.0',
                null,
                null,
                [:]
        )

        then: 'unknown ${grails.version} falls back to unrestricted grailsVersion and wildcard dependency'
        unknown.grailsVersionRange == null
        unknown.dependsOn == [core: '*']
    }

    def 'a class that is not a plugin is rejected: #description'() {
        when:
        PluginUtils.definitionOf(new GroovyClassLoader().parseClass(source))

        then:
        def e = thrown(PluginException)
        e.message.contains('is not a Grails plugin')

        where:
        description                                  | source
        'a *GrailsPlugin class that is not a Plugin' | 'class NamedOnlyGrailsPlugin { }'
        'a Plugin without the annotation'            | 'class UnannotatedGrailsPlugin extends grails.plugins.Plugin { }'
        'an abstract annotated Plugin'               | '@grails.plugins.metadata.GrailsPluginDescriptor abstract class AbstractGrailsPlugin extends grails.plugins.Plugin { }'
    }

    @Unroll
    def "derives logical plugin name '#expectedName' from plugin class #className"() {
        given:
        def pluginClass = new GroovyClassLoader().parseClass(
                "@grails.plugins.metadata.GrailsPluginDescriptor${annotation} class ${className} extends grails.plugins.Plugin { }")

        expect: 'the logical plugin name follows the class name, or the name @GrailsPluginDescriptor declares'
        PluginUtils.getLogicalPluginName(pluginClass) == expectedName
        PluginUtils.definitionOf(pluginClass).pluginName == expectedName

        where:
        className                            | annotation                   || expectedName
        'DiscoveryTestCoreGrailsPlugin'      | ''                           || 'discoveryTestCore'
        'DiscoveryTestSimpleGrailsPlugin'    | ''                           || 'discoveryTestSimple'
        'DiscoveryTestABCGrailsPlugin'       | ''                           || 'discoveryTestABC'
        'DiscoveryNoSuffix'                  | ''                           || 'discoveryNoSuffix'
        'AnnotatedNameDescriptor'            | "(name = 'annotated-plugin')" || 'annotatedPlugin'
    }

    def 'treats discovered plugins with the same name as equal'() {
        given: 'two plugins that differ in every field except the name'
        def loader = new GroovyClassLoader()
        def first = loader.parseClass('package a; class TestGrailsPlugin extends grails.plugins.Plugin { }')
        def second = loader.parseClass('package b; class TestGrailsPlugin extends grails.plugins.Plugin { }')
        def info1 = new PluginInfo(new PluginDefinition.Builder(pluginName: 'test', pluginClass: 'a.TestGrailsPlugin', pluginVersion: '1.0', after: ['a']).build(), first, null, null)
        def info2 = new PluginInfo(new PluginDefinition.Builder(pluginName: 'test', pluginClass: 'b.TestGrailsPlugin', pluginVersion: '2.0', dependsOn: [dep: '1.0'], observe: ['other']).build(), second, null, null)

        expect: 'equality is based on name only, not other attributes'
        info1 == info2
        info1.hashCode() == info2.hashCode()
    }

    def 'treats discovered plugins with different names as distinct, and names them in their string form'() {
        given:
        def loader = new GroovyClassLoader()
        def alpha = loader.parseClass('class AlphaGrailsPlugin extends grails.plugins.Plugin { }')
        def beta = loader.parseClass('class BetaGrailsPlugin extends grails.plugins.Plugin { }')
        def info1 = new PluginInfo(new PluginDefinition.Builder(pluginName: 'alpha', pluginClass: 'AlphaGrailsPlugin', pluginVersion: '1.0').build(), alpha, null, null)
        def info2 = new PluginInfo(new PluginDefinition.Builder(pluginName: 'beta', pluginClass: 'BetaGrailsPlugin', pluginVersion: '1.0').build(), beta, null, null)

        expect:
        info1 != info2
        info1.toString() == 'PluginInfo[name=alpha, class=AlphaGrailsPlugin]'
    }

    def 'exposes the expected plugin utility constants'() {
        expect: 'the plugin utility constants keep their documented values'
        with(PluginUtils) {
            PLUGINS_IMPORTS_PATH == 'META-INF/grails/plugins.imports'
            PLUGIN_DESCRIPTORS_PREFIX == 'META-INF/grails/plugins/'
            PLUGIN_JSON_FILE == 'plugin.json'
            PLUGIN_VIEWS_FILE == 'views.properties'
            PLUGIN_YML_CONFIG == 'plugin.yml'
            PLUGIN_GROOVY_CONFIG == 'plugin.groovy'
            DEFAULT_CONFIG_IGNORE_LIST == ['dataSource', 'hibernate']
            getPluginDescriptorPath('spring-security-core') == 'META-INF/grails/plugins/springSecurityCore/plugin.json'
            getPluginConfigPath('spring-security-core', 'plugin.yml') == 'META-INF/grails/plugins/springSecurityCore/plugin.yml'
            getPluginViewsPath('spring-security-core') == 'META-INF/grails/plugins/springSecurityCore/views.properties'
        }
    }

    def 'two different plugin classes with one name report both origins'() {
        given:
        def gcl = new GroovyClassLoader()
        ['First', 'Second'].each {
            gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(name = 'conflictingId') class ${it}ConflictGrailsPlugin extends grails.plugins.Plugin { }")
        }
        def roots = ['First', 'Second'].collect {
            def dir = File.createTempDir()
            writePluginDescriptor(dir, 'conflictingId', """{"schemaVersion":1,"name":"conflictingId","version":"1","class":"${it}ConflictGrailsPlugin"}\n""")
            dir
        }
        def loader = new URLClassLoader(roots*.toURI()*.toURL() as URL[], gcl)

        when:
        new ClasspathPluginFinder().findClasspathPlugins(loader, '9.0.0')

        then:
        def error = thrown(PluginException)
        roots.every { error.message.contains(it.name) }
        error.message.contains('conflictingId')

        cleanup:
        loader?.close()
        roots*.deleteDir()
    }

    def 'a plugin class declared in multiple classpath descriptors is registered only once'() {
        given: 'a plugin class compiled by a Groovy class loader'
        def gcl = new GroovyClassLoader()
        gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class DuplicateDescriptorProbeGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        and: 'two classpath roots each declaring the same plugin class'
        def tempDirs = (1..2).collect { index ->
            def tempDir = File.createTempDir()
            writePluginDescriptor(tempDir, 'duplicateDescriptorProbe', '''
                {
                    "schemaVersion": 1,
                    "name": "duplicateDescriptorProbe",
                    "version": "1.0.0",
                    "class": "DuplicateDescriptorProbeGrailsPlugin"
                }
            ''')
            tempDir
        }
        def classLoader = new URLClassLoader(tempDirs*.toURI()*.toURL() as URL[], gcl)

        and: 'the discovery resolves plugins from the thread context class loader'
        def originalContextClassLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = classLoader
        def discovery = new DefaultPluginDiscovery()

        when:
        discovery.init(new StandardEnvironment())

        then: 'the plugin is registered under its name'
        discovery.hasPlugin('duplicateDescriptorProbe')

        and: 'only one registration appears in the load order'
        discovery.pluginsInTopologicalOrder.count { it.name == 'duplicateDescriptorProbe' } == 1

        cleanup:
        Thread.currentThread().contextClassLoader = originalContextClassLoader
        classLoader?.close()
        tempDirs*.deleteDir()
    }

    def 'a plugin class supplied more than once is registered only once and skipping is logged at WARN'() {
        given: 'a discovery bean supplied the same plugin class twice'
        def pluginClass = new GroovyClassLoader().parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class RepeatedProbeGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def discovery = new DefaultPluginDiscovery([pluginClass, pluginClass] as Class<?>[]).tap {
            loadPluginsFromClasspath = false
        }

        and: 'configure a logback appender to capture log messages'
        def logCapture = new LogCapture(DefaultPluginDiscovery)

        when:
        discovery.init(new StandardEnvironment())

        then: 'only one registration appears in the load order'
        with(discovery) {
            hasPlugin('repeatedProbe')
            pluginsInTopologicalOrder.count { it.name == 'repeatedProbe' } == 1
        }

        and: 'the skipped duplicate is reported at WARN'
        def duplicateWarnings = logCapture.events.findAll {
            it.level == Level.WARN &&
            it.formattedMessage.contains('repeatedProbe') &&
            it.formattedMessage.contains('already registered')
        }
        duplicateWarnings.size() == 1

        cleanup:
        logCapture.close()
    }

    def 'a class supplied to discovery that is not a plugin fails discovery'() {
        given:
        def notAPlugin = new GroovyClassLoader().parseClass('class LegacyShapedGrailsPlugin { def version = "1.0" }')
        def discovery = new DefaultPluginDiscovery([notAPlugin] as Class<?>[]).tap {
            loadPluginsFromClasspath = false
        }

        when:
        discovery.init(new StandardEnvironment())

        then:
        def e = thrown(PluginException)
        e.message.contains('LegacyShapedGrailsPlugin')
        e.message.contains('is not a Grails plugin')
    }

    def 'a dependency of unknown version does not meet a required version range'() {
        given: 'two plugins registered directly, without descriptors, so neither has a version'
        def gcl = new GroovyClassLoader()
        def dependencyClass = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class UnknownVersionDependencyGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def dependentClass = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['unknownVersionDependency:2.0.0 > *'])
            class NeedsVersionedDependencyGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def discovery = new DefaultPluginDiscovery([dependentClass, dependencyClass] as Class<?>[]).tap {
            loadPluginsFromClasspath = false
        }

        when:
        discovery.init(new StandardEnvironment())

        then: 'the range cannot be checked, so the application does not start, and the message says why'
        def e = thrown(PluginException)
        e.message.contains('Grails plug-in [needsVersionedDependency] cannot be loaded')
        e.message.contains('dependency [unknownVersionDependency] has no version, so the required version [2.0.0 > *] cannot be checked')
    }

    def 'a dependency of unknown version meets a dependency declared by name alone, or against an unknown own version'() {
        given: 'plugins registered directly, without descriptors, so none has a version'
        def gcl = new GroovyClassLoader()
        def dependencyClass = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class UnversionedBaseGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def byNameClass = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['unversionedBase'])
            class ByNameGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def ownVersionClass = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['unversionedBase:${plugin.version}'])
            class OwnVersionGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def discovery = new DefaultPluginDiscovery([byNameClass, ownVersionClass, dependencyClass] as Class<?>[]).tap {
            loadPluginsFromClasspath = false
        }

        when:
        discovery.init(new StandardEnvironment())

        then: 'no range was written to check, so both load, after the plugin they depend on'
        discovery.pluginsInTopologicalOrder*.name == ['unversionedBase', 'byName', 'ownVersion']
    }

    def 'stops discovery with one exception naming every missing or incompatible plugin dependency'() {
        given: 'a discovery bean with one available and one unresolved plugin, versioned by their descriptors'
        def root = File.createTempDir()
        def depDir = new File(root, 'available')
        def unresolvedDir = new File(root, 'unresolved')
        PluginClassFixtures.compileVersioned(depDir.toPath(), '1.0.0', 'AvailableDependencyGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class AvailableDependencyGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        PluginClassFixtures.compileVersioned(unresolvedDir.toPath(), '4.0.0', 'UnresolvedDependenciesGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['missingDependency:1.0.0', 'availableDependency:2.0.0'])
            class UnresolvedDependenciesGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def loader = PluginClassFixtures.loaderOver(depDir.toPath(), unresolvedDir.toPath())
        def availableDependencyClass = loader.loadClass('AvailableDependencyGrailsPlugin')
        def unresolvedDependenciesClass = loader.loadClass('UnresolvedDependenciesGrailsPlugin')
        def discovery = directDiscovery(availableDependencyClass, unresolvedDependenciesClass)

        when: 'the public discovery API initializes the plugin set'
        discovery.init(new StandardEnvironment())

        then: 'the application cannot start: one exception identifies the plugin and every unresolved dependency'
        def e = thrown(PluginException)
        e.message.contains('Grails plug-in [unresolvedDependencies] with version [4.0.0] cannot be loaded')
        e.message.contains('dependency [missingDependency] with required version [1.0.0] is missing')
        e.message.contains('dependency [availableDependency] has version [1.0.0] but requires [2.0.0]')

        when: 'the discovery is asked for its plugins afterwards'
        discovery.pluginsInTopologicalOrder

        then: 'it is not left initialized with a partial plugin set'
        thrown(IllegalStateException)

        cleanup:
        loader?.close()
        root.deleteDir()
    }

    def 'names every plugin that cannot be loaded, reporting a dependency that failed to load as failed rather than missing'() {
        given: 'a plugin whose only dependency itself fails to load due to a genuinely missing dependency, versioned by their descriptors'
        def root = File.createTempDir()
        PluginClassFixtures.compileVersioned(root.toPath(), '1.0.0', 'FailingDependencyGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['reallyMissing:1.0.0'])
            class FailingDependencyGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        PluginClassFixtures.compileVersioned(root.toPath(), '1.0.0', 'DependentOnFailedGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['failingDependency:1.0.0'])
            class DependentOnFailedGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def loader = PluginClassFixtures.loaderOver(root.toPath())
        def failingDependencyClass = loader.loadClass('FailingDependencyGrailsPlugin')
        def dependentClass = loader.loadClass('DependentOnFailedGrailsPlugin')
        def discovery = directDiscovery(failingDependencyClass, dependentClass)

        when:
        discovery.init(new StandardEnvironment())

        then: 'one exception names both plugins, one line each'
        def e = thrown(PluginException)
        def lines = e.message.readLines()
        lines.size() == 3

        and: 'the missing root cause is reported as missing'
        def rootCause = lines.find { it.contains('[failingDependency] with version [1.0.0] cannot be loaded') }
        rootCause.contains('dependency [reallyMissing] with required version [1.0.0] is missing')

        and: 'the plugin depending on the failed plugin reports it as failed, not missing'
        def dependent = lines.find { it.contains('[dependentOnFailed]') }
        dependent.contains('dependency [failingDependency] with required version [1.0.0] failed to load')
        !dependent.contains('is missing')

        cleanup:
        loader?.close()
        root.deleteDir()
    }

    def 'reports a dependency with the wrong version that cannot load itself either by the version that was found, whatever order the plugins are found in'() {
        given: 'a plugin that requires a newer version of a dependency which is itself still waiting on a missing plugin'
        def root = File.createTempDir()
        PluginClassFixtures.compileVersioned(root.toPath(), '1.0.0', 'NeedsNewerPendingGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['pendingDependency:2.0.0'])
            class NeedsNewerPendingGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        PluginClassFixtures.compileVersioned(root.toPath(), '1.0.0', 'PendingDependencyGrailsPlugin.groovy', '''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['reallyMissing:1.0.0'])
            class PendingDependencyGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def loader = PluginClassFixtures.loaderOver(root.toPath())
        def dependentClass = loader.loadClass('NeedsNewerPendingGrailsPlugin')
        def pendingDependencyClass = loader.loadClass('PendingDependencyGrailsPlugin')

        and:
        def discovery = directDiscovery(classes(dependentClass, pendingDependencyClass) as List<Class<?>>)

        when:
        discovery.init(new StandardEnvironment())

        then: 'both plugins are named'
        def e = thrown(PluginException)
        e.message.contains('Grails plug-in [pendingDependency] with version [1.0.0] cannot be loaded: ' +
                'dependency [reallyMissing] with required version [1.0.0] is missing')

        and: 'the dependent plugin reports the version it found'
        def dependent = e.message.readLines().find { it.contains('[needsNewerPending]') }
        dependent.contains('dependency [pendingDependency] has version [1.0.0] but requires [2.0.0]')
        !dependent.contains('is missing')

        cleanup:
        loader?.close()
        root.deleteDir()

        where:
        classes << [{ Class a, Class b -> [a, b] }, { Class a, Class b -> [b, a] }]
    }

    def 'a dependency excluded by grails.plugin.excludes stops discovery, naming the dependent to exclude too'() {
        given: 'a dependency and its dependent'
        def classes = dependencyAndDependent('ExcludedDependency', 'KeptDependent', '')
        def environment = new StandardEnvironment()
        environment.propertySources.addFirst(new MapPropertySource('test', ['grails.plugin.excludes': 'excludedDependency']))

        when: 'only the dependency is excluded'
        directDiscovery(classes).init(environment)

        then: 'the dependent is not dropped silently: the application cannot start'
        def e = thrown(PluginException)
        e.message.contains('Grails plug-in [keptDependent] cannot be loaded: dependency ' +
                '[excludedDependency] is left out by the plugin filter (grails.plugin.excludes or grails.plugin.includes); ' +
                'leave out [keptDependent] too')
    }

    def 'excluding a dependency together with its dependents leaves both out'() {
        given:
        def classes = dependencyAndDependent('ExcludedTogether', 'ExcludedWithIt', '')
        def discovery = directDiscovery(classes).tap {
            pluginFilter = new ExcludingPluginFilter('excludedTogether', 'excludedWithIt')
        }

        when:
        discovery.init(new StandardEnvironment())

        then:
        discovery.pluginsInTopologicalOrder.empty
    }

    def 'including a plugin includes its dependencies, so a test application that names a few plugins starts'() {
        given: 'a dependency, a dependent of it, and an unrelated plugin'
        def gcl = new GroovyClassLoader()
        def classes = dependencyAndDependent('IncludedDependency', 'IncludedDependent', '', gcl) +
                gcl.parseClass('@grails.plugins.metadata.GrailsPluginDescriptor class UnrelatedGrailsPlugin extends grails.plugins.Plugin { }')
        def discovery = directDiscovery(classes).tap {
            pluginFilter = new IncludingPluginFilter('includedDependent')
        }

        when: 'only the dependent is named'
        discovery.init(new StandardEnvironment())

        then: 'its dependency is included with it, and loaded first'
        discovery.pluginsInTopologicalOrder*.name == ['includedDependency', 'includedDependent']
    }

    def 'including a plugin includes providers of its required capabilities and their transitive dependencies'() {
        given: 'a consumer requiring a capability whose provider depends on a base plugin, plus an unrelated plugin'
        def gcl = new GroovyClassLoader()
        def base = gcl.parseClass('@grails.plugins.metadata.GrailsPluginDescriptor class CatalogBaseGrailsPlugin extends grails.plugins.Plugin { }')
        def provider = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['catalog'], dependsOn = ['catalogBase'])
            class CatalogProviderGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def consumer = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['catalog'])
            class CatalogConsumerGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def unrelated = gcl.parseClass('@grails.plugins.metadata.GrailsPluginDescriptor class CatalogUnrelatedGrailsPlugin extends grails.plugins.Plugin { }')
        def discovery = directDiscovery(consumer, unrelated, provider, base).tap {
            pluginFilter = new IncludingPluginFilter('catalogConsumer')
        }

        when: 'only the consumer is included'
        discovery.init(new StandardEnvironment())

        then: 'the capability provider and its dependency are included in topological order, while unrelated is dropped'
        discovery.pluginsInTopologicalOrder*.name == ['catalogBase', 'catalogProvider', 'catalogConsumer']
    }

    def 'including a consumer together with one capability provider does not pull in alternative providers'() {
        given: 'two providers of the same capability and a consumer requiring it'
        def gcl = new GroovyClassLoader()
        def providerA = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['catalog'])
            class PrimaryCatalogGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def providerB = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['catalog'])
            class SecondaryCatalogGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def consumer = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['catalog'])
            class SelectiveConsumerGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def discovery = directDiscovery(consumer, providerA, providerB).tap {
            pluginFilter = new IncludingPluginFilter('selectiveConsumer', 'primaryCatalog')
        }

        when: 'the consumer and primary provider are explicitly included'
        discovery.init(new StandardEnvironment())

        then: 'only the explicitly selected provider is loaded alongside the consumer'
        discovery.pluginsInTopologicalOrder*.name == ['primaryCatalog', 'selectiveConsumer']
    }

    def 'including a plugin whose dependency is not on the class path reports the dependency as missing'() {
        given:
        def dependent = new GroovyClassLoader().parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['absent'])
            class IncludedWithoutDependencyGrailsPlugin extends grails.plugins.Plugin { }
        ''')
        def discovery = directDiscovery(dependent).tap {
            pluginFilter = new IncludingPluginFilter('includedWithoutDependency')
        }

        when:
        discovery.init(new StandardEnvironment())

        then:
        def e = thrown(PluginException)
        e.message.contains('dependency [absent] with required version [*] is missing')
    }

    def 'a dependency left out by @ConditionalOnGrailsEnv stops discovery'() {
        given: 'a dependency that excludes the current environment via @ConditionalOnGrailsEnv'
        def current = grails.util.Environment.current.name
        def gcl = new GroovyClassLoader()
        def dependency = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.compiler.beans.ConditionalOnGrailsEnv(exclude = ['${current}'])
            class OtherEnvironmentDependencyGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def dependent = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['otherEnvironmentDependency'])
            class EnvironmentDependentGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        when:
        directDiscovery(dependency, dependent).init(new StandardEnvironment())

        then: 'the dependent cannot be loaded, and the message explains why'
        def e = thrown(PluginException)
        e.message.contains('Grails plug-in [environmentDependent] cannot be loaded')
        e.message.contains('otherEnvironmentDependency')
        e.message.contains('@Conditional')
    }

    def 'a plugin left out of the current environment with its dependency loads neither, and is not reported'() {
        given: 'a dependency and a dependent that both exclude the current environment'
        def current = grails.util.Environment.current.name
        def gcl = new GroovyClassLoader()
        def dependency = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor
            @grails.compiler.beans.ConditionalOnGrailsEnv(exclude = ['${current}'])
            class SkippedDependencyGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def dependent = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['skippedDependency'])
            @grails.compiler.beans.ConditionalOnGrailsEnv(exclude = ['${current}'])
            class SkippedDependentGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def discovery = directDiscovery(dependent, dependency)

        when:
        discovery.init(new StandardEnvironment())

        then:
        discovery.pluginsInTopologicalOrder.empty
    }

    def 'a plugin depending on an evicted plugin still loads after its active replacement regardless of registration order'() {
        given: 'a plugin, a dependent of it, and a replacement whose name sorts after the dependent'
        def gcl = new GroovyClassLoader()
        def legacy = gcl.parseClass('@grails.plugins.metadata.GrailsPluginDescriptor class LegacyGrailsPlugin extends grails.plugins.Plugin { }')
        def dependent = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['legacy'])
            class DependentGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def replacement = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(evict = ['legacy'])
            class ZeeReplacementGrailsPlugin extends grails.plugins.Plugin { }
        """)

        when: 'discovered in all registration orders'
        def orders = [
                [dependent, legacy, replacement],
                [replacement, legacy, dependent],
                [legacy, dependent, replacement]
        ].collect { List<Class<?>> input ->
            def discovery = directDiscovery(input)
            discovery.init(new StandardEnvironment())
            assert !discovery.hasPlugin('legacy')
            discovery.pluginsInTopologicalOrder*.name
        }

        then: 'the active replacement consistently precedes its dependent in topological order'
        orders == [['zeeReplacement', 'dependent']] * 3
    }

    def 'when multiple active plugins evict the same dependency, a dependent is ordered after all of them'() {
        given: 'two active replacements both evicting legacy and a dependent whose name sorts before both'
        def gcl = new GroovyClassLoader()
        def legacy = gcl.parseClass('@grails.plugins.metadata.GrailsPluginDescriptor class MultiLegacyGrailsPlugin extends grails.plugins.Plugin { }')
        def dependent = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['multiLegacy'])
            class AlphaMultiDependentGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def replacementOne = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(evict = ['multiLegacy'])
            class MiddleReplacementGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def replacementTwo = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(evict = ['multiLegacy'])
            class ZetaReplacementGrailsPlugin extends grails.plugins.Plugin { }
        """)
        def discovery = directDiscovery(dependent, legacy, replacementTwo, replacementOne)

        when:
        discovery.init(new StandardEnvironment())

        then:
        discovery.pluginsInTopologicalOrder*.name == ['middleReplacement', 'zetaReplacement', 'alphaMultiDependent']
        !discovery.hasPlugin('multiLegacy')
    }

    def 'discovery puts the plugins in one order, a plugin after the plugins it depends on and those its after names'() {
        given: 'plugins found in an order their declarations contradict'
        def gcl = new GroovyClassLoader()
        def classes = [
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(after = ['orderedMiddle']) class OrderedAaaGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['orderedFirst']) class OrderedMiddleGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(before = ['orderedFirst']) class OrderedZzzGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor class OrderedFirstGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor class OrderedFreeGrailsPlugin extends grails.plugins.Plugin { }")
        ] as List<Class<?>>

        when:
        def orders = [classes, classes.reverse()].collect { List<Class<?>> found ->
            directDiscovery(found).tap { init(new StandardEnvironment()) }.pluginsInTopologicalOrder*.name
        }

        then: 'the order follows the declarations, and the plugin names where they leave it open'
        orders == [['orderedFree', 'orderedZzz', 'orderedFirst', 'orderedMiddle', 'orderedAaa']] * 2
    }

    def 'a circular plugin order stops discovery with a message naming the circle'() {
        given:
        def gcl = new GroovyClassLoader()
        def discovery = directDiscovery(
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['circleTwo']) class CircleOneGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(after = ['circleOne']) class CircleTwoGrailsPlugin extends grails.plugins.Plugin { }"))

        when:
        discovery.init(new StandardEnvironment())

        then:
        PluginException e = thrown()
        e.message.contains('circular')
        e.message.contains('circleOne comes after circleTwo')
        e.message.contains('circleTwo comes after circleOne')

        when: 'nothing is left half initialized'
        discovery.pluginsInTopologicalOrder

        then:
        thrown(IllegalStateException)
    }

    def 'the observers of a plugin come in plugin order, and finding them changes nothing'() {
        given:
        def gcl = new GroovyClassLoader()
        def discovery = directDiscovery(
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(observe = ['*']) class WatchAllGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(observe = ['watched']) class WatchOneGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(before = ['watchOne']) class WatchedGrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(observe = ['watched'], before = ['watchAll']) class WatchEarlyGrailsPlugin extends grails.plugins.Plugin { }"))
        discovery.init(new StandardEnvironment())
        def watched = discovery.findPlugin('watched')

        when:
        def first = discovery.findPluginObservers(watched)*.name
        def second = discovery.findPluginObservers(watched)*.name

        then:
        first == ['watchEarly', 'watchAll', 'watchOne']
        second == first
        discovery.findPluginObservers(discovery.findPlugin('watchOne'))*.name == ['watchAll']
        discovery.findPluginObservers(discovery.findPlugin('watchAll')).empty
    }

    def 'enforces grailsVersion compatibility during discovery and allows opt-out via property'() {
        given: 'a plugin requiring a future Grails major version'
        def gcl = new GroovyClassLoader()
        def futurePlugin = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(grailsVersion = '>=99.0.0 <100.0.0')
            class FutureVersionGrailsPlugin extends grails.plugins.Plugin { }
        ''')

        when: 'discovery runs normally'
        directDiscovery(futurePlugin).init(new StandardEnvironment())

        then: 'discovery fails with a clear incompatibility error naming the plugin and range'
        def e = thrown(PluginException)
        e.message.contains('futureVersion')
        e.message.contains('>=99.0.0 <100.0.0')

        when: 'discovery runs with grails.plugin.ignoreVersionMismatch=true'
        def env = new StandardEnvironment()
        env.propertySources.addFirst(new MapPropertySource('test', ['grails.plugin.ignoreVersionMismatch': 'true']))
        def allowed = directDiscovery(futurePlugin)
        allowed.init(env)

        then: 'the plugin loads when mismatch enforcement is explicitly disabled'
        allowed.pluginsInTopologicalOrder*.name == ['futureVersion']

        when: 'the incompatible plugin is excluded via grails.plugin.excludes'
        def excludedEnv = new StandardEnvironment()
        excludedEnv.propertySources.addFirst(new MapPropertySource('test', ['grails.plugin.excludes': 'futureVersion']))
        def excluded = directDiscovery(futurePlugin)
        excluded.init(excludedEnv)

        then: 'an inactive incompatible plugin does not stop startup'
        excluded.pluginsInTopologicalOrder.empty

        cleanup:
        gcl.close()
    }

    def 'rejects a malformed operator constraint in a plugin descriptor for both direct and classpath discovery'() {
        given: 'a provider compiled at 10.5.0 and a dependent declaring a typo constraint >=>10.9.0'
        def root = File.createTempDir()
        def previousVersion = System.getProperty(grails.util.BuildSettings.PLUGIN_VERSION)
        System.setProperty(grails.util.BuildSettings.PLUGIN_VERSION, '10.5.0')
        try {
            PluginClassFixtures.compile(root.toPath(), 'RangeProviderGrailsPlugin.groovy', '''
                package rangeprobe
                @grails.plugins.metadata.GrailsPluginDescriptor
                class RangeProviderGrailsPlugin extends grails.plugins.Plugin { }
            ''')
            PluginClassFixtures.compile(root.toPath(), 'RangeDependentGrailsPlugin.groovy', '''
                package rangeprobe
                @grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['rangeProvider:>=>10.9.0'])
                class RangeDependentGrailsPlugin extends grails.plugins.Plugin { }
            ''')
        } finally {
            if (previousVersion == null) {
                System.clearProperty(grails.util.BuildSettings.PLUGIN_VERSION)
            } else {
                System.setProperty(grails.util.BuildSettings.PLUGIN_VERSION, previousVersion)
            }
        }
        def loader = PluginClassFixtures.loaderOver(root.toPath())
        def providerClass = loader.loadClass('rangeprobe.RangeProviderGrailsPlugin')
        def dependentClass = loader.loadClass('rangeprobe.RangeDependentGrailsPlugin')

        when: 'registered directly'
        directDiscovery(providerClass, dependentClass).init(new StandardEnvironment())

        then: 'discovery rejects the malformed version constraint rather than admitting 10.5.0'
        def directFailure = thrown(PluginException)
        directFailure.message.contains('dependency [rangeProvider] has version [10.5.0] but requires [>=>10.9.0]')

        when: 'discovered from the classpath'
        def previousLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        try {
            new DefaultPluginDiscovery().tap {
                pluginFilter = new IncludingPluginFilter('rangeDependent')
            }.init(new StandardEnvironment())
        } finally {
            Thread.currentThread().contextClassLoader = previousLoader
        }

        then: 'classpath discovery also rejects the malformed version constraint'
        def classpathFailure = thrown(PluginException)
        classpathFailure.message.contains('dependency [rangeProvider] has version [10.5.0] but requires [>=>10.9.0]')

        cleanup:
        loader?.close()
        root.deleteDir()
    }

    private static DefaultPluginDiscovery directDiscovery(Class<?>... pluginClasses) {
        new DefaultPluginDiscovery(pluginClasses).tap {
            loadPluginsFromClasspath = false
        }
    }

    private static DefaultPluginDiscovery directDiscovery(List<Class<?>> pluginClasses) {
        directDiscovery(pluginClasses as Class<?>[])
    }

    /**
     * A plugin named after {@code dependency} and one named after {@code dependent} that depends on it, the
     * dependency declaring the given extra descriptor attributes.
     */
    private static List<Class<?>> dependencyAndDependent(String dependency, String dependent, String dependencyAttributes,
                                                     GroovyClassLoader gcl = new GroovyClassLoader()) {
        String dependencyName = dependency.uncapitalize()
        [
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(${dependencyAttributes}) " +
                        "class ${dependency}GrailsPlugin extends grails.plugins.Plugin { }"),
                gcl.parseClass("@grails.plugins.metadata.GrailsPluginDescriptor(dependsOn = ['${dependencyName}']) " +
                        "class ${dependent}GrailsPlugin extends grails.plugins.Plugin { }")
        ] as List<Class<?>>
    }
}
