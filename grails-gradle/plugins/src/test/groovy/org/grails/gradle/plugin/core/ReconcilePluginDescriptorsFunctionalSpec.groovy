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

    private static PluginDefinition descriptor(File projectDir) {
        new File(projectDir, "$GENERATED/plugins/probe/plugin.json").withReader('UTF-8') { Reader reader ->
            PluginDefinition.read('probe', reader)
        }
    }
}
