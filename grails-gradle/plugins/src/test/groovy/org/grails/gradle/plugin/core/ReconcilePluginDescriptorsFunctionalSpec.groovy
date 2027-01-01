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

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

import grails.plugins.metadata.PluginDefinition

/**
 * Functional tests for the plugin descriptors of a project whose only change is a deleted source.
 *
 * <p>Incremental compilation then deletes the class file and compiles nothing, so the compiler, which
 * writes the descriptors, cannot drop what is gone from them.</p>
 *
 * @since 10.0
 * @see ReconcilePluginDescriptors
 */
class ReconcilePluginDescriptorsFunctionalSpec extends GradleSpecification {

    private static final String GENERATED = 'build/classes/groovy/main/META-INF/grails'

    void 'a deleted artefact, then a deleted plugin, leave the descriptors when nothing is recompiled in #project'() {
        given:
        File projectDir = setupTestResourceProject('plugin-descriptor-reconcile').projectDir
        executeTask('compileGroovy', arguments)
        PluginDefinition compiled = descriptor(projectDir)

        expect:
        compiled.providedClasses == ['example.GoneService', 'example.KeepService']
        compiled.grailsVersionRange == '>=10.0.3'

        when:
        assert new File(projectDir, 'src/main/groovy/example/GoneService.groovy').delete()
        BuildResult artefactDeleted = executeTask('compileGroovy', ['--info', *arguments])

        then: 'the compiler did not run, and only the artefact is gone'
        artefactDeleted.output.contains('None of the classes needs to be compiled')
        with(descriptor(projectDir)) {
            providedClasses == ['example.KeepService']
            grailsVersionRange == compiled.grailsVersionRange
            pluginVersion == compiled.pluginVersion
        }

        when:
        assert new File(projectDir, 'src/main/groovy/example/ProbeGrailsPlugin.groovy').delete()
        BuildResult pluginDeleted = executeTask('compileGroovy', ['--info', *arguments])

        then:
        pluginDeleted.output.contains('None of the classes needs to be compiled')
        !new File(projectDir, "$GENERATED/plugins.imports").exists()
        !new File(projectDir, "$GENERATED/plugins/probe").exists()

        where:
        project            | arguments
        'an application'   | []
        'a plugin project' | ['-PpluginProject']
    }

    void 'a descriptor #name after the compilation is written again by the compiler, not reconciled'() {
        given:
        File projectDir = setupTestResourceProject('plugin-descriptor-reconcile').projectDir
        executeTask('compileGroovy')
        change.call(new File(projectDir, "$GENERATED/plugins/probe/plugin.json"))
        assert new File(projectDir, 'src/main/groovy/example/GoneService.groovy').delete()

        when:
        BuildResult result = executeTask('compileGroovy', ['--info'])

        then: 'Gradle sees its output changed and compiles everything'
        result.task(':compileGroovy').outcome == TaskOutcome.SUCCESS
        !result.output.contains('None of the classes needs to be compiled')
        descriptor(projectDir).providedClasses == ['example.KeepService']

        where:
        name      | change
        'removed' | { File file -> file.delete() }
        'damaged' | { File file -> file.text = 'damaged' }
    }

    void 'mixed output ownership survives an incremental deletion and matches a clean build'() {
        given:
        File projectDir = setupTestResourceProject('plugin-descriptor-reconcile').projectDir
        File java = new File(projectDir, 'src/main/java')
        File annotation = new File(java, 'grails/artefact/Artefact.java')
        annotation.parentFile.mkdirs()
        annotation.text = 'package grails.artefact; public @interface Artefact { String value(); }'
        File example = new File(java, 'example')
        example.mkdirs()
        new File(example, 'Audit.java').text = 'package example; public class Audit {}'
        new File(example, 'JavaPlugin.java').text = 'package example; public class JavaPlugin {}'
        new File(example, 'JavaService.java').text = '''
            package example;
            @grails.artefact.Artefact("Service") public class JavaService {}
        '''
        File service = new File(projectDir, 'src/main/groovy/example/KeepService.groovy')
        service.text = service.text.replace('class KeepService', "@grails.artefact.Artefact('Service') class KeepService")
        // Stand in for the aggregating processor, just as the fixture's transform stands in for groovyc.
        new File(projectDir, 'build.gradle') << '''
            dependencies { annotationProcessor project(':registrar') }
            tasks.named('compileGroovy', GroovyCompile) { options.annotationProcessorPath = files() }
            tasks.named('compileJava', JavaCompile) {
                doLast { task ->
                    assert task.options.allCompilerArgs.contains('-Agrails.plugin.stageDescriptors=true')
                    def stage = new File(task.options.generatedSourceOutputDirectory.get().asFile, 'META-INF/grails')
                    def dir = new File(stage, 'plugins/javaProbe')
                    dir.mkdirs()
                    new File(stage, 'plugins.imports').text = '# Generated by the Grails compiler. Do not edit.\\njavaProbe\\n'
                    new File(dir, 'plugin.json').text = '{"schemaVersion":1,"name":"javaProbe","class":"example.JavaPlugin","basePackages":["example"],"pluginExcludes":["example/JavaService"]}'
                }
            }
        '''
        File transform = new File(projectDir, 'registrar/src/main/groovy/registrar/DescribePlugins.groovy')
        transform.text = transform.text.replace('"schemaVersion": 1', '"autoConfigurations": ["example.Audit"], "schemaVersion": 1')
        File imports = new File(projectDir, 'build/classes/groovy/main/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
        File javaDescriptor = new File(projectDir, "$GENERATED/plugins/javaProbe/plugin.json")

        when:
        executeTask('compileGroovy')

        then:
        imports.readLines() == ['example.Audit']
        descriptor(projectDir).providedClasses == ['example.JavaService', 'example.KeepService']
        javaDescriptor.withReader { PluginDefinition.read('javaProbe', it) }.providedClasses == ['example.KeepService']

        when:
        assert new File(projectDir, 'src/main/groovy/example/ProbeGrailsPlugin.groovy').delete()
        executeTask('compileGroovy')
        String incremental = javaDescriptor.text

        then:
        !imports.exists()
        new File(projectDir, 'build/classes/java/main/example/Audit.class').isFile()

        when:
        executeTask('clean')
        executeTask('compileGroovy')

        then:
        javaDescriptor.text == incremental
        !imports.exists()
    }

    void 'pure Java plugin jar contains a single AutoConfiguration.imports when the project supplies one'() {
        given: 'a pure Java plugin project with no Groovy sources, an annotation processor, and a hand-authored imports file'
        File projectDir = setupTestResourceProject('plugin-descriptor-reconcile').projectDir
        assert new File(projectDir, 'src/main/groovy').deleteDir()
        File javaDir = new File(projectDir, 'src/main/java/example')
        javaDir.mkdirs()
        new File(javaDir, 'AlphaAutoConfiguration.java').text = 'package example; public class AlphaAutoConfiguration {}'
        new File(javaDir, 'BetaAutoConfiguration.java').text = 'package example; public class BetaAutoConfiguration {}'
        new File(javaDir, 'AlphaJavaPlugin.java').text = 'package example; public class AlphaJavaPlugin {}'
        new File(javaDir, 'BetaJavaPlugin.java').text = 'package example; public class BetaJavaPlugin {}'

        File handAuthored = new File(projectDir,
                'src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
        handAuthored.parentFile.mkdirs()
        handAuthored.text = 'example.AlphaAutoConfiguration\nexample.BetaAutoConfiguration\n'

        new File(projectDir, 'build.gradle') << '''
            dependencies { annotationProcessor project(':registrar') }
            tasks.named('compileJava', JavaCompile) {
                doLast { task ->
                    List<String> args = task.options.allCompilerArgs
                    assert !args.contains('-Agrails.plugin.stageDescriptors=true')
                    String importsArg = args.find { it.startsWith('-Agrails.plugin.autoConfigImports=') }
                    File outImports = new File(task.destinationDirectory.get().asFile,
                            'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
                    boolean hasHandAuthored = importsArg != null &&
                            importsArg.substring('-Agrails.plugin.autoConfigImports='.length())
                                    .split(java.util.regex.Pattern.quote(File.pathSeparator))
                                    .any { new File(it).isFile() }
                    if (!hasHandAuthored) {
                        outImports.parentFile.mkdirs()
                        outImports.text = 'example.AlphaAutoConfiguration\\nexample.BetaAutoConfiguration\\n'
                    }
                }
            }
        '''

        when: 'building jar with the hand-authored imports file present'
        BuildResult withHandAuthored = executeTask('jar', ['-PpluginProject'])
        File jarFile = new File(projectDir, 'build/libs').listFiles().find { it.name.endsWith('.jar') }
        List<String> entries = []
        String jarImportsText
        new java.util.jar.JarFile(jarFile).withCloseable { jar ->
            jar.entries().each { entry ->
                if (entry.name == 'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports') {
                    entries << entry.name
                    jarImportsText = jar.getInputStream(entry).getText('UTF-8')
                }
            }
        }

        then: 'jar succeeds with a single AutoConfiguration.imports entry and no duplicate in classes output'
        withHandAuthored.task(':jar').outcome == TaskOutcome.SUCCESS
        entries.size() == 1
        jarImportsText.readLines() == ['example.AlphaAutoConfiguration', 'example.BetaAutoConfiguration']
        !new File(projectDir, 'build/classes/java/main/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').exists()

        when: 'the hand-authored imports file is removed and jar is built again'
        assert handAuthored.delete()
        BuildResult withoutHandAuthored = executeTask('jar', ['-PpluginProject'])
        List<String> generatedEntries = []
        new java.util.jar.JarFile(jarFile).withCloseable { jar ->
            jar.entries().each { entry ->
                if (entry.name == 'META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports') {
                    generatedEntries << entry.name
                }
            }
        }

        then: 'compileJava reruns, emits the generated imports file, and jar still contains a single entry'
        withoutHandAuthored.task(':compileJava').outcome == TaskOutcome.SUCCESS
        withoutHandAuthored.task(':jar').outcome == TaskOutcome.SUCCESS
        generatedEntries.size() == 1
        new File(projectDir, 'build/classes/java/main/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').isFile()
    }

    void 'generated resource directories under build do not create implicit or circular compile dependencies'() {
        given: 'a plugin project with generated build resources (both unlinked and post-compile) and a custom hand-authored resource dir'
        File projectDir = setupTestResourceProject('plugin-descriptor-reconcile').projectDir
        File extraImports = new File(projectDir,
                'src/extra-resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports')
        extraImports.parentFile.mkdirs()
        extraImports.text = 'example.CustomAutoConfiguration\n'
        File transform = new File(projectDir, 'registrar/src/main/groovy/registrar/DescribePlugins.groovy')
        transform.text = transform.text.replace('"schemaVersion": 1', '"autoConfigurations": ["example.GeneratedAutoConfiguration"], "schemaVersion": 1')
        new File(projectDir, 'build.gradle') << '''
            def generatedDir = layout.buildDirectory.dir('version-info')
            def writeGenerated = tasks.register('writeGeneratedInfo') {
                outputs.dir(generatedDir)
                doLast {
                    File dir = generatedDir.get().asFile
                    dir.mkdirs()
                    new File(dir, 'info.properties').text = 'version=1.0\\n'
                }
            }
            def postCompileGenerated = tasks.register('writePostCompileInfo') {
                dependsOn('compileGroovy')
                def outDir = layout.buildDirectory.dir('post-compile-info')
                outputs.dir(outDir)
                doLast {
                    File dir = outDir.get().asFile
                    dir.mkdirs()
                    new File(dir, 'post.properties').text = 'post=true\\n'
                }
            }
            sourceSets.main.resources.srcDir('src/extra-resources')
            sourceSets.main.resources.srcDir(generatedDir)
            sourceSets.main.resources.srcDir(postCompileGenerated)
            tasks.named('processResources') { dependsOn(writeGenerated) }
        '''

        when: 'building the plugin jar (running compileGroovy, both generated resource tasks, and jar)'
        BuildResult first = executeTask('jar', ['-PpluginProject'])

        then: 'compilation succeeds without implicit or circular dependencies, and the custom hand-authored imports file is honored'
        first.task(':compileGroovy').outcome == TaskOutcome.SUCCESS
        first.task(':writeGeneratedInfo').outcome == TaskOutcome.SUCCESS
        first.task(':writePostCompileInfo').outcome == TaskOutcome.SUCCESS
        first.task(':jar').outcome == TaskOutcome.SUCCESS
        !new File(projectDir, 'build/classes/groovy/main/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports').exists()

        when: 'running jar again to verify configuration cache reuse'
        BuildResult second = executeTask('jar', ['-PpluginProject'])

        then:
        second.output.contains('Reusing configuration cache.')
        second.task(':jar').outcome == TaskOutcome.UP_TO_DATE
    }

    private static PluginDefinition descriptor(File projectDir) {
        new File(projectDir, "$GENERATED/plugins/probe/plugin.json").withReader('UTF-8') { Reader reader ->
            PluginDefinition.read('probe', reader)
        }
    }
}
