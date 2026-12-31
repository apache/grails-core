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

/**
 * Covers where the {@code grails { compileStatic { } }} opt-ins for artefacts are published in a build.
 *
 * @since 9.0
 */
class GrailsCompileStaticFunctionalSpec extends GradleSpecification {

    void 'the compiler gets configured opt-ins and the project records only configured entries, with #arguments'() {
        given:
        setupTestResourceProject('compile-static-artefacts')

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

        where:
        arguments                                            | expected
        []                                                   | [:]
        ['-PfixtureInterceptors=true']                       | [interceptors: 'true']
        ['-PfixtureServices=false']                          | [services: 'false']
        ['-PfixtureAll=true']                                | [controllers: 'true', interceptors: 'true', services: 'true', taglibs: 'true']
        ['-PfixtureAll=true', '-PfixtureInterceptors=false'] | [controllers: 'true', interceptors: 'false', services: 'true', taglibs: 'true']
    }

    void 'moved plugin build directory has the options and the classes directory of the plugin, which its compilation enforces'() {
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

        when: 'the moved-directory plugin compiles a valid interceptor with interceptors = true'
        executeTask(':plugin:compileGroovy', ['-PfixturePluginInterceptors=true'])

        then: 'classes and options are written under plugin/output (not plugin/build)'
        new File(projectDir, 'plugin/output/classes/groovy/main/demo/ValidPluginInterceptor.class').file
        File pluginOptionsFile = new File(projectDir, 'plugin/output/grails-compile-static.properties')
        pluginOptionsFile.file
        new File(loadProperties(pluginOptionsFile).getProperty('classes.directory')).canonicalFile ==
                new File(projectDir, 'plugin/output/classes/groovy/main').canonicalFile
        !new File(projectDir, 'plugin/build').exists()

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
        'explicit true when fork = false'                       | ['-PfixtureFork=false', '-PfixtureServices=true']        | false      | null
        'all when fork = false'                                 | ['-PfixtureFork=false', '-PfixtureAll=true']             | false      | null
        'explicit true, no compiler JVM arg'                    | ['-PfixtureServices=true']                               | true       | 'true'
    }

    private static Properties loadProperties(File file) {
        Properties properties = new Properties()
        file.withReader('UTF-8') { Reader reader -> properties.load(reader) }
        properties
    }
}
