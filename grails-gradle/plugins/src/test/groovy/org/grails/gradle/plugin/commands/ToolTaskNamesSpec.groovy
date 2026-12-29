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

import org.gradle.testkit.runner.BuildResult

import org.apache.grails.gradle.model.cli.ToolDescriptor

/**
 * A tool of a companion of a plugin gets a Gradle task of its own, named after the name the tool has by
 * the name of its class: the suffix {@code Tool} is taken off, or the suffix {@code Command} when the
 * class does not end with {@code Tool}, so that a class renamed from {@code DbmUpdateCommand} to
 * {@code DbmUpdateTool} keeps its task {@code dbmUpdate} and its name {@code dbm-update}. A command
 * of a companion of Grails 8 or 9 keeps the name those versions gave it, which only loses
 * {@code Command}, and a tool with a descriptor has the name of its descriptor, as the catalog lists them.
 */
class ToolTaskNamesSpec extends CommandProjectSpecification {

    def "a tool registered by a companion has a task named after the name of the tool, whichever suffix its class has"() {
        given: 'a companion that registers tools under the key of the tool contract and under the key of Grails 8 and 9'
        setupCommandProject('''
            dependencies {
                grailsCli 'org.example:tools-cli:1.0'
            }
        ''')
        publish('org.example', 'tools-cli', '1.0', [(CLI_FACTORIES):
                "${ToolDescriptor.FACTORIES_KEY_TOOL}=com.example.DbmUpdateTool,com.example.ToolTool,com.example.UrlMappingsReportTool\n" +
                "${COMMAND_KEY}=com.example.HelloWorldCommand,com.example.S2QuickstartCommand\n"])

        when:
        BuildResult update = executeTask('dbmUpdate', ['--arg=changelog.groovy'])
        BuildResult tool = executeTask('tool')
        BuildResult hello = executeTask('helloWorld')
        BuildResult quickstart = executeTask('s2Quickstart', ['-Pargs=com.example User Role'])

        then: 'each task runs its tool by the name the tool has'
        arguments(update) == ['dbm-update', 'changelog.groovy', 'example.Application']
        arguments(tool) == ['tool', 'example.Application']
        arguments(hello) == ['hello-world', 'example.Application']
        arguments(quickstart) == ['s2-quickstart', 'com.example', 'User', 'Role', 'example.Application']

        when:
        BuildResult tasks = executeTask('tasks', ['--group=Grails'])

        then: 'no task carries the suffix of the class'
        List<String> names = tasks.output.readLines().findAll { String line -> line.contains(' - ') }.collect { String line -> line.substring(0, line.indexOf(' - ')) }
        names.containsAll(['dbmUpdate', 'tool', 'urlMappingsReport', 'helloWorld', 's2Quickstart'])
        names.intersect(['dbmUpdateTool', 'toolTool', 'urlMappingsReportTool', 'helloWorldCommand', 's2QuickstartCommand']).isEmpty()

        and: 'the description names the tool'
        tasks.output.contains('dbmUpdate - Runs the tool dbm-update')
    }

    def "a command of a companion of Grails 9 keeps the name and the task Grails 9 gave it, and a tool with a descriptor is named by its descriptor"() {
        given: 'a companion of Grails 9, whose command ExportTool is registered under the key of Grails 8 and 9 alone, and one of this version'
        setupCommandProject('''
            dependencies {
                grailsCli 'org.example:old-tools-cli:1.0'
                grailsCli 'org.example:new-tools-cli:1.0'
            }
        ''')
        publish('org.example', 'old-tools-cli', '1.0', [(CLI_FACTORIES): registrations('com.example.ExportTool')])
        publish('org.example', 'new-tools-cli', '1.0', [
                (CLI_FACTORIES): "${ToolDescriptor.FACTORIES_KEY_TOOL}=com.example.RecompiledExportTool,com.example.AuditTool\n",
                // a command that implements ApplicationCommand and was compiled with this version, which keeps its name in its descriptor
                (descriptorPath('com.example.RecompiledExportTool')): descriptor('com.example.RecompiledExportTool', 'recompiled-export-tool'),
                (descriptorPath('com.example.AuditTool')): descriptor('com.example.AuditTool', 'audit-report'),
        ])

        when:
        BuildResult export = executeTask('exportTool')
        BuildResult recompiled = executeTask('recompiledExportTool')
        BuildResult audit = executeTask('auditReport')
        BuildResult tasks = executeTask('tasks', ['--group=Grails'])

        then: 'each task runs its tool by the name the catalog lists it by and the tool has'
        arguments(export) == ['export-tool', 'example.Application']
        arguments(recompiled) == ['recompiled-export-tool', 'example.Application']
        arguments(audit) == ['audit-report', 'example.Application']

        and: 'no task has the name the class would give a tool'
        List<String> names = tasks.output.readLines().findAll { String line -> line.contains(' - ') }.collect { String line -> line.substring(0, line.indexOf(' - ')) }
        names.containsAll(['exportTool', 'recompiledExportTool', 'auditReport'])
        names.intersect(['export', 'recompiledExport', 'audit']).isEmpty()
    }

    def "a tool registered by a jar on the class path of the build script has a task named after the name of the tool, in each project with Java"() {
        given: 'a jar beside the Grails Gradle plugin that registers tools, one of them under both keys'
        setupCommandProject()
        File tools = new File(projectDir, 'build-script-tools.jar')
        writeJar(tools, [
                (CLI_FACTORIES): "${ToolDescriptor.FACTORIES_KEY_TOOL}=com.example.LegacyReportTool,com.example.PurgeCommand\n" +
                        "${COMMAND_KEY}=com.example.PurgeCommand,com.example.ArchiveCommand\n",
                (descriptorPath('com.example.LegacyReportTool')): descriptor('com.example.LegacyReportTool', 'report-of-the-script'),
        ])
        runner.withPluginClasspath(pluginClasspath() + tools)

        and: 'a project of the build without Java'
        projectFile('companion/build.gradle', '''
            plugins {
                id 'org.apache.grails.gradle.grails-cli'
            }
        ''')

        when:
        BuildResult report = executeTask('reportOfTheScript')
        BuildResult purge = executeTask('purge', ['--arg=all'])
        BuildResult archive = executeTask('archive')
        BuildResult companion = executeTask(':companion:tasks', ['--all'])

        then: 'each task runs its tool by the name the tool has'
        arguments(report) == ['report-of-the-script', 'example.Application']
        arguments(purge) == ['purge', 'all', 'example.Application']
        arguments(archive) == ['archive', 'example.Application']

        and: 'the project without Java has no task of a tool'
        !companion.output.contains('reportOfTheScript')
        !companion.output.contains('purge')

        cleanup:
        runner?.withPluginClasspath()
    }

    // the class path the Grails Gradle plugin is tested with, as TestKit gives it to a build
    private List<File> pluginClasspath() {
        Properties metadata = new Properties()
        getClass().classLoader.getResourceAsStream('plugin-under-test-metadata.properties').withCloseable { InputStream input -> metadata.load(input) }
        metadata.getProperty('implementation-classpath').split(File.pathSeparator).collect { String path -> new File(path) }
    }
}
