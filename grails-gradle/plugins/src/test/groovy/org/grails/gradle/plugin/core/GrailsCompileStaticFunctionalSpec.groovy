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

import java.util.regex.Pattern

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

/**
 * Covers where the {@code grails { compileStatic { } }} opt-ins for artefacts are published in a build.
 *
 * @since 9.0
 */
class GrailsCompileStaticFunctionalSpec extends GradleSpecification {

    void 'the compiler gets configured opt-ins and the project records only configured entries, with #arguments'() {
        given:
        File projectDir = setupTestResourceProject('compile-static-artefacts').projectDir

        when:
        String output = executeTask('inspectCompileStatic', arguments).output

        then:
        output.contains("COMPILER=${expected.collect { k, v -> "-Dgrails.compile.artefacts.${k}.static=${v}" }}")

        and: 'that JVM compiles changed classes of exploded plugins too, so it reads what each project recorded'
        output.contains('RUNNING_APPLICATION=[]')
        output.contains("RECORDED=${expected}")

        and: 'a plugin records its own configured options, whatever the application has'
        output.contains('PLUGIN_RECORDED=[services:true]')
        output.contains('OWNERS=[true, true]')

        and: 'the running application JVM is given both the application and moved plugin options file paths'
        List<File> publishedOptionsFiles = optionsFilesFromOutput(output)
        publishedOptionsFiles.collect { it.canonicalFile }.containsAll([
                new File(projectDir, 'build/grails-compile-static.properties').canonicalFile,
                new File(projectDir, 'plugin/output/grails-compile-static.properties').canonicalFile
        ])

        where:
        arguments                                            | expected
        []                                                   | [:]
        ['-PfixtureInterceptors=true']                       | [interceptors: 'true']
        ['-PfixtureServices=false']                          | [services: 'false']
        ['-PfixtureAll=true']                                | [controllers: 'true', interceptors: 'true', services: 'true', taglibs: 'true']
        ['-PfixtureAll=true', '-PfixtureInterceptors=false'] | [controllers: 'true', interceptors: 'false', services: 'true', taglibs: 'true']
    }

    void 'moved plugin build directory enforces compileStatic during compilation and exposes its options file to the running app'() {
        given:
        def runner = setupTestResourceProject('compile-static-artefacts')
        File projectDir = runner.projectDir

        File validPluginInterceptor = new File(projectDir, 'plugin/grails-app/controllers/demo/ValidPluginInterceptor.groovy')
        validPluginInterceptor.parentFile.mkdirs()
        validPluginInterceptor.text = '''\
            package demo

            class ValidPluginInterceptor {
                boolean before() {
                    true
                }
            }
        '''.stripIndent()

        File mainClass = new File(projectDir, 'src/main/groovy/demo/InspectOptionsMain.groovy')
        mainClass.parentFile.mkdirs()
        mainClass.text = '''\
            package demo

            import java.util.regex.Pattern

            class InspectOptionsMain {
                static void main(String[] args) {
                    String prop = System.getProperty('grails.compile.static.options.files', '')
                    List<String> matches = []
                    for (String path in prop.split(Pattern.quote(File.pathSeparator))) {
                        File f = new File(path)
                        if (f.file) {
                            Properties p = new Properties()
                            f.withReader('UTF-8') { p.load(it) }
                            matches.add("${f.parentFile.name}:${p.getProperty('grails.compile.artefacts.interceptors.static')}")
                        }
                    }
                    println "RUNTIME_OPTIONS=${matches.sort()}"
                }
            }
        '''.stripIndent()

        when: 'the moved-directory plugin compiles a valid interceptor with interceptors = true and the app runs'
        executeTask(':plugin:compileGroovy', ['-PfixturePluginInterceptors=true'])
        String runOutput = executeTask(':runsTheApplication', ['-PfixturePluginInterceptors=true']).output

        then: 'classes and options are written under plugin/output (not plugin/build)'
        new File(projectDir, 'plugin/output/classes/groovy/main/demo/ValidPluginInterceptor.class').file
        File pluginOptionsFile = new File(projectDir, 'plugin/output/grails-compile-static.properties')
        pluginOptionsFile.file
        new File(loadProperties(pluginOptionsFile).getProperty('classes.directory')).canonicalFile ==
                new File(projectDir, 'plugin/output/classes/groovy/main').canonicalFile
        !new File(projectDir, 'plugin/build').exists()

        and: 'the forked application JVM receives the plugin options file under plugin/output'
        runOutput.contains('output:true')

        when: 'an invalid interceptor is added to the moved-directory plugin with interceptors = true'
        File brokenPluginInterceptor = new File(projectDir, 'plugin/grails-app/controllers/demo/BrokenPluginInterceptor.groovy')
        brokenPluginInterceptor.text = '''\
            package demo

            class BrokenPluginInterceptor {
                boolean before() {
                    Integer number = 5
                    number.noSuchMethodHere()
                    true
                }
            }
        '''.stripIndent()
        def failed = runner.withArguments([':plugin:compileGroovy', '--stacktrace', '-PfixturePluginInterceptors=true'])
                .forwardOutput().buildAndFail()

        then: 'plugin compilation rejects the type error'
        failed.output.contains('noSuchMethodHere')

        when: 'the plugin explicitly sets interceptors = false even with an ambient JVM property = true'
        executeTask(':plugin:compileGroovy', ['-PfixturePluginInterceptors=false', '-PfixturePluginJvmInterceptors=true'])

        then: 'plugin compilation accepts it and records interceptors = false under plugin/output'
        new File(projectDir, 'plugin/output/classes/groovy/main/demo/BrokenPluginInterceptor.class').file
        loadProperties(new File(projectDir, 'plugin/output/grails-compile-static.properties'))
                .getProperty('grails.compile.artefacts.interceptors.static') == 'false'
    }

    private static List<File> optionsFilesFromOutput(String output) {
        String line = output.readLines().find { it.startsWith('OPTIONS_FILES=') }
        if (!line) {
            return []
        }
        String value = line.substring('OPTIONS_FILES='.length())
        value ? value.split(Pattern.quote(File.pathSeparator)).collect { new File(it) } : []
    }

    void 'compilation and recorded options stay consistent across unset DSL, compiler-only JVM args, and explicit false: #description'() {
        given:
        def runner = setupTestResourceProject('compile-static-artefacts')
        File projectDir = runner.projectDir
        File serviceFile = new File(projectDir, 'grails-app/services/demo/BrokenFixtureService.groovy')
        serviceFile.parentFile.mkdirs()
        serviceFile.text = '''\
            package demo

            class BrokenFixtureService {
                def execute() {
                    Integer number = 5
                    number.noSuchMethodHere()
                }
            }
        '''.stripIndent()

        when:
        def result = shouldFail ?
                runner.withArguments([':compileGroovy', '--stacktrace'] + arguments).forwardOutput().buildAndFail() :
                executeTask(':compileGroovy', arguments)

        then:
        !shouldFail || result.output.contains('noSuchMethodHere')

        and: 'the recorded options file matches what compileGroovy actually enforced'
        loadProperties(new File(projectDir, 'build/grails-compile-static.properties'))
                .getProperty('grails.compile.artefacts.services.static') == expectedRecorded

        where:
        description                                             | arguments                                                | shouldFail | expectedRecorded
        'unset DSL, no compiler JVM arg'                        | []                                                       | false      | null
        'unset DSL, compiler-only JVM arg true'                 | ['-PfixtureJvmServices=true']                            | true       | 'true'
        'unset DSL, compiler JVM arg ignored when fork = false' | ['-PfixtureFork=false', '-PfixtureJvmServices=true']     | false      | null
        'explicit false, compiler-only JVM arg true'            | ['-PfixtureServices=false', '-PfixtureJvmServices=true'] | false      | 'false'
        'explicit true, no compiler JVM arg'                    | ['-PfixtureServices=true']                               | true       | 'true'
    }

    void 'a compiler-only JVM arg recorded into grails-compile-static.properties reaches a forked app JVM that does not set it'() {
        given:
        File projectDir = setupTestResourceProject('compile-static-artefacts').projectDir
        File validService = new File(projectDir, 'grails-app/services/demo/ValidFixtureService.groovy')
        validService.parentFile.mkdirs()
        validService.text = '''\
            package demo

            class ValidFixtureService {
                String ok() {
                    'ok'
                }
            }
        '''.stripIndent()
        File mainClass = new File(projectDir, 'src/main/groovy/demo/InspectOptionsMain.groovy')
        mainClass.parentFile.mkdirs()
        mainClass.text = '''\
            package demo

            import java.util.regex.Pattern

            class InspectOptionsMain {
                static void main(String[] args) {
                    println "APP_JVM_SERVICES=${System.getProperty('grails.compile.artefacts.services.static')}"
                    String prop = System.getProperty('grails.compile.static.options.files', '')
                    for (String path in prop.split(Pattern.quote(File.pathSeparator))) {
                        File f = new File(path)
                        if (f.file && f.parentFile.name == 'build') {
                            Properties p = new Properties()
                            f.withReader('UTF-8') { p.load(it) }
                            println "RELOAD_RECORDED_SERVICES=${p.getProperty('grails.compile.artefacts.services.static')}"
                        }
                    }
                }
            }
        '''.stripIndent()

        when: 'compileGroovy has a compiler-only -Dgrails.compile.artefacts.services.static=true while DSL is unset'
        executeTask(':compileGroovy', ['-PfixtureJvmServices=true'])
        String runOutput = executeTask(':runsTheApplication', ['-PfixtureJvmServices=true']).output

        then: 'the app JVM does not carry the compiler-only flag itself, yet sees services=true in the recorded options file'
        runOutput.contains('APP_JVM_SERVICES=null')
        runOutput.contains('RELOAD_RECORDED_SERVICES=true')
    }

    void 'changing recorded compileStatic opt-ins without changing bytecode invalidates incremental tasks and reuses configuration cache when unchanged'() {
        given:
        File projectDir = setupTestResourceProject('compile-static-artefacts').projectDir
        File mainClass = new File(projectDir, 'src/main/groovy/demo/InspectOptionsMain.groovy')
        mainClass.parentFile.mkdirs()
        mainClass.text = '''\
            package demo

            import java.util.regex.Pattern

            class InspectOptionsMain {
                static void main(String[] args) {
                    String prop = System.getProperty('grails.compile.static.options.files', '')
                    List<String> entries = []
                    for (String path in prop.split(Pattern.quote(File.pathSeparator))) {
                        File f = new File(path)
                        if (f.file) {
                            Properties p = new Properties()
                            f.withReader('UTF-8') { p.load(it) }
                            entries.add("${f.parentFile.name}:${p.getProperty('grails.compile.artefacts.interceptors.static')}")
                        }
                    }
                    String summary = entries.sort().join(',')
                    if (args.length > 0) {
                        File out = new File(args[0])
                        out.parentFile.mkdirs()
                        out.setText(summary, 'UTF-8')
                    }
                    println "OBSERVED=${summary}"
                }
            }
        '''.stripIndent()
        File observedFile = new File(projectDir, 'build/observed-reload-options.txt')

        when: 'the task runs with default options and then again unchanged'
        BuildResult firstRun = executeTask(':recordReloadOptions')
        BuildResult repeatRun = executeTask(':recordReloadOptions')

        then: 'the repeat run is UP-TO-DATE and reuses the configuration cache'
        firstRun.task(':recordReloadOptions').outcome == TaskOutcome.SUCCESS
        observedFile.text == 'build:null,output:null'
        repeatRun.task(':recordReloadOptions').outcome == TaskOutcome.UP_TO_DATE
        repeatRun.output.contains('Configuration cache entry reused.')

        when: 'the app opts interceptors in without touching any Groovy source or changing bytecode'
        BuildResult appEnabledRun = executeTask(':recordReloadOptions', ['-PfixtureInterceptors=true'])

        then: 'the task is invalidated and observes the new recorded option'
        appEnabledRun.task(':recordReloadOptions').outcome == TaskOutcome.SUCCESS
        observedFile.text == 'build:true,output:null'

        when: 'only the dependent plugin changes its interceptors opt-in without changing app bytecode'
        BuildResult pluginEnabledRun = executeTask(':recordReloadOptions', ['-PfixtureInterceptors=true', '-PfixturePluginInterceptors=true'])

        then: 'the app task is invalidated by the plugin options change as well'
        pluginEnabledRun.task(':recordReloadOptions').outcome == TaskOutcome.SUCCESS
        observedFile.text == 'build:true,output:true'
    }

    void 'options file discovery follows project dependencies through ordinary libraries, ignores non-Grails artifacts, and excludes unrelated plugins'() {
        given:
        File projectDir = setupTestResourceProject('compile-static-artefacts').projectDir

        new File(projectDir, 'settings.gradle').text = '''\
            rootProject.name = 'compile-static-artefacts'
            include 'plugin', 'nested-plugin', 'plain-lib', 'unrelated-plugin'
        '''.stripIndent()

        new File(projectDir, 'build.gradle').append('''
            dependencies {
                implementation project(':plain-lib')
            }
        '''.stripIndent())

        File nestedPluginDir = new File(projectDir, 'nested-plugin')
        nestedPluginDir.mkdirs()
        new File(nestedPluginDir, 'build.gradle').text = '''\
            plugins {
                id 'org.apache.grails.gradle.grails-plugin'
            }
            layout.buildDirectory = layout.projectDirectory.dir('nested-out')
            grails {
                bom = null
                cliAutoProvision = false
                compileStatic {
                    interceptors = true
                }
            }
            dependencies {
                implementation localGroovy()
            }
        '''.stripIndent()

        File plainLibDir = new File(projectDir, 'plain-lib')
        plainLibDir.mkdirs()
        new File(plainLibDir, 'build.gradle').text = '''\
            plugins {
                id 'java-library'
            }
            dependencies {
                api project(':nested-plugin')
            }
        '''.stripIndent()

        File unrelatedPluginDir = new File(projectDir, 'unrelated-plugin')
        unrelatedPluginDir.mkdirs()
        new File(unrelatedPluginDir, 'build.gradle').text = '''\
            plugins {
                id 'org.apache.grails.gradle.grails-plugin'
            }
            layout.buildDirectory = layout.projectDirectory.dir('unrelated-out')
            grails {
                bom = null
                cliAutoProvision = false
                compileStatic {
                    interceptors = true
                }
            }
            dependencies {
                implementation localGroovy()
            }
        '''.stripIndent()

        File mainClass = new File(projectDir, 'src/main/groovy/demo/InspectOptionsMain.groovy')
        mainClass.parentFile.mkdirs()
        mainClass.text = '''\
            package demo

            import java.util.regex.Pattern

            class InspectOptionsMain {
                static void main(String[] args) {
                    String prop = System.getProperty('grails.compile.static.options.files', '')
                    println "OPTIONS_FILES=${prop}"
                }
            }
        '''.stripIndent()

        when: 'the application runs twice (verifying transitive variant reselection behind plain-lib and configuration cache reuse)'
        BuildResult firstRun = executeTask(':runsTheApplication')
        BuildResult secondRun = executeTask(':runsTheApplication')
        List<File> published = optionsFilesFromOutput(firstRun.output).collect { it.canonicalFile }

        then: 'app, direct plugin, and nested plugin behind plain-lib are provided without plain-lib jars or unrelated-plugin'
        published.contains(new File(projectDir, 'build/grails-compile-static.properties').canonicalFile)
        published.contains(new File(projectDir, 'plugin/output/grails-compile-static.properties').canonicalFile)
        published.contains(new File(projectDir, 'nested-plugin/nested-out/grails-compile-static.properties').canonicalFile)
        published.every { !it.name.endsWith('.jar') }
        !published.contains(new File(projectDir, 'unrelated-plugin/unrelated-out/grails-compile-static.properties').canonicalFile)
        new File(projectDir, 'nested-plugin/nested-out/grails-compile-static.properties').file

        and: 'the second invocation reuses the configuration cache'
        secondRun.output.contains('Configuration cache entry reused.')
    }

    void 'editing an explicit COMPILE_STATIC_OPTIONS_FILES override file invalidates incremental tasks'() {
        given:
        File projectDir = setupTestResourceProject('compile-static-artefacts').projectDir
        File customOptions = new File(projectDir, 'custom/override-options.properties')
        customOptions.parentFile.mkdirs()
        customOptions.setText("""\
            project.directory=${projectDir.absolutePath.replace(File.separator, '/')}
            grails.compile.artefacts.interceptors.static=true
        """.stripIndent(), 'UTF-8')

        new File(projectDir, 'build.gradle').append("""
            tasks.named('recordReloadOptions', JavaExec).configure {
                systemProperty 'grails.compile.static.options.files', '${customOptions.absolutePath.replace('\\', '/')}'
            }
        """.stripIndent())

        File mainClass = new File(projectDir, 'src/main/groovy/demo/InspectOptionsMain.groovy')
        mainClass.parentFile.mkdirs()
        mainClass.text = '''\
            package demo

            class InspectOptionsMain {
                static void main(String[] args) {
                    File f = new File(System.getProperty('grails.compile.static.options.files'))
                    Properties p = new Properties()
                    f.withReader('UTF-8') { p.load(it) }
                    String summary = p.getProperty('grails.compile.artefacts.interceptors.static')
                    File out = new File(args[0])
                    out.parentFile.mkdirs()
                    out.setText(summary, 'UTF-8')
                }
            }
        '''.stripIndent()
        File observedFile = new File(projectDir, 'build/observed-reload-options.txt')

        when: 'the task runs twice with the same explicit override path and contents'
        BuildResult firstRun = executeTask(':recordReloadOptions')
        BuildResult repeatRun = executeTask(':recordReloadOptions')

        then: 'the repeat run is UP-TO-DATE and reuses the configuration cache'
        firstRun.task(':recordReloadOptions').outcome == TaskOutcome.SUCCESS
        observedFile.text == 'true'
        repeatRun.task(':recordReloadOptions').outcome == TaskOutcome.UP_TO_DATE
        repeatRun.output.contains('Configuration cache entry reused.')

        when: 'the override file content changes at the exact same path'
        customOptions.setText("""\
            project.directory=${projectDir.absolutePath.replace(File.separator, '/')}
            grails.compile.artefacts.interceptors.static=false
        """.stripIndent(), 'UTF-8')
        BuildResult updatedRun = executeTask(':recordReloadOptions')

        then: 'the task is invalidated and observes the updated option'
        updatedRun.task(':recordReloadOptions').outcome == TaskOutcome.SUCCESS
        observedFile.text == 'false'
    }

    private static Properties loadProperties(File file) {
        Properties properties = new Properties()
        file.withReader('UTF-8') { Reader reader -> properties.load(reader) }
        properties
    }
}
