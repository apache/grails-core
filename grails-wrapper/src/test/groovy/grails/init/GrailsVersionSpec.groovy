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
package grails.init

import java.nio.file.Path
import java.util.concurrent.TimeUnit

import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll
import uk.org.webcompere.systemstubs.SystemStubs

class GrailsVersionSpec extends Specification {

    @TempDir
    Path tempDir

    def "allowed release types - specified valid"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper)

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'SNAPSHOT, RC').execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        noExceptionThrown()

        and:
        allowedTypes == [GrailsReleaseType.SNAPSHOT, GrailsReleaseType.RC] as LinkedHashSet

        and:
        0 * mockVersion._
    }

    def "allowed release types - specified invalid"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper)

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'SNAPSHOT, FOO').execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        def ie = thrown(IllegalStateException)
        ie.message == "Invalid Value in ${GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV}: FOO"

        and:
        0 * mockVersion._
    }

    def "allowed release types - with preferred version defined and allowed types override"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper)

        and:
        GrailsVersion preferredVersion = new GrailsVersion('7.0.0-RC1')

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'SNAPSHOT, RC').execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(preferredVersion, mockVersion)
        }

        then:
        noExceptionThrown()

        and: 'due to override, both are returned'
        allowedTypes == [GrailsReleaseType.SNAPSHOT, GrailsReleaseType.RC] as LinkedHashSet

        and:
        0 * mockVersion._
    }

    def "allowed release types - with preferred version defined and no types override"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper)

        and:
        GrailsVersion preferredVersion = new GrailsVersion('7.0.0-M1')

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(preferredVersion, mockVersion)
        }

        then:
        noExceptionThrown()

        and:
        allowedTypes == [GrailsReleaseType.RELEASE, GrailsReleaseType.RC, GrailsReleaseType.MILESTONE] as LinkedHashSet

        and:
        0 * mockVersion._
    }

    def "allowed release types - no preferred version - development"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper) {
            1 * getVersion() >> '7.0.0-SNAPSHOT'
        }

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        noExceptionThrown()

        and: 'only later versions since its not snapshot'
        allowedTypes == [GrailsReleaseType.RELEASE, GrailsReleaseType.RC, GrailsReleaseType.MILESTONE, GrailsReleaseType.SNAPSHOT] as LinkedHashSet
    }

    def "allowed release types - no preferred version - non-development for non-release"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper) {
            1 * getVersion() >> '7.0.0-RC2'
        }

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        noExceptionThrown()

        and: 'only later versions since its not snapshot'
        allowedTypes == [GrailsReleaseType.RELEASE, GrailsReleaseType.RC] as LinkedHashSet
    }

    def "allowed release types - no preferred version - non-development for release"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper) {
            1 * getVersion() >> '7.0.0'
        }

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersion.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        noExceptionThrown()

        and: 'only later versions since its not snapshot'
        allowedTypes == [GrailsReleaseType.RELEASE] as LinkedHashSet
    }

    def "allowed release types - no preferred version - a wrapper that runs from its classes"() {
        given: 'a wrapper that knows no version of its own, as one that runs from its classes and not from its jar'
        GrailsWrapper wrapper = Stub(GrailsWrapper) {
            getVersion() >> null
        }

        when:
        Set<GrailsReleaseType> allowedTypes = null
        String said = SystemStubs.tapSystemErr {
            SystemStubs.withEnvironmentVariable(GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
                allowedTypes = GrailsVersion.getAllowedReleaseTypes(null, wrapper)
            }
        }

        then: 'it takes snapshots, as the development of the wrapper does, and says so on standard error'
        allowedTypes == [GrailsReleaseType.SNAPSHOT] as LinkedHashSet
        said.readLines() == ['Detected running from a non-jar file, assuming local grails-core development...']
    }

    @Unroll
    def "the wrapper ends with status 1 and says why when #source names #what"() {
        given: 'a directory that is a project, or is none'
        File project = tempDir.resolve('project').toFile()
        project.mkdirs()
        if (properties != null) {
            new File(project, 'gradle.properties').text = properties
        }

        when:
        Map result = runWrapper(project, environment)

        then: 'the message is on standard error, and nothing is written to standard output'
        result.status == 1
        result.err.contains(message)
        result.out.empty

        and: 'no repository is asked, and the home of the wrapper is not even made'
        result.requestedHosts.empty
        !new File(tempDir.toFile(), 'home').exists()

        where:
        source                                 | what                    | properties                       | environment                                                 || message
        'gradle.properties'                    | 'a blank version'       | 'grailsVersion=   \n'            | [:]                                                         || 'A blank Grails Version was specified in gradle.properties for key [grailsVersion]'
        'gradle.properties'                    | 'what is no version'    | 'grailsVersion=not-a-version\n'  | [:]                                                         || 'An invalid Grails Version [not-a-version] was specified in gradle.properties'
        'the environment outside of a project' | 'what is no version'    | null                             | [(GrailsVersion.PREFERRED_GRAILS_VERSION_ENV): 'not-a-version'] || 'An invalid Grails Version [not-a-version] was specified in PREFERRED_GRAILS_VERSION'
    }

    def "preferred version - gradle.properties with grailsVersion wins over env var"() {
        given:
        File gradleProperties = tempDir.resolve('gradle.properties').toFile()
        gradleProperties.text = 'grailsVersion=7.0.11-SNAPSHOT'

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.PREFERRED_GRAILS_VERSION_ENV, '8.0.0-SNAPSHOT').execute {
            resolved = GrailsVersion.getPreferredGrailsVersion(gradleProperties)
        }

        then:
        resolved == new GrailsVersion('7.0.11-SNAPSHOT')
    }

    def "preferred version - env var used when gradle.properties is missing"() {
        given:
        File missing = tempDir.resolve('does-not-exist.properties').toFile()

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.PREFERRED_GRAILS_VERSION_ENV, '7.0.11-SNAPSHOT').execute {
            resolved = GrailsVersion.getPreferredGrailsVersion(missing)
        }

        then:
        resolved == new GrailsVersion('7.0.11-SNAPSHOT')
    }

    def "preferred version - env var used when gradle.properties has no grailsVersion key"() {
        given:
        File gradleProperties = tempDir.resolve('gradle.properties').toFile()
        gradleProperties.text = 'projectVersion=7.0.11-SNAPSHOT'

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.PREFERRED_GRAILS_VERSION_ENV, '7.0.11-SNAPSHOT').execute {
            resolved = GrailsVersion.getPreferredGrailsVersion(gradleProperties)
        }

        then:
        resolved == new GrailsVersion('7.0.11-SNAPSHOT')
    }

    def "preferred version - env var trimmed and whitespace-only treated as unset"() {
        given:
        File missing = tempDir.resolve('does-not-exist.properties').toFile()

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.PREFERRED_GRAILS_VERSION_ENV, '   ').execute {
            resolved = GrailsVersion.getPreferredGrailsVersion(missing)
        }

        then:
        resolved == null
    }

    def "preferred version - returns null when neither gradle.properties nor env var is set"() {
        given:
        File missing = tempDir.resolve('does-not-exist.properties').toFile()

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersion.PREFERRED_GRAILS_VERSION_ENV, null).execute {
            resolved = GrailsVersion.getPreferredGrailsVersion(missing)
        }

        then:
        resolved == null
    }

    @Unroll
    def "grails version #version"(String version, String major, String minor, String patch, GrailsReleaseType releaseType, Integer candidate) {
        when:
        GrailsVersion grailsVersion = new GrailsVersion(version)

        then:
        noExceptionThrown()
        grailsVersion.version == version
        grailsVersion.major == major as int
        grailsVersion.minor == minor as int
        grailsVersion.patch == patch as int
        grailsVersion.releaseType == releaseType
        grailsVersion.candidate == candidate as Integer

        where:
        version          | major | minor | patch | releaseType                 | candidate
        '7.0.0'          | '7'   | '0'   | '0'   | GrailsReleaseType.RELEASE   | null
        '7.0.1'          | '7'   | '0'   | '1'   | GrailsReleaseType.RELEASE   | null
        '7.2.0'          | '7'   | '2'   | '0'   | GrailsReleaseType.RELEASE   | null
        '7.0.0-SNAPSHOT' | '7'   | '0'   | '0'   | GrailsReleaseType.SNAPSHOT  | null
        '7.0.0-RC1'      | '7'   | '0'   | '0'   | GrailsReleaseType.RC        | 1
        '7.0.0-M2'       | '7'   | '0'   | '0'   | GrailsReleaseType.MILESTONE | 2
    }

    def "comparison checks"() {
        expect:
        new GrailsVersion('7.0.0') > new GrailsVersion('7.0.1')
        new GrailsVersion('7.0.1') < new GrailsVersion('7.0.0')
        new GrailsVersion('7.0.0') > new GrailsVersion('7.1.0')
        new GrailsVersion('8.0.0') < new GrailsVersion('7.0.0')
        new GrailsVersion('7.0.0') < new GrailsVersion('7.0.0-SNAPSHOT')
        new GrailsVersion('7.0.0') < new GrailsVersion('7.0.0-RC1')
        new GrailsVersion('7.0.0') < new GrailsVersion('7.0.0-M1')
        new GrailsVersion('7.0.0-RC1') < new GrailsVersion('7.0.0-M1')
        new GrailsVersion('7.0.0-RC2') < new GrailsVersion('7.0.0-RC1')
        new GrailsVersion('7.0.0-RC1') < new GrailsVersion('7.0.0-SNAPSHOT')
        new GrailsVersion('7.0.0-M2') < new GrailsVersion('7.0.0-M1')
        new GrailsVersion('7.0.0-M1') < new GrailsVersion('7.0.0-SNAPSHOT')
    }

    def "sorted"() {
        expect:
        [
                new GrailsVersion('8.0.0'),
                new GrailsVersion('8.0.0-RC1'),
                new GrailsVersion('8.0.0-M1'),
                new GrailsVersion('8.0.0-SNAPSHOT'),
                new GrailsVersion('7.1.1'),
                new GrailsVersion('7.1.1-RC1'),
                new GrailsVersion('7.1.1-M1'),
                new GrailsVersion('7.1.1-SNAPSHOT'),
                new GrailsVersion('7.1.0'),
                new GrailsVersion('7.1.0-RC1'),
                new GrailsVersion('7.1.0-M1'),
                new GrailsVersion('7.1.0-SNAPSHOT'),
                new GrailsVersion('7.0.1'),
                new GrailsVersion('7.0.1-RC1'),
                new GrailsVersion('7.0.1-M1'),
                new GrailsVersion('7.0.1-SNAPSHOT'),
                new GrailsVersion('7.0.0'),
                new GrailsVersion('7.0.0-RC1'),
                new GrailsVersion('7.0.0-M1'),
                new GrailsVersion('7.0.0-SNAPSHOT'),
        ]
                ==
                [
                        new GrailsVersion('7.0.0'),
                        new GrailsVersion('7.0.0-RC1'),
                        new GrailsVersion('7.0.0-M1'),
                        new GrailsVersion('7.0.0-SNAPSHOT'),
                        new GrailsVersion('7.1.1'),
                        new GrailsVersion('7.1.1-RC1'),
                        new GrailsVersion('7.1.1-M1'),
                        new GrailsVersion('7.1.1-SNAPSHOT'),
                        new GrailsVersion('8.0.0'),
                        new GrailsVersion('8.0.0-RC1'),
                        new GrailsVersion('7.1.0'),
                        new GrailsVersion('7.1.0-RC1'),
                        new GrailsVersion('7.1.0-M1'),
                        new GrailsVersion('7.1.0-SNAPSHOT'),
                        new GrailsVersion('8.0.0-M1'),
                        new GrailsVersion('8.0.0-SNAPSHOT'),
                        new GrailsVersion('7.0.1'),
                        new GrailsVersion('7.0.1-RC1'),
                        new GrailsVersion('7.0.1-M1'),
                        new GrailsVersion('7.0.1-SNAPSHOT'),
                ].sort()
    }

    /**
     * Runs the wrapper in a JVM of its own, as {@code grailsw} does, in a directory, with a home of its own and a proxy
     * that refuses every remote repository, so that nothing is asked of the network.
     *
     * @return status, what was written to out and err, and the hosts that were asked of the proxy
     */
    private Map runWrapper(File workingDirectory, Map<String, String> environment) {
        File out = tempDir.resolve('out.txt').toFile()
        File err = tempDir.resolve('err.txt').toFile()
        new RefusingProxy().withCloseable { RefusingProxy proxy ->
            List<String> command = [new File(System.getProperty('java.home'), 'bin/java').path]
            command.addAll(StartedJvmCoverage.jvmArguments())
            command.addAll(proxy.systemProperties.collect { String name, String value -> "-D${name}=${value}".toString() })
            command.add("-Duser.home=${tempDir.resolve('user')}".toString())
            command.addAll(['-cp', new File(GrailsWrapper.protectionDomain.codeSource.location.toURI()).path, 'grails.init.Start', 'help'])
            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(workingDirectory)
                    .redirectOutput(out)
                    .redirectError(err)
            ['GRAILS_REPO_URL', GrailsVersion.PREFERRED_GRAILS_VERSION_ENV, GrailsVersion.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'JAVA_TOOL_OPTIONS'].each { String name ->
                builder.environment().remove(name)
            }
            builder.environment().put('GRAILS_WRAPPER_HOME', tempDir.resolve('home').toString())
            builder.environment().putAll(environment)
            Process process = builder.start()
            try {
                assert process.waitFor(2, TimeUnit.MINUTES)
                return [status: process.exitValue(), out: out.text, err: err.text, requestedHosts: proxy.requestedHosts]
            } finally {
                process.destroyForcibly()
            }
        }
    }
}
