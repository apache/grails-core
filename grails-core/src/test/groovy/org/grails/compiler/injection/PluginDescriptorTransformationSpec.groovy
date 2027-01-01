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

import java.nio.file.Files

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

import grails.util.BuildSettings

import org.apache.grails.core.plugins.PluginUtils

class PluginDescriptorTransformationSpec extends Specification {

    @TempDir
    File project

    void 'plain Groovy compilation discovers both plugins and reconciles removed classes on recompilation'() {
        given:
        File output = new File(project, 'classes')
        File sources = new File(project, 'src/test/groovy')
        sources.mkdirs()
        File alpha = new File(sources, 'AlphaGrailsPlugin.groovy')
        alpha.text = '@grails.plugins.metadata.GrailsPluginDescriptor class AlphaGrailsPlugin extends grails.plugins.Plugin { }'
        File beta = new File(sources, 'BetaGrailsPlugin.groovy')
        beta.text = '@grails.plugins.metadata.GrailsPluginDescriptor class BetaGrailsPlugin extends grails.plugins.Plugin { }'
        writeService(output, 'SampleService')

        when:
        compile(output, alpha, beta)

        then:
        descriptors(output) == [alpha: ['SampleService'], beta: ['SampleService']]

        when: 'the incremental compiler driver removes outputs belonging to deleted sources'
        Files.delete(new File(output, 'AlphaGrailsPlugin.class').toPath())
        Files.delete(new File(output, 'SampleService.class').toPath())
        writeService(output, 'RenamedService')
        assert alpha.delete()
        compile(output, beta)

        then:
        def clean = new File(project, 'clean')
        writeService(clean, 'RenamedService')
        compile(clean, beta)
        descriptors(output) == descriptors(clean)
        descriptors(output) == [beta: ['RenamedService']]
        !new File(output, 'META-INF/grails/plugins/alpha/plugin.json').exists()

        when:
        Files.delete(new File(output, 'BetaGrailsPlugin.class').toPath())
        File unrelated = new File(sources, 'Unrelated.groovy')
        unrelated.text = 'class Unrelated {}'
        compile(output, unrelated)

        then:
        descriptors(output).isEmpty()
        !new File(output, 'META-INF/grails/plugins.imports').exists()
        !new File(output, 'META-INF/grails/plugins/beta/plugin.json').exists()
    }

    void 'a Plugin subclass is not a plugin unless annotated, whatever its name'() {
        given: 'helper plugins a specification declares beside itself, as test fixtures'
        File output = new File(project, 'classes')
        File sources = new File(project, 'src/test/groovy')
        sources.mkdirs()
        File spec = new File(sources, 'HelperSpec.groovy')
        spec.text = """
            class HelperSpec {}
            class HelperGrailsPlugin extends grails.plugins.Plugin { }
            @grails.plugins.metadata.GrailsPluginDescriptor(name = 'declared')
            class DeclaredGrailsPlugin extends grails.plugins.Plugin { }
            @grails.plugins.metadata.GrailsPluginDescriptor
            class NoSuffix extends grails.plugins.Plugin { }
        """

        when:
        compile(output, spec)

        then: 'only the annotated ones are registered, so the helper is not discovered by every test'
        descriptors(output).keySet() == ['declared', 'noSuffix'] as Set
        !new File(output, 'META-INF/grails/plugins/helper/plugin.json').exists()
    }

    void 'an annotated class that is not a concrete Plugin fails the compilation: #description'() {
        given:
        File output = new File(project, 'classes')
        File source = new File(project, 'src/main/groovy/Broken.groovy')
        source.parentFile.mkdirs()
        source.text = declaration

        when:
        compile(output, source)

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains('is annotated with @GrailsPluginDescriptor, so it must be a concrete subclass of grails.plugins.Plugin')

        and: 'no descriptor is written'
        !new File(output, 'META-INF/grails/plugins.imports').exists()

        where:
        description               | declaration
        'a class that is no Plugin' | '@grails.plugins.metadata.GrailsPluginDescriptor class BrokenGrailsPlugin { }'
        'an abstract Plugin'      | '@grails.plugins.metadata.GrailsPluginDescriptor abstract class BrokenGrailsPlugin extends grails.plugins.Plugin { }'
        'an interface'            | '@grails.plugins.metadata.GrailsPluginDescriptor interface BrokenGrailsPlugin { }'
    }

    void 'a plugin that declares doWithSpring fails the compilation: #description'() {
        given:
        File output = new File(project, 'classes')
        File source = new File(project, 'src/main/groovy/sources.groovy')
        source.parentFile.mkdirs()
        source.text = declaration

        when:
        compile(output, source)

        then: 'a plugin has no such hook, so the method would never be called'
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains('HookGrailsPlugin declares doWithSpring, which a plugin no longer has')
        e.message.contains('beanRegistrar()')

        where:
        description                | declaration
        'the closure form'         | '''@grails.plugins.metadata.GrailsPluginDescriptor
            class HookGrailsPlugin extends grails.plugins.Plugin { Closure doWithSpring() { { -> } } }'''
        'the bean builder form'    | '''@grails.plugins.metadata.GrailsPluginDescriptor
            class HookGrailsPlugin extends grails.plugins.Plugin { void doWithSpring(grails.spring.BeanBuilder beans) { } }'''
        'an inherited declaration' | '''abstract class HookBase extends grails.plugins.Plugin { Closure doWithSpring() { { -> } } }
            @grails.plugins.metadata.GrailsPluginDescriptor
            class HookGrailsPlugin extends HookBase { }'''
    }

    void 'a plugin may declare beanRegistrar, the hook that replaces doWithSpring'() {
        given:
        File output = new File(project, 'classes')
        File source = new File(project, 'src/main/groovy/RegistrarGrailsPlugin.groovy')
        source.parentFile.mkdirs()
        source.text = '''
            @grails.plugins.metadata.GrailsPluginDescriptor
            class RegistrarGrailsPlugin extends grails.plugins.Plugin {
                org.springframework.beans.factory.BeanRegistrar beanRegistrar() { null }
            }
        '''

        when:
        compile(output, source)

        then:
        descriptors(output).keySet() == ['registrar'] as Set
    }

    @RestoreSystemProperties
    void 'the descriptor records the build version and resolves ${plugin.version} and ${grails.version}'() {
        given:
        System.setProperty(BuildSettings.PLUGIN_VERSION, '7.8.9')
        String expectedGrailsVersion = grails.util.Environment.grailsVersion
        File output = new File(project, 'classes')
        File source = new File(project, 'src/main/groovy/VersionedGrailsPlugin.groovy')
        source.parentFile.mkdirs()
        source.text = '''
            @grails.plugins.metadata.GrailsPluginDescriptor(
                    grailsVersion = '${grails.version} > 10.0',
                    dependsOn = ['sibling:${plugin.version}', 'core:${grails.version} > *', 'other']
            )
            class VersionedGrailsPlugin extends grails.plugins.Plugin { }
        '''

        when:
        compile(output, source)
        def definition = definitionsOf(output).versioned

        then:
        definition.pluginVersion == '7.8.9'
        definition.pluginClass == 'VersionedGrailsPlugin'
        definition.grailsVersionRange == (expectedGrailsVersion ? "${expectedGrailsVersion} > 10.0" : null)
        definition.dependsOn == [
                sibling: '7.8.9',
                core   : expectedGrailsVersion ? "${expectedGrailsVersion} > *" : '*',
                other  : '*'
        ]
    }

    void 'a plugin compiled without a build version records none'() {
        given:
        File output = new File(project, 'classes')
        File source = new File(project, 'src/test/groovy/UnversionedGrailsPlugin.groovy')
        source.parentFile.mkdirs()
        source.text = '@grails.plugins.metadata.GrailsPluginDescriptor class UnversionedGrailsPlugin extends grails.plugins.Plugin { }'

        when:
        compile(output, source)

        then:
        definitionsOf(output).unversioned.pluginVersion == null
        !new File(output, PluginUtils.getPluginDescriptorPath('unversioned')).text.readLines().any { it.startsWith('version=') }
    }

    void 'javac discovers an annotated Java plugin and its artefacts via standard Filer without Gradle'() {
        given:
        String expectedGrailsVersion = grails.util.Environment.grailsVersion
        File pluginSource = new File(project, 'JavaPlugin.java')
        pluginSource.text = '@grails.plugins.metadata.GrailsPluginDescriptor(name="java-probe", ' +
                'grailsVersion="${grails.version} > 10.0", ' +
                'dependsOn={"sibling:${plugin.version}", "core:${grails.version} > *"}) ' +
                'public class JavaPlugin extends grails.plugins.Plugin {}'
        File serviceSource = new File(project, 'JavaProbeService.java')
        serviceSource.text = '@grails.artefact.Artefact("Service") public class JavaProbeService {}'
        File configDir = new File(project, 'conf')
        configDir.mkdirs()
        new File(configDir, 'plugin.yml').text = 'javaProbe:\n  enabled: true\n'
        File output = new File(project, 'java-classes')
        output.mkdirs()

        when:
        compileJava(output, configDir, pluginSource, serviceSource)

        then:
        descriptors(output) == [javaProbe: ['JavaProbeService']]
        def definition = definitionsOf(output).javaProbe
        definition.pluginVersion == '3.0'
        definition.grailsVersionRange == (expectedGrailsVersion ? "${expectedGrailsVersion} > 10.0" : null)
        definition.dependsOn == [
                sibling: '3.0',
                core   : expectedGrailsVersion ? "${expectedGrailsVersion} > *" : '*'
        ]
        new File(output, 'META-INF/grails/plugins/javaProbe/plugin.yml').text.contains('enabled: true')

        when: 'the source set also has Groovy sources'
        File mixed = new File(project, 'mixed')
        File staged = new File(project, 'generated')
        def compiler = javax.tools.ToolProvider.systemJavaCompiler
        def manager = compiler.getStandardFileManager(null, null, null)
        def options = ['-classpath', System.getProperty('java.class.path'), '-d', mixed.path, '-s', staged.path,
                       '-Agrails.plugin.stageDescriptors=true', '-Agrails.plugin.version=3.0']
        def task = compiler.getTask(null, manager, null, options, null, manager.getJavaFileObjects(pluginSource, serviceSource))
        task.processors = [new JavaPluginDescriptorProcessor()]
        assert task.call()
        manager.close()

        then:
        descriptors(staged) == descriptors(output)
        !new File(mixed, 'META-INF/grails/plugins.imports').exists()
        new File(mixed, 'JavaPlugin.class').isFile()
    }

    void 'JavaPluginDescriptorProcessor declares itself as a Gradle aggregating incremental processor'() {
        when:
        def urls = JavaPluginDescriptorProcessor.classLoader.getResources('META-INF/gradle/incremental.annotation.processors')
        List<String> lines = []
        while (urls.hasMoreElements()) {
            lines.addAll(urls.nextElement().getText('UTF-8').readLines())
        }

        then:
        lines.contains('org.grails.compiler.injection.JavaPluginDescriptorProcessor,aggregating')
    }

    void 'javac rejects an annotated Java class that is not a Plugin'() {
        given:
        File source = new File(project, 'JavaPlugin.java')
        source.text = '@grails.plugins.metadata.GrailsPluginDescriptor(name="java-probe") public class JavaPlugin {}'
        File output = new File(project, 'java-classes')
        output.mkdirs()

        expect:
        !compileJavaTask(output, null, new StringWriter(), source).call()
        !new File(output, 'META-INF/grails/plugins.imports').exists()
    }

    void 'javac rejects a Java plugin that declares doWithSpring'() {
        given:
        File source = new File(project, 'JavaHookPlugin.java')
        source.text = '@grails.plugins.metadata.GrailsPluginDescriptor(name="java-hook") public class JavaHookPlugin extends ' +
                'grails.plugins.Plugin { public groovy.lang.Closure doWithSpring() { return null; } }'
        File output = new File(project, 'java-classes')
        output.mkdirs()
        StringWriter messages = new StringWriter()

        expect:
        !compileJavaTask(output, null, messages, source).call()
        messages.toString().contains('JavaHookPlugin declares doWithSpring, which a plugin no longer has')
    }

    void 'compiling a Groovy plugin with removed lifecycle hooks or legacy metadata properties fails with a clear error'() {
        given:
        File output = new File(project, 'classes')
        File source = new File(project, 'src/main/groovy/LegacyHookGrailsPlugin.groovy')
        source.parentFile.mkdirs()
        source.text = """
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor

            @GrailsPluginDescriptor
            class LegacyHookGrailsPlugin extends Plugin {
                ${member}
            }
        """

        when:
        compile(output, source)

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains(expectedFragment)

        where:
        member                                    | expectedFragment
        'void doWithDynamicMethods() {}'          | 'doWithDynamicMethods(), which was removed in Grails 10'
        'void onChange(Map<String, Object> e) {}' | 'onChange(Map), which was removed in Grails 10'
        'void onShutdown(Map e) {}'               | 'onShutdown(Map), which was removed in Grails 10'
        'def loadAfter = ["core"]'                | "declares property 'loadAfter', which is no longer read"
    }

    void 'javac rejects a Java plugin that declares removed Map lifecycle hooks'() {
        given:
        File source = new File(project, 'JavaMapHookPlugin.java')
        source.text = '@grails.plugins.metadata.GrailsPluginDescriptor(name="java-map-hook") public class JavaMapHookPlugin extends ' +
                'grails.plugins.Plugin { public void onChange(java.util.Map<String, Object> event) {} }'
        File output = new File(project, 'java-classes')
        output.mkdirs()
        StringWriter messages = new StringWriter()

        expect:
        !compileJavaTask(output, null, messages, source).call()
        messages.toString().contains('JavaMapHookPlugin declares onChange(Map), which was removed in Grails 10')
    }

    void 'compiling a Groovy plugin with a bean-level @Conditional* annotation fails with a clear error'() {
        given:
        File output = new File(project, 'classes')
        File source = new File(project, 'src/main/groovy/BadConditionGrailsPlugin.groovy')
        source.parentFile.mkdirs()
        source.text = '''
            import grails.plugins.Plugin
            import grails.plugins.metadata.GrailsPluginDescriptor
            import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean

            @GrailsPluginDescriptor
            @ConditionalOnMissingBean(String)
            class BadConditionGrailsPlugin extends Plugin {}
        '''

        when:
        compile(output, source)

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains('@ConditionalOnMissingBean')
        e.message.contains('beans block or @AutoConfiguration')
    }

    void 'javac rejects a Java plugin annotated with a bean-level @Conditional* annotation'() {
        given:
        File source = new File(project, 'BadJavaConditionPlugin.java')
        source.text = '''
            import grails.plugins.Plugin;
            import grails.plugins.metadata.GrailsPluginDescriptor;
            import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;

            @GrailsPluginDescriptor
            @ConditionalOnBean(String.class)
            public class BadJavaConditionPlugin extends Plugin {}
        '''
        File output = new File(project, 'java-classes')
        output.mkdirs()
        StringWriter messages = new StringWriter()

        expect:
        !compileJavaTask(output, null, messages, source).call()
        messages.toString().contains('@ConditionalOnBean')
        messages.toString().contains('beans block or @AutoConfiguration')
    }

    void 'javac skips generated AutoConfiguration.imports when grails.plugin.autoConfigImports points to a hand-authored file'() {
        given: 'two pure Java plugins declaring autoConfigurations and a hand-authored AutoConfiguration.imports resource'
        File alphaAuto = new File(project, 'AlphaAutoConfiguration.java')
        alphaAuto.text = '@org.springframework.boot.autoconfigure.AutoConfiguration public class AlphaAutoConfiguration {}'
        File betaAuto = new File(project, 'BetaAutoConfiguration.java')
        betaAuto.text = '@org.springframework.boot.autoconfigure.AutoConfiguration public class BetaAutoConfiguration {}'
        File alphaPlugin = new File(project, 'AlphaJavaPlugin.java')
        alphaPlugin.text = '@grails.plugins.metadata.GrailsPluginDescriptor(name="alphaJava", autoConfigurations={AlphaAutoConfiguration.class}) ' +
                'public class AlphaJavaPlugin extends grails.plugins.Plugin {}'
        File betaPlugin = new File(project, 'BetaJavaPlugin.java')
        betaPlugin.text = '@grails.plugins.metadata.GrailsPluginDescriptor(name="betaJava", autoConfigurations={BetaAutoConfiguration.class}) ' +
                'public class BetaJavaPlugin extends grails.plugins.Plugin {}'
        File handAuthored = new File(project, 'src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
        handAuthored.parentFile.mkdirs()
        handAuthored.text = 'AlphaAutoConfiguration\nBetaAutoConfiguration\n'

        when: 'compiled with -Agrails.plugin.autoConfigImports pointing to the hand-authored file (and no base.dir property)'
        File withHandAuthoredOutput = new File(project, 'java-hand-authored')
        withHandAuthoredOutput.mkdirs()
        def compiler = javax.tools.ToolProvider.systemJavaCompiler
        def manager = compiler.getStandardFileManager(null, null, null)
        def options = ['-classpath', System.getProperty('java.class.path'), '-d', withHandAuthoredOutput.path,
                       '-Agrails.plugin.version=3.0',
                       "-A${JavaPluginDescriptorProcessor.AUTO_CONFIG_IMPORTS_OPTION}=${handAuthored.absolutePath}".toString()]
        def task = compiler.getTask(null, manager, null, options, null,
                manager.getJavaFileObjects(alphaAuto, betaAuto, alphaPlugin, betaPlugin))
        task.processors = [new JavaPluginDescriptorProcessor()]
        assert task.call()
        manager.close()

        then: 'plugin descriptors are written but no duplicate AutoConfiguration.imports is emitted in classes output'
        definitionsOf(withHandAuthoredOutput).keySet() == ['alphaJava', 'betaJava'] as Set
        !new File(withHandAuthoredOutput, 'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').exists()

        when: 'compiled without a hand-authored file'
        File generatedOutput = new File(project, 'java-generated-imports')
        generatedOutput.mkdirs()
        compileJava(generatedOutput, null, alphaAuto, betaAuto, alphaPlugin, betaPlugin)

        then: 'the processor emits AutoConfiguration.imports listing both auto-configurations'
        new File(generatedOutput, 'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
                .readLines('UTF-8') == ['AlphaAutoConfiguration', 'BetaAutoConfiguration']
    }

    private static void compileJava(File output, File configDir, File... sources) {
        StringWriter messages = new StringWriter()
        assert compileJavaTask(output, configDir, messages, sources).call() : messages.toString()
    }

    private static javax.tools.JavaCompiler.CompilationTask compileJavaTask(File output, File configDir,
                                                                          Writer messages, File... sources) {
        def compiler = javax.tools.ToolProvider.systemJavaCompiler
        String classpath = System.getProperty('java.class.path')
        def files = compiler.getStandardFileManager(null, null, null)
        List<String> options = ['-classpath', classpath, '-d', output.path, '-Agrails.plugin.version=3.0']
        if (configDir != null) {
            options.add("-A${BuildSettings.PLUGIN_CONFIG_DIR}=${configDir.absolutePath}".toString())
        }
        def task = compiler.getTask(messages, files, null, options, null, files.getJavaFileObjects(sources))
        task.processors = [new JavaPluginDescriptorProcessor()]
        task
    }

    void 'basePackages scopes artefacts per plugin in a multi-plugin module and autoConfigurations are recorded in plugin.json'() {
        given:
        File output = new File(project, 'scoped-classes')
        File sources = new File(project, 'src-scoped')
        sources.mkdirs()
        File auditPlugin = new File(sources, 'AuditGrailsPlugin.groovy')
        auditPlugin.text = '''
            package com.example.audit
            import org.springframework.boot.autoconfigure.AutoConfiguration
            @AutoConfiguration
            class AuditCustomAutoConfiguration {}
            @grails.plugins.metadata.GrailsPluginDescriptor(
                    basePackages = ['com.example.audit'],
                    autoConfigurations = [AuditCustomAutoConfiguration])
            class AuditGrailsPlugin extends grails.plugins.Plugin {}
        '''
        File metricsPlugin = new File(sources, 'MetricsGrailsPlugin.groovy')
        metricsPlugin.text = '''
            package com.example.metrics
            @grails.plugins.metadata.GrailsPluginDescriptor(basePackages = ['com.example.metrics'])
            class MetricsGrailsPlugin extends grails.plugins.Plugin {}
        '''
        writeService(output, 'com.example.audit.AuditService')
        writeService(output, 'com.example.metrics.MetricsService')

        when:
        compile(output, auditPlugin, metricsPlugin)
        def defs = definitionsOf(output)

        then:
        new File(output, 'META-INF/grails/plugins/audit/plugin.json').isFile()
        new File(output, 'META-INF/grails/plugins/metrics/plugin.json').isFile()
        defs.audit.providedClasses == ['com.example.audit.AuditService']
        defs.metrics.providedClasses == ['com.example.metrics.MetricsService']
        defs.audit.allAutoConfigurations == ['com.example.audit.AuditCustomAutoConfiguration']
        File imports = new File(output, 'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
        imports.readLines() == defs.audit.allAutoConfigurations

        when: 'the configuration still exists but its declaration is removed'
        auditPlugin.text = auditPlugin.text.replace('autoConfigurations = [AuditCustomAutoConfiguration]', 'autoConfigurations = []')
        compile(output, auditPlugin)

        then:
        new File(output, 'com/example/audit/AuditCustomAutoConfiguration.class').isFile()
        !imports.exists()
        definitionsOf(output).audit.allAutoConfigurations.empty
    }

    private void writeService(File output, String name) {
        int lastDot = name.lastIndexOf('.')
        String pkg = lastDot > 0 ? name.substring(0, lastDot) : null
        String simpleName = lastDot > 0 ? name.substring(lastDot + 1) : name
        File source = pkg ? new File(project, pkg.replace('.', '/') + '/' + simpleName + '.java') : new File(project, simpleName + '.java')
        source.parentFile.mkdirs()
        source.text = (pkg ? "package ${pkg};\n" : '') + "@grails.artefact.Artefact(\"Service\") public class ${simpleName} {}"
        output.mkdirs()
        String classpath = new File(grails.artefact.Artefact.protectionDomain.codeSource.location.toURI()).path
        assert javax.tools.ToolProvider.systemJavaCompiler.run(null, null, null,
                '-proc:none', '-classpath', classpath, '-d', output.path, source.path) == 0
    }

    private static void compile(File output, File... sources) {
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: output))
        unit.addSources(sources)
        unit.compile()
    }

    private static Map<String, grails.plugins.metadata.PluginDefinition> definitionsOf(File output) {
        new URLClassLoader([output.toURI().toURL()] as URL[], (ClassLoader) null).withCloseable { loader ->
            PluginUtils.scanPluginDescriptorResources(loader).values().collectEntries {
                [(it.pluginName): it]
            }
        }
    }

    private static Map descriptors(File output) {
        new URLClassLoader([output.toURI().toURL()] as URL[], (ClassLoader) null).withCloseable { loader ->
            PluginUtils.scanPluginDescriptorResources(loader).values().collectEntries {
                [(it.pluginName): it.providedClasses]
            }
        }
    }
}
