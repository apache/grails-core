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

import spock.lang.Specification
import spock.lang.TempDir
import uk.org.webcompere.systemstubs.SystemStubs

import org.apache.grails.version.GrailsReleaseType
import org.apache.grails.version.GrailsVersion

class GrailsVersionPreferencesSpec extends Specification {

    @TempDir
    Path tempDir

    def "allowed release types - specified valid"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper)

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'SNAPSHOT, RC').execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(null, mockVersion)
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
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'SNAPSHOT, FOO').execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        def ie = thrown(IllegalStateException)
        ie.message == "Invalid Value in ${GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV}: FOO"

        and:
        0 * mockVersion._
    }

    def "allowed release types - with preferred version defined and allowed types override"() {
        given:
        GrailsWrapper mockVersion = Mock(GrailsWrapper)

        and:
        GrailsVersion preferredVersion = GrailsVersion.parseStrict('7.0.0-RC1')

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, 'SNAPSHOT, RC').execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(preferredVersion, mockVersion)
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
        GrailsVersion preferredVersion = GrailsVersion.parseStrict('7.0.0-M1')

        when:
        Set<GrailsReleaseType> allowedTypes = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(preferredVersion, mockVersion)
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
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(null, mockVersion)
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
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(null, mockVersion)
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
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.GRAILS_WRAPPER_ALLOWED_TYPES_ENV, null).execute {
            allowedTypes = GrailsVersionPreferences.getAllowedReleaseTypes(null, mockVersion)
        }

        then:
        noExceptionThrown()

        and: 'only later versions since its not snapshot'
        allowedTypes == [GrailsReleaseType.RELEASE] as LinkedHashSet
    }

    def "preferred version - gradle.properties with grailsVersion wins over env var"() {
        given:
        File gradleProperties = tempDir.resolve('gradle.properties').toFile()
        gradleProperties.text = 'grailsVersion=7.0.11-SNAPSHOT'

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.PREFERRED_GRAILS_VERSION_ENV, '8.0.0-SNAPSHOT').execute {
            resolved = GrailsVersionPreferences.getPreferredGrailsVersion(gradleProperties)
        }

        then:
        resolved == GrailsVersion.parseStrict('7.0.11-SNAPSHOT')
    }

    def "preferred version - env var used when gradle.properties is missing"() {
        given:
        File missing = tempDir.resolve('does-not-exist.properties').toFile()

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.PREFERRED_GRAILS_VERSION_ENV, '7.0.11-SNAPSHOT').execute {
            resolved = GrailsVersionPreferences.getPreferredGrailsVersion(missing)
        }

        then:
        resolved == GrailsVersion.parseStrict('7.0.11-SNAPSHOT')
    }

    def "preferred version - env var used when gradle.properties has no grailsVersion key"() {
        given:
        File gradleProperties = tempDir.resolve('gradle.properties').toFile()
        gradleProperties.text = 'projectVersion=7.0.11-SNAPSHOT'

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.PREFERRED_GRAILS_VERSION_ENV, '7.0.11-SNAPSHOT').execute {
            resolved = GrailsVersionPreferences.getPreferredGrailsVersion(gradleProperties)
        }

        then:
        resolved == GrailsVersion.parseStrict('7.0.11-SNAPSHOT')
    }

    def "preferred version - env var trimmed and whitespace-only treated as unset"() {
        given:
        File missing = tempDir.resolve('does-not-exist.properties').toFile()

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.PREFERRED_GRAILS_VERSION_ENV, '   ').execute {
            resolved = GrailsVersionPreferences.getPreferredGrailsVersion(missing)
        }

        then:
        resolved == null
    }

    def "preferred version - returns null when neither gradle.properties nor env var is set"() {
        given:
        File missing = tempDir.resolve('does-not-exist.properties').toFile()

        when:
        GrailsVersion resolved = null
        SystemStubs.withEnvironmentVariable(GrailsVersionPreferences.PREFERRED_GRAILS_VERSION_ENV, null).execute {
            resolved = GrailsVersionPreferences.getPreferredGrailsVersion(missing)
        }

        then:
        resolved == null
    }

    def "comparison checks"() {
        expect:
        newestFirst('7.0.0', '7.0.1') > 0
        newestFirst('7.0.1', '7.0.0') < 0
        newestFirst('7.0.0', '7.1.0') > 0
        newestFirst('8.0.0', '7.0.0') < 0
        newestFirst('7.0.0', '7.0.0-SNAPSHOT') < 0
        newestFirst('7.0.0', '7.0.0-RC1') < 0
        newestFirst('7.0.0', '7.0.0-M1') < 0
        newestFirst('7.0.0-RC1', '7.0.0-M1') < 0
        newestFirst('7.0.0-RC2', '7.0.0-RC1') < 0
        newestFirst('7.0.0-RC1', '7.0.0-SNAPSHOT') < 0
        newestFirst('7.0.0-M2', '7.0.0-M1') < 0
        newestFirst('7.0.0-M1', '7.0.0-SNAPSHOT') < 0
    }

    def "sorted"() {
        expect:
        [
                GrailsVersion.parseStrict('8.0.0'),
                GrailsVersion.parseStrict('8.0.0-RC1'),
                GrailsVersion.parseStrict('8.0.0-M1'),
                GrailsVersion.parseStrict('8.0.0-SNAPSHOT'),
                GrailsVersion.parseStrict('7.1.1'),
                GrailsVersion.parseStrict('7.1.1-RC1'),
                GrailsVersion.parseStrict('7.1.1-M1'),
                GrailsVersion.parseStrict('7.1.1-SNAPSHOT'),
                GrailsVersion.parseStrict('7.1.0'),
                GrailsVersion.parseStrict('7.1.0-RC1'),
                GrailsVersion.parseStrict('7.1.0-M1'),
                GrailsVersion.parseStrict('7.1.0-SNAPSHOT'),
                GrailsVersion.parseStrict('7.0.1'),
                GrailsVersion.parseStrict('7.0.1-RC1'),
                GrailsVersion.parseStrict('7.0.1-M1'),
                GrailsVersion.parseStrict('7.0.1-SNAPSHOT'),
                GrailsVersion.parseStrict('7.0.0'),
                GrailsVersion.parseStrict('7.0.0-RC1'),
                GrailsVersion.parseStrict('7.0.0-M1'),
                GrailsVersion.parseStrict('7.0.0-SNAPSHOT'),
        ]
                ==
                [
                        GrailsVersion.parseStrict('7.0.0'),
                        GrailsVersion.parseStrict('7.0.0-RC1'),
                        GrailsVersion.parseStrict('7.0.0-M1'),
                        GrailsVersion.parseStrict('7.0.0-SNAPSHOT'),
                        GrailsVersion.parseStrict('7.1.1'),
                        GrailsVersion.parseStrict('7.1.1-RC1'),
                        GrailsVersion.parseStrict('7.1.1-M1'),
                        GrailsVersion.parseStrict('7.1.1-SNAPSHOT'),
                        GrailsVersion.parseStrict('8.0.0'),
                        GrailsVersion.parseStrict('8.0.0-RC1'),
                        GrailsVersion.parseStrict('7.1.0'),
                        GrailsVersion.parseStrict('7.1.0-RC1'),
                        GrailsVersion.parseStrict('7.1.0-M1'),
                        GrailsVersion.parseStrict('7.1.0-SNAPSHOT'),
                        GrailsVersion.parseStrict('8.0.0-M1'),
                        GrailsVersion.parseStrict('8.0.0-SNAPSHOT'),
                        GrailsVersion.parseStrict('7.0.1'),
                        GrailsVersion.parseStrict('7.0.1-RC1'),
                        GrailsVersion.parseStrict('7.0.1-M1'),
                        GrailsVersion.parseStrict('7.0.1-SNAPSHOT'),
                ].toSorted(GrailsVersionPreferences.NEWEST_FIRST)
    }

    /**
     * Compares two versions as the wrapper ranks them, newest first: a negative result puts the first one first.
     */
    private static int newestFirst(String left, String right) {
        GrailsVersionPreferences.NEWEST_FIRST.compare(GrailsVersion.parseStrict(left), GrailsVersion.parseStrict(right))
    }
}
