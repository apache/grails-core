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
            public @interface GrailsPluginDescriptor { String name() default ""; }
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

    void 'prunes a deleted artefact from plugin.properties and deletes descriptors when the last plugin is removed'() {
        given:
        compilePluginClass('example.AlphaPlugin', '@grails.plugins.metadata.GrailsPluginDescriptor(name="alpha")')
        compileArtefactClass('example.KeepService', 'Service')
        compileArtefactClass('example.GoneService', 'Service')
        def initial = PluginDescriptorWriter.scan(Collections.singleton(classesDir)).definitions('1.2.3', null)
        PluginDescriptorWriter.writeDescriptors(initial, List.<File>of(), classesDir)

        ReconcilePluginDescriptors action = new ReconcilePluginDescriptors(
                compileGroovy.destinationDirectory, project.provider { '1.2.3' }, null)

        when: 'nothing was deleted, the action leaves descriptors untouched'
        long beforeModified = new File(classesDir, 'META-INF/grails/plugins/alpha/plugin.properties').lastModified()
        action.execute(project.tasks.register('otherTask').get())

        then:
        new File(classesDir, 'META-INF/grails/plugins/alpha/plugin.properties').lastModified() == beforeModified

        when: 'an artefact class is deleted without recompiling'
        Files.delete(new File(classesDir, 'example/GoneService.class').toPath())
        action.execute(project.tasks.register('nonAbstractCompileTask').get())

        then: 'plugin.properties is reconciled without requiring the task to be an AbstractCompile'
        def updated = new File(classesDir, 'META-INF/grails/plugins/alpha/plugin.properties').withReader('UTF-8') {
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
