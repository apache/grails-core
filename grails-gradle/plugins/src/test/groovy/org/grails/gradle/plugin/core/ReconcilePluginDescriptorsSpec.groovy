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
import javax.tools.ToolProvider

import org.gradle.api.Project
import org.gradle.api.tasks.compile.GroovyCompile
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

import grails.plugins.metadata.PluginDefinition
import org.apache.grails.plugin.descriptor.PluginDescriptorWriter

class ReconcilePluginDescriptorsSpec extends Specification {

    @TempDir
    File projectDir

    Project project
    GroovyCompile compileGroovy
    File classesDir
    File stubsDir

    def setup() {
        project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        classesDir = new File(projectDir, 'build/classes/groovy/main')
        classesDir.mkdirs()
        stubsDir = new File(projectDir, 'stubs')
        stubsDir.mkdirs()
        compileStub('grails/plugins/metadata/GrailsPluginDescriptor.java', '''
            package grails.plugins.metadata;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME)
            @Target(ElementType.TYPE)
            public @interface GrailsPluginDescriptor {
                String name() default "";
                String grailsVersion() default "";
                String[] dependsOn() default {};
            }
        ''')
        compileStub('grails/artefact/Artefact.java', '''
            package grails.artefact;
            import java.lang.annotation.*;
            @Retention(RetentionPolicy.RUNTIME)
            @Target(ElementType.TYPE)
            public @interface Artefact { String value(); }
        ''')
        compileGroovy = project.tasks.register('compileGroovy', GroovyCompile) { GroovyCompile task ->
            task.destinationDirectory.set(classesDir)
        }.get()
    }

    void 'prunes a deleted artefact from plugin.json and deletes descriptors when the last plugin is removed'() {
        given:
        compilePluginClass('example.AlphaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name="alpha")')
        compileArtefactClass('example.KeepService', 'Service')
        compileArtefactClass('example.GoneService', 'Service')
        def initial = PluginDescriptorWriter.scan(Collections.singleton(classesDir)).definitions('1.2.3', null)
        PluginDescriptorWriter.writeDescriptors(initial, List.<File>of(), classesDir)

        ReconcilePluginDescriptors action = new ReconcilePluginDescriptors(compileGroovy.destinationDirectory)

        when: 'nothing was deleted, the action leaves descriptors untouched'
        long beforeModified = new File(classesDir, 'META-INF/grails/plugins/alpha/plugin.json').lastModified()
        action.execute(project.tasks.register('otherTask').get())

        then:
        new File(classesDir, 'META-INF/grails/plugins/alpha/plugin.json').lastModified() == beforeModified

        when: 'an artefact class is deleted without recompiling'
        Files.delete(new File(classesDir, 'example/GoneService.class').toPath())
        action.execute(project.tasks.register('nonAbstractCompileTask').get())

        then: 'plugin.json is reconciled without requiring the task to be an AbstractCompile'
        def updated = new File(classesDir, 'META-INF/grails/plugins/alpha/plugin.json').withReader('UTF-8') {
            PluginDefinition.read('alpha', it)
        }
        updated.pluginVersion == '1.2.3'
        updated.providedClasses == ['example.KeepService']

        when: 'the plugin class itself is deleted'
        Files.delete(new File(classesDir, 'example/AlphaPlugin.class').toPath())
        action.execute(compileGroovy)

        then: 'its descriptor directory and plugins.imports are removed'
        !new File(classesDir, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH).exists()
        !new File(classesDir, 'META-INF/grails/plugins/alpha').exists()
    }

    void 'removing an artefact leaves the rest of the descriptor as a clean compilation writes it: #annotation'() {
        given: 'a plugin the compiler described against another patch release than the one the build runs on'
        compilePluginClass('example.AlphaPlugin', "@grails.plugins.metadata.GrailsPluginDescriptor(name = \"alpha\"${annotation})")
        compileArtefactClass('example.KeepService', 'Service')
        compileArtefactClass('example.GoneService', 'Service')
        compileArtefactClass('example.OnlyTagLib', 'TagLib')
        writeAsCompiler('1.2.3', '10.0.3')

        expect:
        with(descriptor('alpha')) {
            it.grailsVersionRange == grailsVersionRange
            it.dependsOn == dependsOn
            artefactsByType == [Service: ['example.GoneService', 'example.KeepService'], TagLib: ['example.OnlyTagLib']]
        }

        when: 'the only change is deleted artefacts, the last of its type among them, so the compiler does not run'
        Files.delete(new File(classesDir, 'example/GoneService.class').toPath())
        Files.delete(new File(classesDir, 'example/OnlyTagLib.class').toPath())
        reconcile()
        String reconciled = descriptorFile('alpha').text

        then:
        with(descriptor('alpha')) {
            it.grailsVersionRange == grailsVersionRange
            it.dependsOn == dependsOn
            artefactsByType == [Service: ['example.KeepService']]
        }

        when: 'the same classes are compiled from scratch'
        writeAsCompiler('1.2.3', '10.0.3')

        then:
        descriptorFile('alpha').text == reconciled

        where:
        annotation                                                                          || grailsVersionRange   | dependsOn
        ''                                                                                  || '>=10.0.0-0'         | [:]
        ', grailsVersion = ">=10.0.2 <11.0.0-0"'                                            || '>=10.0.2 <11.0.0-0' | [:]
        ', grailsVersion = ">=${grails.version}", dependsOn = {"core:>=${grails.version}"}' || '>=10.0.3'           | [core: '>=10.0.3']
    }

    void 'removing one of two plugins keeps the other and the configuration file the compiler copied beside it'() {
        given:
        compilePluginClass('example.AlphaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name = "alpha")')
        compilePluginClass('example.BetaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name = "beta")')
        compileArtefactClass('example.KeepService', 'Service')
        writeAsCompiler('1.2.3', '10.0.3')
        String beta = descriptorFile('beta').text
        File betaConfig = new File(descriptorFile('beta').parentFile, 'plugin.yml')
        betaConfig.text = 'beta: true'

        when:
        Files.delete(new File(classesDir, 'example/AlphaPlugin.class').toPath())
        reconcile()

        then:
        new File(classesDir, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH).readLines() ==
                [PluginDescriptorWriter.GENERATED_HEADER, 'beta']
        !descriptorFile('alpha').parentFile.exists()
        descriptorFile('beta').text == beta
        betaConfig.text == 'beta: true'

        when: 'the same classes are compiled from scratch'
        writeAsCompiler('1.2.3', '10.0.3')

        then:
        descriptorFile('beta').text == beta
    }

    void 'nothing is deleted when a descriptor cannot be read'() {
        given:
        compilePluginClass('example.AlphaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name = "alpha")')
        compilePluginClass('example.BetaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name = "beta")')
        writeAsCompiler('1.2.3', '10.0.3')
        Files.delete(new File(classesDir, 'example/AlphaPlugin.class').toPath())
        descriptorFile('beta').text = 'damaged'

        when:
        reconcile()

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('beta')
        descriptorFile('alpha').isFile()
    }

    void 'a plugins.imports the compiler did not write is left alone'() {
        given:
        File imports = new File(classesDir, PluginDescriptorWriter.PLUGINS_IMPORTS_PATH)
        imports.parentFile.mkdirs()
        imports.text = 'handWritten\n'

        when:
        reconcile()

        then:
        imports.text == 'handWritten\n'
    }

    void 'switching plugin configuration format removes the stale generated copy without cleaning'() {
        given:
        compilePluginClass('example.AlphaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name = "alpha")')
        File configDir = new File(projectDir, 'grails-app/conf')
        configDir.mkdirs()
        File yml = new File(configDir, 'plugin.yml')
        File groovy = new File(configDir, 'plugin.groovy')
        yml.text = 'alpha: true\n'
        List<PluginDefinition> definitions = PluginDescriptorWriter.scan(Collections.singleton(classesDir)).definitions(
                '1.0.0', '10.0.3', PluginDefinition.defaultGrailsVersionRange('10.0.3'))

        when: 'compiled initially with plugin.yml'
        PluginDescriptorWriter.writeDescriptors(definitions, [yml, groovy], classesDir)

        then:
        new File(descriptorFile('alpha').parentFile, 'plugin.yml').text == 'alpha: true\n'
        !new File(descriptorFile('alpha').parentFile, 'plugin.groovy').exists()

        when: 'switched to plugin.groovy in the same output directory'
        assert yml.delete()
        groovy.text = 'alpha = true\n'
        PluginDescriptorWriter.writeDescriptors(definitions, [yml, groovy], classesDir)

        then: 'the stale plugin.yml is removed and only plugin.groovy remains'
        !new File(descriptorFile('alpha').parentFile, 'plugin.yml').exists()
        new File(descriptorFile('alpha').parentFile, 'plugin.groovy').text == 'alpha = true\n'

        when: 'switched back passing only the single existing file'
        assert groovy.delete()
        yml.text = 'alpha: 2\n'
        PluginDescriptorWriter.writeDescriptors(definitions, [yml], classesDir)

        then: 'the stale plugin.groovy copy is removed too'
        new File(descriptorFile('alpha').parentFile, 'plugin.yml').text == 'alpha: 2\n'
        !new File(descriptorFile('alpha').parentFile, 'plugin.groovy').exists()
    }

    /** Writes the descriptors the way both compilers do, for a plugin compiled against the given Grails version. */
    private void writeAsCompiler(String pluginVersion, String grailsVersion) {
        PluginDescriptorWriter.writeDescriptors(
                PluginDescriptorWriter.scan(Collections.singleton(classesDir)).definitions(
                        pluginVersion, grailsVersion, PluginDefinition.defaultGrailsVersionRange(grailsVersion)),
                List.<File>of(), classesDir)
    }

    private void reconcile() {
        new ReconcilePluginDescriptors(compileGroovy.destinationDirectory).execute(compileGroovy)
    }

    private File descriptorFile(String pluginName) {
        new File(classesDir, "META-INF/grails/plugins/${pluginName}/plugin.json")
    }

    private PluginDefinition descriptor(String pluginName) {
        descriptorFile(pluginName).withReader('UTF-8') { PluginDefinition.read(pluginName, it) }
    }

    private void compilePluginClass(String fqn, String annotation) {
        String pkg = fqn.substring(0, fqn.lastIndexOf('.'))
        String simple = fqn.substring(fqn.lastIndexOf('.') + 1)
        File src = new File(projectDir, "src/${simple}.java")
        src.parentFile.mkdirs()
        src.text = "package ${pkg}; ${annotation} public class ${simple} {}"
        compileJava(src)
    }

    private void compileArtefactClass(String fqn, String type) {
        String pkg = fqn.substring(0, fqn.lastIndexOf('.'))
        String simple = fqn.substring(fqn.lastIndexOf('.') + 1)
        File src = new File(projectDir, "src/${simple}.java")
        src.parentFile.mkdirs()
        src.text = "package ${pkg}; @grails.artefact.Artefact(\"${type}\") public class ${simple} {}"
        compileJava(src)
    }

    private void compileStub(String path, String content) {
        File src = new File(projectDir, "stub-src/${path}")
        src.parentFile.mkdirs()
        src.text = content
        assert ToolProvider.systemJavaCompiler.run(null, null, null,
                '-proc:none', '-d', stubsDir.path, src.path) == 0
    }

    private void compileJava(File src) {
        assert ToolProvider.systemJavaCompiler.run(null, null, null,
                '-proc:none', '-classpath', stubsDir.path, '-d', classesDir.path, src.path) == 0
    }
}
