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

package org.grails.forge.create

import org.gradle.testkit.runner.TaskOutcome
import org.grails.forge.application.ApplicationType
import org.grails.forge.application.OperatingSystem
import org.grails.forge.options.DevelopmentReloading
import org.grails.forge.options.GormImpl
import org.grails.forge.options.JdkVersion
import org.grails.forge.utils.CommandSpec

class CreateAppSpec extends CommandSpec {

    void "test basic create-app build task"() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64)

        when:
        /*
            Temporarily disable the integrationTest task.
            -----------------------------------------------

            There is a problem with running the integrationTest task here.
            It is failing with org.openqa.selenium.SessionNotCreatedException.

            This problem was probably masked previously by the fact that the Geb/Selenium
            dependencies were not being included for OperatingSystem.MACOS_ARCH64.

            As of commit 8675723e62df6d136d7af48d5c75d7728cbef871 the Geb/Selenium
            dependencies are included for OperatingSystem.MACOS_ARCH64 and this
            causes the integrationTest task to fail.
        */
        final String output = executeGradle("build -x integrationTest").getOutput()

        then:
        output.contains('BUILD SUCCESSFUL')
    }

    void "test create-app with grails-compile-static compiles statically"() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64, ['grails-compile-static'])

        when:
        final String output = executeGradle('compileGroovyPages').getOutput()

        then:
        output.contains('BUILD SUCCESSFUL')
    }

    void "grails-compile-static compiles the artefacts that #features generate for a #applicationType application with #gormImpl"() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64, ['grails-compile-static'] + features, applicationType,
                DevelopmentReloading.DEFAULT_OPTION, JdkVersion.DEFAULT_OPTION, gormImpl)

        when:
        final String output = executeGradle(tasks as String[]).getOutput()

        then:
        output.contains('BUILD SUCCESSFUL')

        where:
        features                         | applicationType          | gormImpl            | tasks
        ['spring-boot-starter-security'] | ApplicationType.WEB      | GormImpl.HIBERNATE5 | ['compileGroovy', 'compileGroovyPages']
        ['spring-boot-starter-security'] | ApplicationType.WEB      | GormImpl.HIBERNATE7 | ['compileGroovy', 'compileGroovyPages']
        ['spring-boot-starter-security'] | ApplicationType.WEB      | GormImpl.MONGODB    | ['compileGroovy', 'compileGroovyPages']
        ['grails-spring-security']       | ApplicationType.WEB      | GormImpl.HIBERNATE7 | ['compileGroovy', 'compileGroovyPages']
        ['grails-spring-security-ui']    | ApplicationType.WEB      | GormImpl.HIBERNATE7 | ['compileGroovy', 'compileGroovyPages']
        []                               | ApplicationType.REST_API | GormImpl.HIBERNATE7 | ['compileGroovy']
    }

    void "test create-app contains i18n files"() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64)

        expect:
        new File(dir, "grails-app/i18n").exists()
    }

    void "test create-app creates a correct Application.groovy"() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64, [], ApplicationType.DEFAULT_OPTION)
        def applicationClassSourceFile = new File(dir, 'grails-app/init/example/grails/Application.groovy')

        expect:
        applicationClassSourceFile.exists()
        applicationClassSourceFile.text == '''\
        package example.grails
        
        import groovy.transform.CompileStatic

        import grails.boot.GrailsApp
        import grails.boot.config.GrailsAutoConfiguration
        
        @CompileStatic
        class Application extends GrailsAutoConfiguration {
            static void main(String[] args) {
                GrailsApp.run(Application, args)
            }
        }
        '''.stripIndent(8)
    }

    void 'component-scan discovers Spring components only under the generated application package'() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64, ['component-scan'])
        File component = new File(dir, 'src/main/groovy/example/grails/components/Greeting.groovy')
        component.parentFile.mkdirs()
        component.text = '''\
            package example.grails.components

            import org.springframework.stereotype.Component

            @Component
            class Greeting {}
        '''.stripIndent()
        File sibling = new File(dir, 'src/main/groovy/example/other/Sibling.groovy')
        sibling.parentFile.mkdirs()
        sibling.text = '''\
            package example.other

            import org.springframework.stereotype.Component

            @Component
            class Sibling {}
        '''.stripIndent()
        File spec = new File(dir, 'src/test/groovy/example/grails/ComponentScanningSpec.groovy')
        spec.parentFile.mkdirs()
        spec.text = '''\
            package example.grails

            import example.grails.components.Greeting
            import example.other.Sibling
            import grails.testing.mixin.integration.Integration
            import org.springframework.beans.factory.annotation.Autowired
            import org.springframework.context.ApplicationContext
            import spock.lang.Specification

            @Integration
            class ComponentScanningSpec extends Specification {
                @Autowired
                Greeting greeting

                @Autowired
                ApplicationContext context

                void 'only the component under example.grails is registered'() {
                    expect:
                    context.getBean(Greeting).is(greeting)
                    context.getBeansOfType(Sibling).isEmpty()
                }
            }
        '''.stripIndent()

        when:
        def result = executeGradle('test', '--tests', 'example.grails.ComponentScanningSpec')

        then:
        result.task(':test').outcome == TaskOutcome.SUCCESS
    }

    void "test create-app with micronaut feature"() {
        given:
        // Micronaut features require JDK 25+ because micronaut-core's ScopedValues
        // references java.lang.ScopedValue.CallableOp (JEP 506, finalized in JDK 25).
        generateProject(OperatingSystem.MACOS_ARCH64, ['grails-micronaut'], ApplicationType.WEB,
                DevelopmentReloading.DEFAULT_OPTION, JdkVersion.JDK_25)

        def gradleProperties = new File(dir, 'gradle.properties')
        def gradleBuildFile = new File(dir, 'build.gradle')

        expect:
        gradleProperties.exists()
        gradleProperties.text.contains('micronautPlatformVersion=4.10.26')
        gradleBuildFile.exists()
        gradleBuildFile.text.contains('implementation "org.apache.grails:grails-micronaut"')
    }

    void "test create-app web-plugin creates a correct Application.groovy"() {
        given:
        generateProject(OperatingSystem.MACOS_ARCH64, [], ApplicationType.WEB_PLUGIN)

        def applicationClassSourceFile = new File(dir, 'grails-app/init/example/grails/Application.groovy')

        expect:
        applicationClassSourceFile.exists()
        applicationClassSourceFile.text == '''\
        package example.grails
        
        import groovy.transform.CompileStatic

        import grails.boot.GrailsApp
        import grails.boot.config.GrailsAutoConfiguration
        import grails.plugins.metadata.PluginSource
        
        @PluginSource
        @CompileStatic
        class Application extends GrailsAutoConfiguration {
            static void main(String[] args) {
                GrailsApp.run(Application, args)
            }
        }
        '''.stripIndent(8)
    }

    @Override
    String getTempDirectoryPrefix() {
        return "test-app"
    }
}
