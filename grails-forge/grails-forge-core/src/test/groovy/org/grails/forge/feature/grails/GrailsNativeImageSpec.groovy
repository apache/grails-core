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

package org.grails.forge.feature.grails

import org.codehaus.groovy.ast.ModuleNode
import org.codehaus.groovy.control.SourceUnit
import spock.lang.TempDir
import spock.lang.Unroll

import org.grails.forge.ApplicationContextSpec
import org.grails.forge.application.ApplicationType
import org.grails.forge.application.Project
import org.grails.forge.application.generator.ProjectGenerator
import org.grails.forge.fixture.CommandOutputFixture
import org.grails.forge.io.ConsoleOutput
import org.grails.forge.io.FileSystemOutputHandler
import org.grails.forge.io.MapOutputHandler
import org.grails.forge.options.GormImpl
import org.grails.forge.options.Options
import org.grails.forge.options.ServletImpl
import org.grails.forge.util.NameUtils

class GrailsNativeImageSpec extends ApplicationContextSpec implements CommandOutputFixture {

    private static final Options MONGODB = new Options().withGormImpl(GormImpl.MONGODB)

    @TempDir
    File tempDir

    @Unroll
    void 'a #type application is built with the plugin of GraalVM, applied after every other plugin'() {
        when:
        String build = generate(type, MONGODB, ['grails-native-image'])['build.gradle']
        List<String> applied = build.readLines().findAll { it.startsWith('apply plugin:') }

        then: 'the build does not configure when it is applied before the plugins of Grails and the asset pipeline'
        applied.size() > 1
        applied.last() == 'apply plugin: "org.graalvm.buildtools.native"'
        !build.contains('id "org.graalvm.buildtools.native"')

        and:
        build =~ /classpath "org\.graalvm\.buildtools:native-gradle-plugin:\d[^"]*"/

        where:
        type << [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'the application is compiled statically without asking for it'() {
        when:
        String build = generate(ApplicationType.WEB, MONGODB, ['grails-native-image'])['build.gradle']

        then:
        ['controllers', 'services', 'tagLibs', 'gsp'].every { build.contains("        ${it} = true") }
        build.count('compileStatic {') == 1

        when: 'both features are asked for'
        String both = generate(ApplicationType.WEB, MONGODB, ['grails-compile-static', 'grails-native-image'])['build.gradle']

        then:
        both == build
    }

    @Unroll
    void 'the trace of a #type application asks for #paths'() {
        when:
        String build = generate(type, MONGODB, ['grails-native-image'])['build.gradle']

        then:
        build.contains('    nativeMetadata {')
        build.contains("        paths = ${paths}\n")

        where:
        type                     | paths
        ApplicationType.WEB      | "['/', '/assets/application.css']"
        ApplicationType.REST_API | "['/']"
    }

    void 'the README names the executable of the application, which does not depend on the directory of the project'() {
        when:
        Map<String, String> output = generate(ApplicationType.WEB, MONGODB, ['grails-native-image'])
        String readme = output['README.md']

        then: 'without a settings file Gradle names the project after its directory'
        output['build.gradle'].contains("            imageName = 'foo'\n")
        parseGroovyScript(output['build.gradle']) != null

        and: 'the trace runs with the JVM of Gradle'
        readme.contains('export JAVA_HOME=$GRAALVM_HOME')
        readme.contains('GraalVM 25.2 or later')
        readme.contains('./gradlew traceNativeMetadata')
        readme.contains('./gradlew nativeCompile\nbuild/native/nativeCompile/foo\n')
    }

    @Unroll
    void 'a #type application named #appName generates a valid Gradle build and matching README executable #expectedImageName'() {
        when:
        Map<String, String> output = generateNamed(type, appName, MONGODB, ['grails-native-image'])
        String build = output['build.gradle']
        String readme = output['README.md']

        then: 'the generated build.gradle parses as valid Groovy and configures the safe imageName'
        parseGroovyScript(build) != null
        build.contains("            imageName = '${expectedImageName}'\n")

        and: 'the README references the exact same shell-safe executable path'
        readme.contains("./gradlew nativeCompile\nbuild/native/nativeCompile/${expectedImageName}\n")

        where:
        type                     | appName                    || expectedImageName
        ApplicationType.REST_API | 'com.example.demo'         || 'demo'
        ApplicationType.WEB      | 'com.example.my-app'       || 'my-app'
        ApplicationType.REST_API | 'com.example.my_app_2'     || 'my_app_2'
        ApplicationType.REST_API | "com.example.O'Brien"      || 'O-Brien'
        ApplicationType.WEB      | "com.example.O'Brien"      || 'O-Brien'
        ApplicationType.REST_API | 'com.example.my app'       || 'my-app'
        ApplicationType.REST_API | 'com.example.foo"bar'      || 'foo-bar'
        ApplicationType.REST_API | 'com.example.foo\\bar'     || 'foo-bar'
        ApplicationType.REST_API | 'com.example.foo/bar'      || 'foo-bar'
        ApplicationType.REST_API | 'com.example.foo$bar'      || 'foo-bar'
        ApplicationType.REST_API | 'com.example.foo;rm -rf /' || 'foo-rm-rf'
        ApplicationType.REST_API | 'com.example.foo\nbar'     || 'foo-bar'
        ApplicationType.REST_API | 'com.example.-leading'     || 'leading'
        ApplicationType.REST_API | 'com.example.café'         || 'cafe'
        ApplicationType.REST_API | "com.example.'''"          || 'application'
        ApplicationType.REST_API | 'com.example.---'          || 'application'
    }

    @Unroll
    void 'in-place generation in an unrelated directory preserves explicit naming for #appName as #expectedImageName'() {
        given:
        File targetDir = new File(tempDir, 'unrelated-workspace-dir')
        targetDir.mkdirs()

        when:
        beanContext.getBean(ProjectGenerator).generate(
                ApplicationType.REST_API,
                NameUtils.parse(appName),
                MONGODB,
                MONGODB.operatingSystem,
                ['grails-native-image'],
                new FileSystemOutputHandler(targetDir, ConsoleOutput.NOOP),
                ConsoleOutput.NOOP
        )
        String build = new File(targetDir, 'build.gradle').getText('UTF-8')
        String readme = new File(targetDir, 'README.md').getText('UTF-8')

        then: 'no settings.gradle is created, yet the executable uses the explicit application name rather than the directory name'
        !new File(targetDir, 'settings.gradle').exists()
        parseGroovyScript(build) != null
        build.contains("            imageName = '${expectedImageName}'\n")
        !build.contains('unrelated-workspace-dir')
        readme.contains("./gradlew nativeCompile\nbuild/native/nativeCompile/${expectedImageName}\n")

        where:
        appName               || expectedImageName
        'com.example.my-app'  || 'my-app'
        "com.example.O'Brien" || 'O-Brien'
    }

    @Unroll
    void 'imageName derives a safe executable basename for edge-case project name #rawName'() {
        given:
        Project project = rawName == null
                ? null
                : new Project('com.example', 'com/example', 'App', 'App', 'app', rawName)

        expect:
        GrailsNativeImage.imageName(project) == expected

        where:
        rawName     || expected
        null        || 'application'
        ''          || 'application'
        '..'        || 'application'
        '.'         || 'application'
        '../escape' || 'escape'
        'app.v1'    || 'app-v1'
        'foo--bar'  || 'foo--bar'
        '_app'      || '_app'
    }

    @Unroll
    void 'an application with Hibernate is refused, here #gorm with #features'() {
        when:
        generate(ApplicationType.WEB, new Options().withGormImpl(gorm), features)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('--data=mongodb')

        where:
        gorm                    | features
        GormImpl.DEFAULT_OPTION | ['grails-native-image']
        GormImpl.HIBERNATE7     | ['grails-native-image']
        // the implementation of the options is added next to the one given as a feature
        GormImpl.DEFAULT_OPTION | ['grails-native-image', 'gorm-mongodb']
    }

    @Unroll
    void 'a #type application without an embedded server is refused, but only with the feature'() {
        given:
        Options options = MONGODB.withServletImpl(ServletImpl.NONE)

        when:
        generate(type, options, ['grails-native-image'])

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('--servlet=tomcat')

        when:
        generate(type, options, [])

        then:
        noExceptionThrown()

        where:
        type << [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'only applications have the feature'() {
        expect:
        ApplicationType.values().findAll { new GrailsNativeImage(new GrailsCompileStatic()).supports(it) } ==
                [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'an application without the feature has none of it'() {
        when:
        String build = generate(ApplicationType.WEB, MONGODB, ['grails-compile-static'])['build.gradle']

        then:
        !build.contains('graalvm')
        !build.contains('nativeMetadata')
    }

    private Map<String, String> generateNamed(ApplicationType type, String projectName, Options options, List<String> features) {
        MapOutputHandler handler = new MapOutputHandler()
        beanContext.getBean(ProjectGenerator).generate(
                type,
                NameUtils.parse(projectName),
                options,
                options.operatingSystem,
                features,
                handler,
                ConsoleOutput.NOOP
        )
        return handler.getProject()
    }

    private static ModuleNode parseGroovyScript(String source) {
        SourceUnit unit = SourceUnit.create('build.gradle', source)
        unit.parse()
        unit.completePhase()
        unit.convert()
        unit.getErrorCollector().failIfErrors()
        return unit.getAST()
    }
}
