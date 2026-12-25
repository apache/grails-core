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
package org.grails.cli.profile.commands

import grails.build.logging.GrailsConsole
import org.grails.build.parsing.CommandLine
import org.grails.build.parsing.CommandLineParser
import org.grails.cli.profile.ExecutionContext
import org.grails.cli.profile.Feature
import org.grails.cli.profile.Profile
import org.grails.cli.profile.repository.StaticJarProfileRepository
import org.spockframework.util.StringMessagePrintStream
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.environment.RestoreSystemProperties

/**
 * Created by Jim on 7/18/2016.
 */
@RestoreSystemProperties
class CreateAppCommandSpec extends Specification {

    @Shared
    StringPrintStream sps

    PrintStream originalOut

    @TempDir
    File tempDir

    void setup() {
        System.setProperty("spring.output.ansi.enabled", "never")
        originalOut = GrailsConsole.instance.out
        sps = new StringPrintStream()
        GrailsConsole.instance.out = sps
    }

    void cleanup() {
        GrailsConsole.instance.out = originalOut
    }

    void "test evaluateFeatures - multiple, some valid"() {
        given:
        Feature bar = Mock(Feature) {
            2 * getName() >> "bar"
        }
        Profile profile = Mock(Profile) {
            1 * getName() >> "web"
            2 * getFeatures() >> [bar]
            1 * getRequiredFeatures() >> []
        }

        when:
        Iterable<Feature> features = new CreateAppCommand().evaluateFeatures(profile, ['foo', 'bar'])

        then:
        features.size() == 1
        features[0] == bar
        sps.toString() == "Warning |\nFeature foo does not exist in the profile web!\n"
    }

    void "test evaluateFeatures - multiple, all valid"() {
        given:
        Feature foo = Mock(Feature) {
            2 * getName() >> "foo"
        }
        Feature bar = Mock(Feature) {
            2 * getName() >> "bar"
        }
        Profile profile = Mock(Profile) {
            0 * getName()
            2 * getFeatures() >> [foo, bar]
            1 * getRequiredFeatures() >> []
        }

        when:
        Iterable<Feature> features = new CreateAppCommand().evaluateFeatures(profile, ['foo', 'bar'])

        then:
        features.size() == 2
        features[0] == foo
        features[1] == bar
        sps.toString() == ""
    }

    void "test evaluateFeatures fat finger"() {
        given:
        Feature bar = Mock(Feature) {
            2 * getName() >> "mongodb"
        }
        Profile profile = Mock(Profile) {
            1 * getName() >> "web"
            2 * getFeatures() >> [bar]
            1 * getRequiredFeatures() >> []
        }

        when:
        Iterable<Feature> features = new CreateAppCommand().evaluateFeatures(profile, ['mongo'])

        then:
        features.size() == 0
        sps.toString() == "Warning |\nFeature mongo does not exist in the profile web! Possible solutions: mongodb\n"
    }

    void "test createRepositoryList renders a local override through Gradle's uri() without extra quoting"() {
        given: 'a local repository override, as used for source-distribution installs'
        System.setProperty('grails.repo.url', '/tmp/local-repo')

        and: 'a command whose template variables carry a release grails version'
        CreateAppCommand command = new CreateAppCommand()
        command.variables['grails.version'] = '8.0.0'

        when:
        def repositories = command.createRepositoryList(['https://repo1.maven.org/maven2'])

        then: 'the local path is wrapped in uri(...) and emitted unquoted'
        repositories[0].generate(0, '\n') == 'maven {\n    url = uri(\'/tmp/local-repo\')\n}'

        and: 'plain remote urls remain quoted'
        repositories[1].generate(0, '\n') == 'maven {\n    url = \'https://repo1.maven.org/maven2\'\n}'
    }

    void "test createRepositoryList accepts an HTTPS override verbatim"() {
        given:
        System.setProperty('grails.repo.url', 'https://localhost/releases')

        and: 'a command whose template variables carry a release grails version'
        CreateAppCommand command = new CreateAppCommand()
        command.variables['grails.version'] = '8.0.0'

        when:
        def repositories = command.createRepositoryList([])

        then:
        repositories[0].generate(0, '\n') == 'maven {\n    url = \'https://localhost/releases\'\n}'
    }

    void "test createRepositoryList renders the Gradle repository aliases verbatim"() {
        given:
        System.setProperty('grails.repo.url', 'mavenLocal();mavenCentral()')

        and: 'a command whose template variables carry a release grails version'
        CreateAppCommand command = new CreateAppCommand()
        command.variables['grails.version'] = '8.0.0'

        when:
        def repositories = command.createRepositoryList([])

        then: 'the aliases are emitted as repository method calls, not maven blocks'
        repositories[0].generate(0, '\n') == 'mavenLocal()'
        repositories[1].generate(0, '\n') == 'mavenCentral()'
    }

    void "test createRepositoryList rejects a non-HTTPS remote override"() {
        given:
        System.setProperty('grails.repo.url', 'http://localhost/releases')

        when:
        new CreateAppCommand().createRepositoryList([])

        then:
        def e = thrown(IllegalArgumentException)
        e.message == 'Remote GRAILS_REPO_URL repositories must use HTTPS: http://localhost/releases'
    }

    void 'create-app with the web profile keeps the Grails Data plugin off the buildscript classpath'() {
        given: 'the web profile and the base profile it extends, loaded from their jars as GrailsCli loads them'
        final profiles = System.getProperty('grails.test.profiles')
                .split(File.pathSeparator)
                .collect { new File(it).toURI().toURL() } as URL[]
        final command = new CreateAppCommand(profileRepository: new StaticJarProfileRepository(CreateAppCommand.classLoader, profiles))

        when: 'an application is created with the default features of the web profile'
        final created = command.handle(new CreateAppCommand.CreateAppCommandObject(
                appName: 'demo',
                baseDir: tempDir,
                profileName: 'web',
                grailsVersion: '8.0.0',
                console: GrailsConsole.instance
        ))
        final buildGradle = new File(tempDir, 'demo/build.gradle').text
        final buildscript = buildGradle.find(/(?ms)^buildscript \{.*?^\}/)

        then: 'the Hibernate 5 plugin is a dependency of the application'
        created
        buildGradle.contains('implementation "org.apache.grails:grails-data-hibernate5"')

        and: 'the buildscript classpath has the Grails Gradle plugins, but not the Hibernate 5 plugin'
        buildscript.contains('classpath "org.apache.grails:grails-gradle-plugins"')
        !buildscript.contains('grails-data-hibernate5')
    }

    void "test evaluateFeatures - unknown feature names"() {
        given:
        Feature bar = Mock(Feature) {
            2 * getName() >> "bar"
        }
        Feature baz = Mock(Feature) {
            2 * getName() >> "baz"
        }
        Profile profile = Mock(Profile) {
            1 * getName() >> "web"
            2 * getFeatures() >> [bar, baz]
            1 * getRequiredFeatures() >> []
        }

        when:
        Iterable<Feature> features = new CreateAppCommand().evaluateFeatures(profile, requested)

        then:
        features.size() == 1
        features[0] == bar
        sps.toString() == expectedOutput

        where:
        requested   | expectedOutput
        ['', 'bar'] | "Warning |\nFeature  does not exist in the profile web!\n"
        ['x', 'bar'] | "Warning |\nFeature x does not exist in the profile web!\n"
        ['b', 'bar'] | "Warning |\nFeature b does not exist in the profile web! Possible solutions: bar, baz\n"
    }

    void "single-character unknown flag warns and continues command processing"() {
        given:
        CommandLine commandLine = new CommandLineParser().parse('create-app', 'sample', '-x')
        GrailsConsole console = Mock()
        ExecutionContext executionContext = Mock() {
            getCommandLine() >> commandLine
            getConsole() >> console
            getBaseDir() >> new File('.')
        }
        CreateAppCommand command = Spy()

        when:
        boolean handled = command.handle(executionContext)

        then:
        handled
        1 * console.warn('Unrecognized flag: x.')
        1 * command.handle({ commandObject ->
            commandObject instanceof CreateAppCommand.CreateAppCommandObject && commandObject.appName == 'sample'
        }) >> true
    }

    class StringPrintStream extends StringMessagePrintStream {
        StringBuilder stringBuilder = new StringBuilder()
        @Override
        protected void printed(String message) {
            stringBuilder.append(message)
        }

        String toString() {
            stringBuilder.toString()
        }
    }
}
