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

    void 'compilation honors ambient JVM property when DSL is unset, and overrides it on explicit false: #description'() {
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

        and: 'the recorded options file matches the DSL configuration'
        loadProperties(new File(projectDir, 'build/grails-compile-static.properties'))
                .getProperty('grails.compile.artefacts.services.static') == expectedRecorded

        where:
        description                      | arguments                                               | shouldFail | expectedRecorded
        'unset DSL, no JVM property'     | []                                                      | false      | null
        'unset DSL, JVM property true'   | ['-PfixtureJvmServices=true']                           | true       | null
        'explicit false, JVM true'       | ['-PfixtureServices=false', '-PfixtureJvmServices=true'] | false      | 'false'
        'explicit true, no JVM property' | ['-PfixtureServices=true']                              | true       | 'true'
    }

    private static Properties loadProperties(File file) {
        Properties properties = new Properties()
        file.withReader('UTF-8') { Reader reader -> properties.load(reader) }
        properties
    }
}
