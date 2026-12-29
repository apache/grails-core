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
package org.grails.gradle.plugin.commands

import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

import org.gradle.api.Project
import org.gradle.api.artifacts.Dependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

import org.apache.grails.gradle.model.cli.ToolBuildNames
import org.apache.grails.gradle.model.cli.ToolDescriptor
import org.grails.gradle.plugin.core.GrailsExtension

/**
 * The protected methods the command line plugin keeps for a plugin that extends it, from the time the
 * companions of plugins had one kind: each gives for the companion {@code -cli} what the plugin itself
 * finds for it.
 */
class CliPluginSubclassSpec extends Specification {

    @TempDir
    File directory

    def "a plugin that extends the command line plugin finds the companion -cli a jar of a dependency advertises"() {
        given:
        File repository = new File(directory, 'repository')
        File pluginDirectory = new File(repository, 'org/example/audit/2.1')
        pluginDirectory.mkdirs()
        new File(pluginDirectory, 'audit-2.1.pom').text = '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>' +
                '<groupId>org.example</groupId><artifactId>audit</artifactId><version>2.1</version></project>'
        jar(new File(pluginDirectory, 'audit-2.1.jar'), [(ToolBuildNames.CLI_ARTIFACT_MANIFEST_ATTRIBUTE): 'org.example:audit-cli'], [:])
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'application')).build()
        project.repositories.maven { MavenArtifactRepository maven -> maven.url = repository.toURI() }
        project.pluginManager.apply('java')
        project.dependencies.add('implementation', 'org.example:audit:2.1')
        ResolvedArtifactResult artifact = project.configurations.getByName('runtimeClasspath').incoming.artifacts.artifacts.first()

        when:
        Dependency companion = new ExtendedCliPlugin().advertisedBy(project, artifact)

        then:
        "${companion.group}:${companion.name}:${companion.version}" == 'org.example:audit-cli:2.1'
    }

    def "a plugin that extends the command line plugin binds the companion -cli of a project of the build to its capability"() {
        given:
        Project root = ProjectBuilder.builder().withProjectDir(new File(directory, 'root')).build()
        Project companion = ProjectBuilder.builder().withParent(root).withName('audit').withProjectDir(new File(directory, 'root/audit')).build()
        companion.group = 'org.example'
        companion.pluginManager.apply('java-library')
        companion.extensions.extraProperties.set(ToolBuildNames.CLI_ARTIFACT_ID_PROPERTY, 'audit-tools')
        root.pluginManager.apply('java')
        root.dependencies.add('implementation', root.project(':audit'))
        ProjectComponentIdentifier identifier = (ProjectComponentIdentifier) root.configurations.getByName('runtimeClasspath')
                .incoming.resolutionResult.root.dependencies.first().selected.id

        when:
        ProjectDependency bound = (ProjectDependency) new ExtendedCliPlugin().companionOf(root, identifier)

        then:
        bound.path == ':audit'
        bound.requestedCapabilities.collect { "${it.group}:${it.name}".toString() } == ['org.example:audit-tools']
    }

    def "a plugin that extends the command line plugin reads the classes of the tools of grailsCliClasspath"() {
        given:
        File tools = new File(directory, 'tools.jar')
        jar(tools, [:], [(CommandProjectSpecification.CLI_FACTORIES): "${ToolDescriptor.FACTORIES_KEY_TOOL}=com.example.AuditTool\n" +
                "${CommandProjectSpecification.COMMAND_KEY}=com.example.PurgeCommand\n"])
        Project project = ProjectBuilder.builder().withProjectDir(new File(directory, 'application')).build()
        project.pluginManager.apply('java')
        project.pluginManager.apply(GrailsCliGradlePlugin)
        project.extensions.getByType(GrailsExtension).cliAutoProvision.set(false)
        project.dependencies.add('grailsCli', project.files(tools))

        expect:
        new ExtendedCliPlugin().commandsOf(project) as Set == ['com.example.AuditTool', 'com.example.PurgeCommand'] as Set
    }

    private static void jar(File file, Map<String, String> attributes, Map<String, String> entries) {
        Manifest manifest = new Manifest()
        manifest.mainAttributes.put(Attributes.Name.MANIFEST_VERSION, '1.0')
        attributes.each { String name, String value -> manifest.mainAttributes.putValue(name, value) }
        file.withOutputStream { OutputStream output ->
            JarOutputStream jar = new JarOutputStream(output, manifest)
            entries.each { String path, String content ->
                jar.putNextEntry(new JarEntry(path))
                jar.write(content.getBytes('UTF-8'))
                jar.closeEntry()
            }
            jar.close()
        }
    }

    /** A plugin of a build that extends the command line plugin and uses what it keeps for that. */
    static class ExtendedCliPlugin extends GrailsCliGradlePlugin {

        Dependency advertisedBy(Project project, ResolvedArtifactResult artifact) {
            findAdvertisedCliArtifact(project, artifact)
        }

        Dependency companionOf(Project project, ProjectComponentIdentifier identifier) {
            findProjectCliCompanion(project, identifier)
        }

        Collection<String> commandsOf(Project project) {
            loadCommandNamesFromCliClasspath(project)
        }
    }
}
