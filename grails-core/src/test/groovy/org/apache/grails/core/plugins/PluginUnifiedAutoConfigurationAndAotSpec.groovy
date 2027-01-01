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

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.JavaCompiler
import javax.tools.ToolProvider

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import org.springframework.aot.AotDetector
import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.aot.generate.NameGenerator
import org.springframework.aot.hint.MemberCategory
import org.springframework.aot.hint.TypeReference
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates
import org.springframework.beans.factory.aot.BeanFactoryInitializationCode
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.javapoet.ClassName
import org.springframework.mock.env.MockEnvironment

import grails.core.DefaultGrailsApplication
import grails.plugins.DefaultGrailsPluginManager
import grails.plugins.GrailsPluginManager
import grails.plugins.metadata.PluginDefinition
import org.apache.grails.core.aot.AotPluginRegistry
import org.apache.grails.core.aot.PluginRegistryBeanFactoryInitializationAotProcessor
import org.grails.compiler.beans.AutoConfigurationImportsWriter
import org.grails.compiler.injection.JavaPluginDescriptorProcessor

@RestoreSystemProperties
class PluginUnifiedAutoConfigurationAndAotSpec extends Specification {

    @TempDir
    Path tempDir

    @AutoConfiguration
    static class AotBaseAutoConfig {
    }

    void 'Groovy plugin declaring autoConfigurations auto-registers AutoConfiguration.imports'() {
        given:
        Path srcDir = tempDir.resolve('src/main/groovy/demo/unified')
        Path outDir = tempDir.resolve('build/classes/groovy/main')
        Files.createDirectories(srcDir)
        Files.createDirectories(outDir)

        Path autoConfigSrc = srcDir.resolve('UnifiedAutoConfig.groovy')
        autoConfigSrc.toFile().text = '''
            package demo.unified
            import org.springframework.boot.autoconfigure.AutoConfiguration
            @AutoConfiguration
            class UnifiedAutoConfig {}
        '''
        Path pluginSrc = srcDir.resolve('UnifiedGrailsPlugin.groovy')
        pluginSrc.toFile().text = '''
            package demo.unified
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            @GrailsPluginDescriptor(autoConfigurations = [UnifiedAutoConfig])
            class UnifiedGrailsPlugin extends Plugin {}
        '''

        CompilerConfiguration config = new CompilerConfiguration()
        config.targetDirectory = outDir.toFile()
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader, config)
        CompilationUnit cu = new CompilationUnit(config, null, gcl)
        cu.addSource(autoConfigSrc.toFile())
        cu.addSource(pluginSrc.toFile())

        when:
        cu.compile()

        then: 'AutoConfiguration.imports was generated with the declared auto-configuration'
        File importsFile = outDir.resolve(AutoConfigurationImportsWriter.IMPORTS_LOCATION).toFile()
        importsFile.isFile()
        importsFile.readLines()*.trim().contains('demo.unified.UnifiedAutoConfig')

        and: 'plugin.json also records the declared auto-configuration'
        File jsonFile = outDir.resolve('META-INF/grails/plugins/unified/plugin.json').toFile()
        jsonFile.isFile()
        PluginDefinition defn = PluginDefinition.read(null, jsonFile.newReader('UTF-8'))
        defn.autoConfigurations == ['demo.unified.UnifiedAutoConfig']

        cleanup:
        gcl.close()
    }

    void 'Java plugin declaring autoConfigurations auto-registers AutoConfiguration.imports'() {
        given:
        Path srcDir = tempDir.resolve('java-src/demo/javaunified')
        Path outDir = tempDir.resolve('java-out')
        Files.createDirectories(srcDir)
        Files.createDirectories(outDir)

        Path autoConfigSrc = srcDir.resolve('JavaUnifiedAutoConfig.java')
        autoConfigSrc.toFile().text = '''
            package demo.javaunified;
            import org.springframework.boot.autoconfigure.AutoConfiguration;
            @AutoConfiguration
            public class JavaUnifiedAutoConfig {}
        '''
        Path pluginSrc = srcDir.resolve('JavaUnifiedGrailsPlugin.java')
        pluginSrc.toFile().text = '''
            package demo.javaunified;
            import grails.plugins.Plugin;
            import grails.plugins.metadata.GrailsPluginDescriptor;
            @GrailsPluginDescriptor(autoConfigurations = {JavaUnifiedAutoConfig.class})
            public class JavaUnifiedGrailsPlugin extends Plugin {}
        '''

        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        def fm = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)
        def units = fm.getJavaFileObjects(autoConfigSrc.toFile(), pluginSrc.toFile())
        List<String> options = ['-d', outDir.toString(), '-classpath', System.getProperty('java.class.path')]
        def task = compiler.getTask(null, fm, null, options, null, units)
        task.setProcessors([new JavaPluginDescriptorProcessor()])

        when:
        boolean ok = task.call()

        then:
        ok
        File importsFile = outDir.resolve(AutoConfigurationImportsWriter.IMPORTS_LOCATION).toFile()
        importsFile.isFile()
        importsFile.readLines()*.trim().contains('demo.javaunified.JavaUnifiedAutoConfig')

        cleanup:
        fm.close()
    }

    void 'PluginRegistryBeanFactoryInitializationAotProcessor emits static manifest and DefaultPluginDiscovery loads from it in AOT mode'() {
        given: 'a resolved plugin graph with active and excluded plugins'
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        Class<?> aotBase = gcl.parseClass("""
            @grails.plugins.metadata.GrailsPluginDescriptor(provides = ['aot-cap'],
                autoConfigurations = [${AotBaseAutoConfig.name}])
            class AotBaseGrailsPlugin extends grails.plugins.Plugin {}
        """)
        Class<?> aotConsumer = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor(requires = ['aot-cap'])
            class AotConsumerGrailsPlugin extends grails.plugins.Plugin {}
        ''')
        Class<?> aotExcluded = gcl.parseClass('''
            @grails.plugins.metadata.GrailsPluginDescriptor
            @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
                name = 'aot.disabled.flag', havingValue = 'true')
            class AotExcludedGrailsPlugin extends grails.plugins.Plugin {}
        ''')

        DefaultPluginDiscovery buildDiscovery = new DefaultPluginDiscovery(
                aotConsumer, aotBase, aotExcluded)
        buildDiscovery.loadPluginsFromClasspath = false
        buildDiscovery.init(new MockEnvironment())

        DefaultGrailsApplication app = new DefaultGrailsApplication()
        DefaultGrailsPluginManager pluginManager = new DefaultGrailsPluginManager(app, buildDiscovery)
        pluginManager.loadPlugins()

        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory()
        beanFactory.registerSingleton(GrailsPluginManager.BEAN_NAME, pluginManager)
        beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, buildDiscovery)

        PluginRegistryBeanFactoryInitializationAotProcessor processor =
                new PluginRegistryBeanFactoryInitializationAotProcessor()
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new NameGenerator(ClassName.get(getClass())), generatedFiles)

        when: 'AOT processing runs'
        def contribution = processor.processAheadOfTime(beanFactory)
        assert contribution != null
        contribution.applyTo(generationContext, Mock(BeanFactoryInitializationCode))

        then: 'manifest resource and runtime hints were generated'
        def resource = generatedFiles.getGeneratedFile(
                GeneratedFiles.Kind.RESOURCE,
                AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH)
        resource != null
        String manifestJson = new String(resource.inputStream.readAllBytes(), StandardCharsets.UTF_8)

        RuntimeHintsPredicates.resource().forResource(AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH)
                .test(generationContext.runtimeHints)
        RuntimeHintsPredicates.reflection()
                .onType(TypeReference.of(aotBase.name))
                .withMemberCategory(MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS)
                .test(generationContext.runtimeHints)

        and: 'parsing the manifest round-trips build environment, active order, capabilities, and exclusions'
        AotPluginRegistry.AotSnapshot snapshot = AotPluginRegistry.parse(manifestJson)
        snapshot.environment() == grails.util.Environment.current.name
        snapshot.plugins()*.pluginName == ['aotBase', 'aotConsumer']
        snapshot.plugins()[0].provides == ['aot-cap']
        snapshot.plugins()[0].autoConfigurations == [AotBaseAutoConfig.name]
        snapshot.excludedPlugins()*.name() == ['aotExcluded']

        when: 'runtime DefaultPluginDiscovery runs in AOT mode with the AOT manifest on the context classloader'
        Path aotRoot = tempDir.resolve('aot-cp')
        Path aotFile = aotRoot.resolve(AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH)
        Files.createDirectories(aotFile.parent)
        Files.writeString(aotFile, manifestJson, StandardCharsets.UTF_8)
        Path pluginConfigFile = aotRoot.resolve(PluginUtils.getPluginConfigPath('aotBase', PluginUtils.PLUGIN_YML_CONFIG))
        Files.createDirectories(pluginConfigFile.parent)
        Files.writeString(pluginConfigFile, 'aot:\n  plugin:\n    enabled: true\n', StandardCharsets.UTF_8)
        URLClassLoader aotLoader = new URLClassLoader([aotRoot.toUri().toURL()] as URL[], gcl)

        ClassLoader previousTccl = Thread.currentThread().contextClassLoader
        System.setProperty(AotDetector.AOT_ENABLED, 'true')
        Thread.currentThread().contextClassLoader = aotLoader
        DefaultPluginDiscovery runtimeDiscovery = new DefaultPluginDiscovery()
        runtimeDiscovery.init(new MockEnvironment())

        then: 'DefaultPluginDiscovery loaded the exact pre-sorted plugin graph and plugin configuration from AOT manifest'
        runtimeDiscovery.pluginsInTopologicalOrder*.name == ['aotBase', 'aotConsumer']
        runtimeDiscovery.findPlugin('aotBase').configResource != null
        runtimeDiscovery.findPlugin('aotBase').configResource.filename == PluginUtils.PLUGIN_YML_CONFIG
        runtimeDiscovery.hasCapability('aot-cap')
        runtimeDiscovery.excludedPlugins*.name() == ['aotExcluded']

        when: 'the AOT manifest was built for a different Grails environment than the runtime environment'
        String otherEnvJson = AotPluginRegistry.serialize('custom-other-env', snapshot.plugins(),
                snapshot.excludedAutoConfigurations(), snapshot.excludedPlugins())
        Files.writeString(aotFile, otherEnvJson, StandardCharsets.UTF_8)
        DefaultPluginDiscovery fallbackDiscovery = new DefaultPluginDiscovery()
        fallbackDiscovery.requireClasspathPlugin = false
        fallbackDiscovery.init(new MockEnvironment())

        then: 'AOT fast path is bypassed and discovery falls back to normal classpath discovery'
        !fallbackDiscovery.hasPlugin('aotBase')
        !fallbackDiscovery.hasPlugin('aotConsumer')
        fallbackDiscovery.hasPlugin('core')

        cleanup:
        Thread.currentThread().contextClassLoader = previousTccl
        aotLoader?.close()
        gcl.close()
    }
}
