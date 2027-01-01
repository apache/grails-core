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
package grails.ui.command

import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.springframework.context.annotation.Bean
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import grails.boot.config.GrailsAutoConfiguration
import grails.ui.StartedJvmCoverage
import grails.util.Environment
import org.apache.grails.core.cli.ApplicationTool
import org.apache.grails.core.cli.ExecutionContext
import org.apache.grails.core.cli.GrailsApplicationCommand
import org.apache.grails.core.cli.StandaloneTool
import org.apache.grails.core.cli.ToolSupport
import org.apache.grails.gradle.model.cli.JvmOptions
import org.apache.grails.gradle.model.cli.ToolCatalogBuilder
import org.apache.grails.gradle.model.cli.ToolDescriptor

/**
 * A tool that does not start the application, as the {@code runTool} task of a build starts it: by the
 * {@code main} method of {@link GrailsApplicationContextCommandRunner} in a JVM of its own, which runs the
 * tool without the application, injects nothing, and ends with the status of the tool. An application
 * tool says so with {@code startsApplication = false}; a standalone tool never starts it.
 */
class ApplicationToolRunnerForkSpec extends Specification {

    private static final int TIMEOUT_SECONDS = 120

    @TempDir
    File dir

    @Unroll
    def "an application tool that says #how it does not start the application is given its arguments and flags, without the application, and the JVM ends with 0"() {
        when:
        Map result = run(command, 'one', '--flag=value', 'two', '--bare', ToolKindStartedApplication.name)

        then:
        result.ended
        result.exit == 0
        result.out.contains("COMMAND=${command} [one, two] value true context=null injected=null")

        and: 'the class of the application was neither made nor initialized'
        !result.out.contains('APPLICATION')

        where:
        how                       | command
        'with its property'       | 'tool-kind-spec-succeeds'
        'in its constructor'      | 'tool-kind-spec-constructed'
        'with a name of Grails 8' | 'tool-kind-spec-old'
    }

    def "a standalone tool that the build is asked to run is run as a tool the build runs: without the application"() {
        when:
        Map result = run('standalone-kind-spec', 'one', ToolKindFailingApplication.name)

        then:
        result.ended
        result.exit == 0
        result.out.contains('COMMAND=standalone-kind-spec [one] context=false')
        !result.out.contains('APPLICATION')
    }

    def "a tool that does not start the application is run for an application whose context does not load"() {
        when:
        Map result = run('tool-kind-spec-succeeds', ToolKindFailingApplication.name)

        then:
        result.ended
        result.exit == 0
        result.out.contains('COMMAND=tool-kind-spec-succeeds')
        !result.err.contains('Context failed to load')
    }

    def "a tool that starts the application is not run when its context does not load: the application is started for it"() {
        when:
        Map result = run('tool-kind-spec-starts', ToolKindFailingApplication.name)

        then:
        result.ended
        result.exit == 1
        result.err.contains('Context failed to load')
        !result.out.contains('COMMAND=')
    }

    def "the arguments of a file are those of a tool that does not start the application, each as it is"() {
        given:
        File arguments = new File(dir, 'arguments.json')
        arguments.setText('["two words", "--flag=a value", "$HOME"]', 'UTF-8')

        when:
        Map result = run('tool-kind-spec-succeeds', ToolKindStartedApplication.name, "--grails-args-file=${arguments.path}".toString())

        then:
        result.ended
        result.exit == 0
        result.out.contains('COMMAND=tool-kind-spec-succeeds [two words, $HOME] a value null context=null injected=null')
    }

    @Unroll
    def "a tool that does not start the application and #what ends the JVM with 1"() {
        when:
        Map result = run(command, ToolKindStartedApplication.name)

        then:
        result.ended
        result.exit == 1
        result.out.contains("COMMAND=${command}")
        said == null || result.err.contains(said)
        !result.out.contains('APPLICATION')

        where:
        what            | command                        | said
        'returns false' | 'tool-kind-spec-returns-false' | null
        'throws'        | 'tool-kind-spec-throws'        | 'Command execution error: this tool fails on purpose'
    }

    def "a tool that does not start the application renders a template of the project into the project"() {
        given: 'a template, where the templates of a project are'
        File template = new File(dir, 'src/main/templates/artifacts/Report.groovy')
        template.parentFile.mkdirs()
        template.text = 'package ${packageName}\n\nclass ${className}Report {\n}\n'

        when:
        Map result = run('create-tool-kind-report', 'com.example.Sales', ToolKindFailingApplication.name)

        then:
        result.ended
        result.exit == 0
        new File(dir, 'src/main/groovy/com/example/SalesReport.groovy').text == 'package com.example\n\nclass SalesReport {\n}\n'

        when: 'it is given no name'
        result = run('create-tool-kind-report', ToolKindFailingApplication.name)

        then:
        result.ended
        result.exit == 1
        result.err.contains('Usage: create-tool-kind-report <name>')
    }

    def "a tool run by the build is told what the project is, as the command line tells a standalone tool"() {
        given: 'the record of the command line in the directory of the project'
        File record = new File(dir, '.grails/forge.lock.yml')
        record.parentFile.mkdirs()
        record.text = 'format: 1\napplicationType: rest-api\nfeatures:\n- name: views-json\n  source: bundled-pack\n- name: h2\n  source: bundled-pack\n'

        when:
        Map result = run('tool-kind-spec-project', ToolKindStartedApplication.name)

        then:
        result.ended
        result.exit == 0
        result.out.contains('PROJECT=true rest-api [views-json, h2]')
    }

    @Unroll
    def "-Dgrails.env=production among the arguments of a tool that #how is one of them, and does not change the environment the tool runs in"() {
        when: 'the JVM is started as the runTool task starts it, for the environment development'
        Map result = run(command, 'report', '-Dgrails.env=production', ToolKindStartedApplication.name)

        then: 'the tool runs in development, and finds what it was given in the system properties of its command line'
        result.ended
        result.exit == 0
        result.out.readLines().contains("ENVIRONMENT=${command} development given=production remaining=[report] context=${context}".toString())

        where:
        how                                | command                          || context
        'does not start the application'   | 'tool-kind-spec-environment'     || false
        'starts the application'           | 'tool-kind-spec-environment-app' || true
    }

    @Unroll
    def "a command of a jar that was compiled with Grails 9, #what, is found by its name and run with the application, as Grails 9 ran it"() {
        given: 'the jar of a plugin, with the classes of its commands as the compiler of Grails 9 made them'
        File jar = jarCompiledWithGrails9()

        when:
        Map result = run([jar], command, 'one', '--flag=value', ToolKindStartedApplication.name)

        then:
        result.ended
        result.exit == 0
        !result.err.contains('Unable to link application command')
        !result.err.contains('Command execution error')
        result.out.contains('APPLICATION STARTED')
        result.out.readLines().contains(said)

        where:
        what                                                   | command               || said
        'an ApplicationCommand'                                | 'grails9-plain'       || 'COMMAND=grails9-plain described=grails9-plain [one] value context=true'
        'a GrailsApplicationCommand'                           | 'grails9-report'      || 'COMMAND=grails9-report described=of Grails 9 [one] value context=true file=notes.txt'
        'an ApplicationCommand whose class name ends with Tool' | 'grails9-export-tool' || 'COMMAND=grails9-export-tool described=grails9-export-tool [one] value context=true'
    }

    def "a command of a jar that was compiled with Grails 9, whose class name ends with Tool, is not found by the name it would have as a tool"() {
        when:
        Map result = run([jarCompiledWithGrails9()], 'grails9-export', ToolKindStartedApplication.name)

        then:
        result.ended
        result.exit == 1
        result.err.readLines()[0] == 'Command not found for name: grails9-export'
        !result.out.contains('COMMAND=')
    }

    @Unroll
    def "of two commands of a jar compiled with Grails 9, the one that gives itself a name runs by it, as in Grails 9, also where the other is listed by it, and the runner says so: #command"() {
        when:
        Map result = run([jarCompiledWithGrails9()], command, ToolKindStartedApplication.name)

        then:
        result.ended
        result.exit == 0
        result.out.readLines().contains("COMMAND=${ran}".toString())
        result.err.readLines().findAll { String line -> line.startsWith('| Warning') } == (warned ? [CLASS_GIVEN_WARNING] : [])

        where:
        command               || ran                                                  | warned
        'grails9-class-given' || 'grails9-class-given Grails9RunsAsClassGivenCommand' | true
        'grails9-elsewhere'   || 'grails9-elsewhere Grails9ClassGivenCommand'         | false
    }

    private static final String CLASS_GIVEN_WARNING = '| Warning grails9-class-given is listed for example.Grails9ClassGivenCommand, ' +
            'and example.Grails9RunsAsClassGivenCommand gives itself that name: example.Grails9RunsAsClassGivenCommand runs'

    @Unroll
    def "a class that #how and ends with Tool, compiled again with this version, is described, listed and run as the command Grails 9 named it"() {
        given: 'the class compiled from src/cli as the compiler of this version compiles it'
        File classes = compileWithThisVersion("RecompiledExportTool", source)

        when:
        ToolDescriptor.Described descriptor = ToolDescriptor.read('example.RecompiledExportTool',
                new File(classes, ToolDescriptor.location('example.RecompiledExportTool')).bytes)
        ToolCatalogBuilder catalog = new ToolCatalogBuilder()
        catalog.add(ToolCatalogBuilder.ORIGIN_APPLICATION, classes)
        List<String> listed = ((List<Map>) catalog.build().tools)*.name
        Map result = run([classes], 'recompiled-export-tool', ToolKindStartedApplication.name)

        then: 'its descriptor, the catalog and the runner have the name Grails 9 gave it'
        descriptor.name == 'recompiled-export-tool'
        listed == ['recompiled-export-tool']
        result.ended
        result.exit == 0
        result.out.readLines().contains('COMMAND=recompiled-export-tool')

        where:
        how                                   | source
        'implements ApplicationCommand'       | RECOMPILED_COMMAND
        'implements GrailsApplicationCommand' | RECOMPILED_GRAILS_COMMAND
    }

    private static final String RECOMPILED_COMMAND = '''\
        class RecompiledExportTool implements org.apache.grails.core.cli.ApplicationCommand {
            boolean startsApplication = false
            boolean handle(org.apache.grails.core.cli.ExecutionContext executionContext) { println "COMMAND=${name}"; true }
        }
        '''.stripIndent()

    private static final String RECOMPILED_GRAILS_COMMAND = '''\
        class RecompiledExportTool implements org.apache.grails.core.cli.GrailsApplicationCommand {
            boolean startsApplication = false
            boolean handle() { println "COMMAND=${name}"; true }
        }
        '''.stripIndent()

    // compiles a class from src/cli/groovy of a project, with the transformations of this version, as the build of a project compiles it
    private File compileWithThisVersion(String className, String source) {
        File sourceFile = new File(dir, "project/src/cli/groovy/example/${className}.groovy")
        sourceFile.parentFile.mkdirs()
        sourceFile.text = "package example\n${source}"
        File classes = new File(dir, 'project/build/classes/groovy/cli')
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classes
        configuration.classpathList = System.getProperty('java.class.path').split(File.pathSeparator).toList()
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader, configuration))
        unit.addSource(sourceFile)
        unit.compile()
        classes
    }

    // The classes of two commands, compiled against the traits ApplicationCommand and GrailsApplicationCommand
    // as Grails 8 and 9 had them, and registered under the key the companions of those versions have. The traits
    // themselves are not in the jar: the commands run with the traits of this version.
    private File jarCompiledWithGrails9() {
        File classes = new File(dir, 'grails9-classes')
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classes
        configuration.classpathList = System.getProperty('java.class.path').split(File.pathSeparator).toList()
        // without the transformations a jar of the class path registers, among them those of the tools of this
        // version, which the compiler of Grails 9 did not have
        GroovyClassLoader transformations = new GroovyClassLoader(getClass().classLoader) {

            @Override
            Enumeration<URL> getResources(String name) {
                name == 'META-INF/services/org.codehaus.groovy.transform.ASTTransformation' ? Collections.<URL>emptyEnumeration() : super.getResources(name)
            }
        }
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader, configuration), transformations)
        for (String name : ['ApplicationCommand', 'GrailsApplicationCommand']) {
            unit.addSource("${name}.groovy", getClass().getResource("/grails9-command-api/${name}.groovy.txt").getText('UTF-8'))
        }
        unit.addSource('Grails9Commands.groovy', '''
            package example

            import org.apache.grails.core.cli.ApplicationCommand
            import org.apache.grails.core.cli.ExecutionContext
            import org.apache.grails.core.cli.GrailsApplicationCommand

            class Grails9PlainCommand implements ApplicationCommand {

                boolean handle(ExecutionContext executionContext) {
                    println "COMMAND=${name} described=${description} ${executionContext.commandLine.remainingArgs} " +
                            "${executionContext.commandLine.optionValue('flag')} context=${applicationContext != null}"
                    true
                }
            }

            class Grails9ReportCommand implements GrailsApplicationCommand {

                String description = 'of Grails 9'

                boolean handle() {
                    println "COMMAND=${name} described=${description} ${args} ${executionContext.commandLine.optionValue('flag')} " +
                            "context=${applicationContext != null} file=${file('notes.txt').name}"
                    true
                }
            }

            // Grails 9 named it grails9-export-tool
            class Grails9ExportTool implements ApplicationCommand {

                boolean handle(ExecutionContext executionContext) {
                    println "COMMAND=${name} described=${description} ${executionContext.commandLine.remainingArgs} " +
                            "${executionContext.commandLine.optionValue('flag')} context=${applicationContext != null}"
                    true
                }
            }

            // listed by the name its class gives, grails9-class-given, which the next command gives itself
            class Grails9ClassGivenCommand implements ApplicationCommand {

                String getName() {
                    'grails9-elsewhere'
                }

                boolean handle(ExecutionContext executionContext) {
                    println "COMMAND=${name} ${getClass().simpleName}"
                    true
                }
            }

            class Grails9RunsAsClassGivenCommand implements ApplicationCommand {

                String getName() {
                    'grails9-class-given'
                }

                boolean handle(ExecutionContext executionContext) {
                    println "COMMAND=${name} ${getClass().simpleName}"
                    true
                }
            }
        ''')
        unit.compile()
        File jar = new File(dir, 'grails9-plugin-cli.jar')
        new JarOutputStream(new FileOutputStream(jar)).withCloseable { JarOutputStream output ->
            output.putNextEntry(new JarEntry('META-INF/grails-cli.factories'))
            output.write(('org.apache.grails.core.cli.ApplicationCommand=example.Grails9PlainCommand,example.Grails9ReportCommand,' +
                    'example.Grails9ExportTool,example.Grails9ClassGivenCommand,example.Grails9RunsAsClassGivenCommand\n').getBytes('UTF-8'))
            output.closeEntry()
            new File(classes, 'example').eachFile { File file ->
                output.putNextEntry(new JarEntry("example/${file.name}"))
                output.write(file.bytes)
                output.closeEntry()
            }
        }
        assert !new File(classes, 'example').list().toList().isEmpty()
        jar
    }

    private Map run(String... arguments) {
        run([], arguments)
    }

    private Map run(List<File> jars, String... arguments) {
        List<String> command = [new File(System.getProperty('java.home'), 'bin/java').path,
                                '-cp', ([System.getProperty('java.class.path')] + jars*.path).join(File.pathSeparator),
                                '-Dgrails.env=development', "-Dbase.dir=${dir.path}".toString(),
                                GrailsApplicationContextCommandRunner.name]
        command.addAll(1, StartedJvmCoverage.jvmArguments())
        // the options the Grails Gradle plugin gives the task that starts this JVM
        command.addAll(1, JvmOptions.of(Runtime.version().feature()))
        command.addAll(arguments.toList())
        File out = new File(dir, 'out.txt')
        File err = new File(dir, 'err.txt')
        Process process = new ProcessBuilder(command).directory(dir).redirectOutput(out).redirectError(err).start()
        boolean ended = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!ended) {
            process.destroyForcibly().waitFor()
        }
        [ended: ended, exit: ended ? process.exitValue() : null, out: out.text, err: err.text]
    }
}

class ToolKindStartedApplication extends GrailsAutoConfiguration {

    static {
        println 'APPLICATION INITIALIZED'
    }

    ToolKindStartedApplication() {
        println 'APPLICATION STARTED'
    }
}

class ToolKindFailingApplication extends GrailsAutoConfiguration {

    @Bean
    Runnable failing() {
        throw new IllegalStateException('this context fails on purpose')
    }
}

class ToolKindSpecSucceedsTool implements ApplicationTool {

    boolean startsApplication = false

    Object grailsApplication

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "COMMAND=${name} ${executionContext.commandLine.remainingArgs} ${executionContext.commandLine.optionValue('flag')} " +
                "${executionContext.commandLine.optionValue('bare')} context=${applicationContext} injected=${grailsApplication}"
        true
    }
}

class ToolKindSpecConstructedTool implements ApplicationTool {

    Object grailsApplication

    ToolKindSpecConstructedTool() {
        startsApplication = false
    }

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "COMMAND=${name} ${executionContext.commandLine.remainingArgs} ${executionContext.commandLine.optionValue('flag')} " +
                "${executionContext.commandLine.optionValue('bare')} context=${applicationContext} injected=${grailsApplication}"
        true
    }
}

class ToolKindSpecOldCommand implements GrailsApplicationCommand {

    boolean startsApplication = false

    Object grailsApplication

    boolean handle() {
        println "COMMAND=${name} ${args} ${executionContext.commandLine.optionValue('flag')} " +
                "${executionContext.commandLine.optionValue('bare')} context=${applicationContext} injected=${grailsApplication}"
        true
    }
}

class ToolKindSpecStartsTool implements ApplicationTool {

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "COMMAND=${name}"
        true
    }
}

class StandaloneKindSpecTool implements StandaloneTool {

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "COMMAND=${name} ${executionContext.commandLine.remainingArgs} context=${metaClass.hasProperty(this, 'applicationContext') != null}"
        true
    }
}

class ToolKindSpecReturnsFalseTool implements ApplicationTool {

    boolean startsApplication = false

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "COMMAND=${name}"
        false
    }
}

class ToolKindSpecThrowsTool implements ApplicationTool {

    boolean startsApplication = false

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "COMMAND=${name}"
        throw new IllegalStateException('this tool fails on purpose')
    }
}

class ToolKindSpecProjectTool implements ApplicationTool {

    boolean startsApplication = false

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "PROJECT=${executionContext.project.recorded} ${executionContext.project.applicationType} ${executionContext.project.features}"
        true
    }
}

class ToolKindSpecEnvironmentTool implements ApplicationTool {

    boolean startsApplication = false

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "ENVIRONMENT=${name} ${Environment.current.name} given=${executionContext.commandLine.systemProperties.getProperty(Environment.KEY)} " +
                "remaining=${executionContext.commandLine.remainingArgs} context=${applicationContext != null}"
        true
    }
}

class ToolKindSpecEnvironmentAppTool implements ApplicationTool {

    @Override
    boolean handle(ExecutionContext executionContext) {
        println "ENVIRONMENT=${name} ${Environment.current.name} given=${executionContext.commandLine.systemProperties.getProperty(Environment.KEY)} " +
                "remaining=${executionContext.commandLine.remainingArgs} context=${applicationContext != null}"
        true
    }
}

/**
 * The tool the guide shows for a tool that renders a template without the application.
 */
class CreateToolKindReportTool implements ApplicationTool, ToolSupport {

    boolean startsApplication = false

    String description = 'Creates a report class from a template'

    boolean handle() {
        if (!args) {
            System.err.println('Usage: create-tool-kind-report <name>')
            return false
        }
        def model = model(args[0])
        render template: template('artifacts/Report.groovy'),
               destination: file("src/main/groovy/${model.packagePath}/${model.simpleName}Report.groovy"),
               model: model
        true
    }
}
