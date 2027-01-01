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
package org.grails.compiler.injection

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.Specification
import spock.lang.TempDir

import org.springframework.boot.autoconfigure.AutoConfigureAfter
import org.springframework.boot.autoconfigure.AutoConfigureBefore
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.type.classreading.CachingMetadataReaderFactory

import grails.boot.config.GrailsPluginAutoConfigurationOrder
import org.apache.grails.core.plugins.PluginUtils

/**
 * Verifies runtime/AOT plugin auto-configuration ordering ({@link GrailsPluginAutoConfigurationOrder})
 * and compile-time rejection of hand-written cross-plugin sibling ordering.
 */
class PluginAutoConfigurationOrderSpec extends Specification {

    @TempDir
    File project

    void 'a sibling comes after the siblings of the plugins its plugin depends on or comes after, and before those it comes before'() {
        given:
        File output = new File(project, 'classes')

        when:
        compile(output, [], [
                Alpha  : plugin('Alpha', "before = ['delta']"),
                Beta   : plugin('Beta', "dependsOn = ['alpha']"),
                Gamma  : plugin('Gamma', "before = ['alpha'], after = ['absent']"),
                Delta  : '''@grails.plugins.metadata.GrailsPluginDescriptor
                            class DeltaGrailsPlugin extends grails.plugins.Plugin { }''',
                Epsilon: plugin('Epsilon', "after = ['delta', 'beta']")
        ])
        def loader = loader(output)
        def defs = definitions(loader)
        def orderMap = GrailsPluginAutoConfigurationOrder.computeOrder(defs.values())
        def readerFactory = GrailsPluginAutoConfigurationOrder.wrap(
                new CachingMetadataReaderFactory(new DefaultResourceLoader(loader)), orderMap)

        then: 'each sibling is ordered against the others as the plugins are via MetadataReaderFactory'
        readOrder(readerFactory, 'AlphaAutoConfiguration').after == ['GammaAutoConfiguration']
        readOrder(readerFactory, 'AlphaAutoConfiguration').before.toSorted() == ['BetaAutoConfiguration', 'EpsilonAutoConfiguration']
        readOrder(readerFactory, 'BetaAutoConfiguration') == [after: ['AlphaAutoConfiguration'], before: ['EpsilonAutoConfiguration']]
        readOrder(readerFactory, 'GammaAutoConfiguration') == [after: [], before: ['AlphaAutoConfiguration']]

        and: 'before and after edges meet at Delta even though it has no sibling or ordering declarations'
        readOrder(readerFactory, 'EpsilonAutoConfiguration') == [after: ['AlphaAutoConfiguration', 'BetaAutoConfiguration'], before: []]

        and: 'the descriptor names a plugin\'s sibling, and nothing for a plugin without one'
        defs.collectEntries { [(it.key): it.value.autoConfiguration] } ==
                [alpha: 'AlphaAutoConfiguration', beta: 'BetaAutoConfiguration', gamma: 'GammaAutoConfiguration',
                 delta: null, epsilon: 'EpsilonAutoConfiguration']

        cleanup:
        loader?.close()
    }

    void 'optional after/before plugins absent at compile time are still ordered at runtime'() {
        given: 'Alpha and Beta/Gamma are compiled independently without each other on their compile classpaths'
        File alphaDir = new File(project, 'alpha')
        compile(alphaDir, [], [Alpha: plugin('Alpha', '')])
        File consumersDir = new File(project, 'consumers')
        compile(consumersDir, [], [Beta: plugin('Beta', "after = ['alpha']"), Gamma: plugin('Gamma', "before = ['alpha']")])

        when: 'both jars are on the runtime classpath together'
        def loader = loader(alphaDir, consumersDir)
        def orderMap = GrailsPluginAutoConfigurationOrder.computeOrder(definitions(loader).values())
        def readerFactory = GrailsPluginAutoConfigurationOrder.wrap(
                new CachingMetadataReaderFactory(new DefaultResourceLoader(loader)), orderMap)

        then: 'Spring Boot sees the cross-plugin ordering even though Alpha was absent when Beta and Gamma compiled'
        readOrder(readerFactory, 'BetaAutoConfiguration').after == ['AlphaAutoConfiguration']
        readOrder(readerFactory, 'GammaAutoConfiguration').before == ['AlphaAutoConfiguration']

        cleanup:
        loader?.close()
    }

    void 'an ordering against an auto-configuration that is not a Grails plugin\'s is kept beside the plugin order'() {
        given:
        File output = new File(project, 'classes')

        when:
        compile(output, [], [
                Alpha: plugin('Alpha', ''),
                Beta : plugin('Beta', "after = ['alpha']",
                        '(after = org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration, ' +
                                "beforeName = 'org.example.SomethingAutoConfiguration')")
        ])
        def loader = loader(output)
        def orderMap = GrailsPluginAutoConfigurationOrder.computeOrder(definitions(loader).values())
        def readerFactory = GrailsPluginAutoConfigurationOrder.wrap(
                new CachingMetadataReaderFactory(new DefaultResourceLoader(loader)), orderMap)
        def metadata = readerFactory.getMetadataReader('BetaAutoConfiguration').annotationMetadata
        def afterAttrs = metadata.getAnnotationAttributes(AutoConfigureAfter.name, true)
        def beforeAttrs = metadata.getAnnotationAttributes(AutoConfigureBefore.name, true)

        then:
        (afterAttrs.value as List) == ['org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration']
        (afterAttrs.name as List) == ['AlphaAutoConfiguration']
        (beforeAttrs.name as List) == ['org.example.SomethingAutoConfiguration']

        cleanup:
        loader?.close()
    }

    void 'a hand-written ordering on a plugin that names another Grails plugin\'s sibling fails the compilation: #description'() {
        given:
        File library = new File(project, 'library')
        compile(library, [], [Alpha: plugin('Alpha', '')])

        when:
        compile(new File(project, 'classes'), [library], [Beta: source])

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('AlphaAutoConfiguration, the auto-configuration of the Grails plugin alpha')
        e.message.contains('use after/before on @GrailsPluginDescriptor')

        where:
        description                       | source
        '@AutoConfiguration(afterName)'   | plugin('Beta', '', "(afterName = 'AlphaAutoConfiguration')")
        '@AutoConfiguration(beforeName)'  | plugin('Beta', '', "(beforeName = ['AlphaAutoConfiguration'])")
        '@AutoConfigureAfter(name)'       | plugin('Beta', '', '', "@org.springframework.boot.autoconfigure.AutoConfigureAfter(name = 'AlphaAutoConfiguration')")
        '@AutoConfigureBefore(name)'      | plugin('Beta', '', '', "@org.springframework.boot.autoconfigure.AutoConfigureBefore(name = 'AlphaAutoConfiguration')")
    }

    void 'Spring Boot loads a Java configuration owned by a separately compiled Groovy plugin'() {
        given:
        File javaDir = new File(project, 'java')
        File groovyDir = new File(project, 'groovy')
        File source = new File(project, 'AuditAutoConfiguration.java')
        source.text = '''
            package audit;
            @org.springframework.boot.autoconfigure.AutoConfiguration
            public class AuditAutoConfiguration {
                @org.springframework.context.annotation.Bean
                public String auditMarker() { return "audited"; }
            }
        '''
        assert javax.tools.ToolProvider.systemJavaCompiler.run(null, null, null, '-proc:none',
                '-classpath', System.getProperty('java.class.path'), '-d', javaDir.path, source.path) == 0
        compile(groovyDir, [javaDir], [Audit: '''
            @grails.plugins.metadata.GrailsPluginDescriptor(autoConfigurations = [audit.AuditAutoConfiguration])
            class AuditGrailsPlugin extends grails.plugins.Plugin { }
        '''])
        def classLoader = loader(javaDir, groovyDir)
        def previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = classLoader
        def context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()
        context.classLoader = classLoader

        when:
        new grails.boot.config.GrailsPluginLifecycleInitializer().initialize(context)
        context.register(EnableAutoConfigMarker)
        context.refresh()

        then:
        context.getBean('auditMarker') == 'audited'

        cleanup:
        context?.close()
        Thread.currentThread().contextClassLoader = previous
        classLoader?.close()
    }

    void 'Spring Boot AutoConfigurationImportSelector orders optional plugin siblings via GrailsPluginLifecycleInitializer'() {
        given: 'Alpha, Beta (after alpha), and Gamma (before alpha) are compiled independently without each other on their compile classpaths'
        File alphaDir = new File(project, 'boot-alpha')
        compile(alphaDir, [], [Alpha: '''
            @org.springframework.boot.autoconfigure.AutoConfiguration
            @grails.plugins.metadata.GrailsPluginDescriptor
            class AlphaGrailsPlugin extends grails.plugins.Plugin {
                def beans = {
                    bean('alphaMarker', String) { 'alpha' }
                }
            }
        '''])
        File betaDir = new File(project, 'boot-beta')
        compile(betaDir, [], [Beta: '''
            @org.springframework.boot.autoconfigure.AutoConfiguration
            @grails.plugins.metadata.GrailsPluginDescriptor(after = ['alpha'])
            class BetaGrailsPlugin extends grails.plugins.Plugin {
                def beans = {
                    bean('betaMarker', String) { 'beta' }
                }
            }
        '''])
        File gammaDir = new File(project, 'boot-gamma')
        compile(gammaDir, [], [Gamma: '''
            @org.springframework.boot.autoconfigure.AutoConfiguration
            @grails.plugins.metadata.GrailsPluginDescriptor(before = ['alpha'])
            class GammaGrailsPlugin extends grails.plugins.Plugin {
                def beans = {
                    bean('gammaMarker', String) { 'gamma' }
                }
            }
        '''])

        when: 'a Spring Boot context starts with GrailsPluginLifecycleInitializer and all three jars on the class path'
        def classLoader = loader(alphaDir, betaDir, gammaDir)
        def previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = classLoader
        def context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()
        context.classLoader = classLoader
        new grails.boot.config.GrailsPluginLifecycleInitializer().initialize(context)
        context.register(EnableAutoConfigMarker)
        context.refresh()
        List<String> markerOrder = context.beanDefinitionNames.findAll { it in ['gammaMarker', 'alphaMarker', 'betaMarker'] }

        then: 'Spring Boot processes GammaAutoConfiguration, then AlphaAutoConfiguration, then BetaAutoConfiguration'
        markerOrder == ['gammaMarker', 'alphaMarker', 'betaMarker']

        cleanup:
        context?.close()
        Thread.currentThread().contextClassLoader = previous
        classLoader?.close()
    }

    void 'plugins without an explicit ordering edge still order generated auto-configurations by plugin name rather than class name'() {
        given: 'ZedGrailsPlugin named alpha and AardvarkGrailsPlugin named zeta with no explicit edge between them'
        File zedDir = new File(project, 'tie-zed')
        compile(zedDir, [], [Zed: '''
            @org.springframework.boot.autoconfigure.AutoConfiguration
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'alpha')
            class ZedGrailsPlugin extends grails.plugins.Plugin {
                def beans = {
                    bean('alphaMarker', String) { 'alpha' }
                    bean('sharedDefault', String).conditionalOnMissingBeanName() { 'from-alpha' }
                }
            }
        '''])
        File aardvarkDir = new File(project, 'tie-aardvark')
        compile(aardvarkDir, [], [Aardvark: '''
            @org.springframework.boot.autoconfigure.AutoConfiguration
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'zeta')
            class AardvarkGrailsPlugin extends grails.plugins.Plugin {
                def beans = {
                    bean('zetaMarker', String) { 'zeta' }
                    bean('sharedDefault', String).conditionalOnMissingBeanName() { 'from-zeta' }
                }
            }
        '''])

        when: 'a Spring Boot context starts with GrailsPluginLifecycleInitializer and both jars on the classpath'
        def classLoader = loader(aardvarkDir, zedDir)
        def previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = classLoader
        def context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()
        context.classLoader = classLoader
        new grails.boot.config.GrailsPluginLifecycleInitializer().initialize(context)
        context.register(EnableAutoConfigMarker)
        context.refresh()
        List<String> markerOrder = context.beanDefinitionNames.findAll { it in ['alphaMarker', 'zetaMarker'] }

        then: 'alpha runs before zeta (matching plugin-name tie-break) even though AardvarkAutoConfiguration sorts before ZedAutoConfiguration'
        markerOrder == ['alphaMarker', 'zetaMarker']
        context.getBean('sharedDefault') == 'from-alpha'

        cleanup:
        context?.close()
        Thread.currentThread().contextClassLoader = previous
        classLoader?.close()
    }

    void 'wrapped AnnotationMetadata exposes synthesized plugin ordering through MergedAnnotations, hasAnnotation, isAnnotated, and getAllAnnotationAttributes'() {
        given:
        File output = new File(project, 'merged-annotations')
        compile(output, [], [
                Alpha: plugin('Alpha', ''),
                Beta : plugin('Beta', "after = ['alpha']")
        ])
        def loader = loader(output)
        def orderMap = GrailsPluginAutoConfigurationOrder.computeOrder(definitions(loader).values())
        def readerFactory = GrailsPluginAutoConfigurationOrder.wrap(
                new CachingMetadataReaderFactory(new DefaultResourceLoader(loader)), orderMap)

        when:
        def metadata = readerFactory.getMetadataReader('BetaAutoConfiguration').annotationMetadata

        then:
        metadata.hasAnnotation(AutoConfigureAfter.name)
        metadata.isAnnotated(AutoConfigureAfter.name)
        metadata.annotationTypes.contains(AutoConfigureAfter.name)
        metadata.getAnnotations().isPresent(AutoConfigureAfter)
        metadata.getAnnotations().get(AutoConfigureAfter).getStringArray('name').toList() == ['AlphaAutoConfiguration']
        (metadata.getAllAnnotationAttributes(AutoConfigureAfter.name, true).getFirst('name') as String[]).toList() == ['AlphaAutoConfiguration']

        cleanup:
        loader?.close()
    }

    @org.springframework.boot.autoconfigure.EnableAutoConfiguration
    static class EnableAutoConfigMarker {
    }

    private static String plugin(String name, String descriptor, String autoConfiguration = '', String extra = '') {
        """
            ${extra}
            @org.springframework.boot.autoconfigure.AutoConfiguration${autoConfiguration}
            @grails.plugins.metadata.GrailsPluginDescriptor(${descriptor})
            class ${name}GrailsPlugin extends grails.plugins.Plugin {
                def beans = {
                    bean('${name.toLowerCase()}Greeting', String) { 'hello' }
                }
            }
        """
    }

    private void compile(File output, List<File> classpath, Map<String, String> plugins) {
        File sources = new File(output.parentFile, output.name + '-src/src/main/groovy')
        sources.mkdirs()
        List<File> files = plugins.collect { String name, String text ->
            File file = new File(sources, "${name}GrailsPlugin.groovy")
            file.text = text
            file
        }
        def configuration = new CompilerConfiguration(targetDirectory: output)
        configuration.classpathList = classpath*.path
        def unit = new CompilationUnit(configuration)
        unit.addSources(files as File[])
        unit.compile()
    }

    private static URLClassLoader loader(File... directories) {
        new URLClassLoader(directories*.toURI()*.toURL() as URL[], PluginAutoConfigurationOrderSpec.classLoader)
    }

    private static Map<String, List<String>> readOrder(CachingMetadataReaderFactory factory, String sibling) {
        readOrder((org.springframework.core.type.classreading.MetadataReaderFactory) factory, sibling)
    }

    private static Map<String, List<String>> readOrder(
            org.springframework.core.type.classreading.MetadataReaderFactory factory, String sibling) {
        def metadata = factory.getMetadataReader(sibling).annotationMetadata
        def afterAttrs = metadata.getAnnotationAttributes(AutoConfigureAfter.name, true)
        def beforeAttrs = metadata.getAnnotationAttributes(AutoConfigureBefore.name, true)
        [
                after : afterAttrs ? (afterAttrs.name as List) : [],
                before: beforeAttrs ? (beforeAttrs.name as List) : []
        ]
    }

    private static Map<String, grails.plugins.metadata.PluginDefinition> definitions(ClassLoader loader) {
        def scanned = new URLClassLoader(((URLClassLoader) loader).URLs, (ClassLoader) null)
        try {
            PluginUtils.scanPluginDescriptorResources(scanned).values().collectEntries { [(it.pluginName): it] }
        } finally {
            scanned.close()
        }
    }
}
