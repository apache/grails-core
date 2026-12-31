/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.grails.version

import spock.lang.Specification
import spock.lang.Unroll

import static org.apache.grails.version.GrailsReleaseType.MILESTONE
import static org.apache.grails.version.GrailsReleaseType.RC
import static org.apache.grails.version.GrailsReleaseType.RELEASE
import static org.apache.grails.version.GrailsReleaseType.SNAPSHOT
import static org.apache.grails.version.GrailsVersionCheck.NO
import static org.apache.grails.version.GrailsVersionCheck.UNKNOWN
import static org.apache.grails.version.GrailsVersionCheck.YES

class GrailsVersionSpec extends Specification {

    @Unroll
    def "grails version #version"(String version, String major, String minor, String patch, GrailsReleaseType releaseType, Integer candidate) {
        when:
        GrailsVersion grailsVersion = GrailsVersion.parseStrict(version)

        then:
        noExceptionThrown()
        grailsVersion.toString() == version
        grailsVersion.major == major as int
        grailsVersion.minor == minor as int
        grailsVersion.patch == patch as int
        grailsVersion.releaseType == releaseType
        grailsVersion.qualifierNumber == candidate as Integer

        where:
        version          | major | minor | patch | releaseType           | candidate
        '7.0.0'          | '7'   | '0'   | '0'   | GrailsReleaseType.RELEASE   | null
        '7.0.1'          | '7'   | '0'   | '1'   | GrailsReleaseType.RELEASE   | null
        '7.2.0'          | '7'   | '2'   | '0'   | GrailsReleaseType.RELEASE   | null
        '7.0.0-SNAPSHOT' | '7'   | '0'   | '0'   | GrailsReleaseType.SNAPSHOT  | null
        '7.0.0-RC1'      | '7'   | '0'   | '0'   | GrailsReleaseType.RC        | 1
        '7.0.0-M2'       | '7'   | '0'   | '0'   | GrailsReleaseType.MILESTONE | 2
    }

    @Unroll
    void "'#text' is parsed"(String text, int major, int minor, int patch, GrailsReleaseType type, Integer number) {
        when:
        GrailsVersion version = GrailsVersion.parse(text)

        then:
        version.major == major
        version.minor == minor
        version.patch == patch
        version.releaseType == type
        version.qualifierNumber == number
        version.snapshot == (type == SNAPSHOT)
        version.toString() == text

        where:
        text             || major | minor | patch | type      | number
        '7.0.0'          || 7     | 0     | 0     | RELEASE   | null
        '7.2.13'         || 7     | 2     | 13    | RELEASE   | null
        '10.20.30'       || 10    | 20    | 30    | RELEASE   | null
        '7.0.0-RC1'      || 7     | 0     | 0     | RC        | 1
        '7.0.0-RC12'     || 7     | 0     | 0     | RC        | 12
        '7.0.0-RC0'      || 7     | 0     | 0     | RC        | 0
        '7.0.0-M2'       || 7     | 0     | 0     | MILESTONE | 2
        '7.0.0-M10'      || 7     | 0     | 0     | MILESTONE | 10
        '7.0.0-SNAPSHOT' || 7     | 0     | 0     | SNAPSHOT  | null
        // the wrapper has always read a qualifier without a hyphen before it, and a trailing hyphen
        '7.0.0RC1'       || 7     | 0     | 0     | RC        | 1
        '7.0.0M2'        || 7     | 0     | 0     | MILESTONE | 2
        '7.0.0SNAPSHOT'  || 7     | 0     | 0     | SNAPSHOT  | null
        '7.0.0-'         || 7     | 0     | 0     | RELEASE   | null
        // a qualifier after a dot, as older Grails versions and plugin descriptors write it
        '7.0.0.RC1'      || 7     | 0     | 0     | RC        | 1
        '7.0.0.M1'       || 7     | 0     | 0     | MILESTONE | 1
        '7.0.0.SNAPSHOT' || 7     | 0     | 0     | SNAPSHOT  | null
        '0.5.5.RC1'      || 0     | 5     | 5     | RC        | 1
        // BUILD-SNAPSHOT is a snapshot
        '3.3.10.BUILD-SNAPSHOT' || 3 | 3    | 10    | SNAPSHOT  | null
        '3.0.0.BUILD-SNAPSHOT' || 3 | 0     | 0     | SNAPSHOT  | null
        '3.0.0-BUILD-SNAPSHOT' || 3 | 0     | 0     | SNAPSHOT  | null
        '3.0.0BUILD-SNAPSHOT'  || 3 | 0     | 0     | SNAPSHOT  | null
    }

    @Unroll
    void "'#text' is not a version in the Grails format"(String text) {
        when:
        GrailsVersion.parse(text)

        then:
        thrown(IllegalArgumentException)

        and:
        !GrailsVersion.tryParse(text).present

        where:
        text << [null, '', ' ', 'x', '7', '7.0', '7.0.x', 'x.0.0', 'v7.0.0', '7.0.0.1', ' 7.0.0', '7.0.0 ',
                 '7.0.0.', '7.0.0-.RC1', '7.0.0..RC1', '7.0.0.-RC1', '7.0.0.rc1', '7.0.0.build-snapshot', '7.0.0.BUILD-SNAPSHOT1',
                 '7.0.0-rc1', '7.0.0-RC', '7.0.0-M', '7.0.0--RC1', '7.0.0-alpha1', '7.0.0-RC1-SNAPSHOT', '7.0.0-snapshot',
                 '5.6.15.Final', '7.0.0-Final', '6.4.0.CR1', '7..0', '99999999999.0.0', '7.0.0-RC99999999999']
    }

    @Unroll
    void "'#text' fails with #failure.simpleName: #message"(String text, Class<? extends Exception> failure, String message) {
        when:
        GrailsVersion.parse(text)

        then:
        Exception e = thrown(IllegalArgumentException)
        e.class == failure
        e.message == message

        where:
        text                  || failure                  | message
        '7.0'                 || IllegalArgumentException | 'Invalid Grails Version format: 7.0'
        '7.0.0-rc1'           || IllegalArgumentException | 'Invalid Candidate Version: rc1'
        '7.0.0.Final'         || IllegalArgumentException | 'Invalid Candidate Version: Final'
        '7.0.0.'              || IllegalArgumentException | 'Invalid Candidate Version: .'
        '99999999999.0.0'     || NumberFormatException    | 'For input string: "99999999999"'
        '7.0.0-RC99999999999' || NumberFormatException    | 'For input string: "99999999999"'
    }

    @Unroll
    void "parseStrict reads '#text' as the Grails wrapper always read it"(String text, GrailsReleaseType type, Integer number) {
        when:
        GrailsVersion version = GrailsVersion.parseStrict(text)

        then:
        version.releaseType == type
        version.qualifierNumber == number
        version.toString() == text
        version == GrailsVersion.parse(text)

        where:
        text             || type      | number
        '7.0.0'          || RELEASE   | null
        '7.0.0-RC1'      || RC        | 1
        '7.0.0RC1'       || RC        | 1
        '7.0.0-M2'       || MILESTONE | 2
        '7.0.0M2'        || MILESTONE | 2
        '7.0.0-SNAPSHOT' || SNAPSHOT  | null
        '7.0.0SNAPSHOT'  || SNAPSHOT  | null
        '7.0.0-'         || RELEASE   | null
    }

    @Unroll
    void "parseStrict rejects '#text' as the Grails wrapper always did, with #failure.simpleName: #message"(String text, Class<? extends Exception> failure, String message) {
        when:
        GrailsVersion.parseStrict(text)

        then:
        Exception e = thrown(IllegalArgumentException)
        e.class == failure
        e.message == message

        where:
        text                   || failure                  | message
        '7.0'                  || IllegalArgumentException | 'Invalid Grails Version format: 7.0'
        'v7.0.0'               || IllegalArgumentException | 'Invalid Grails Version format: v7.0.0'
        '7.0.0.M1'             || IllegalArgumentException | 'Invalid Candidate Version: .M1'
        '7.0.0.RC1'            || IllegalArgumentException | 'Invalid Candidate Version: .RC1'
        '7.0.0.SNAPSHOT'       || IllegalArgumentException | 'Invalid Candidate Version: .SNAPSHOT'
        '3.0.0.BUILD-SNAPSHOT' || IllegalArgumentException | 'Invalid Candidate Version: .BUILD-SNAPSHOT'
        '3.0.0-BUILD-SNAPSHOT' || IllegalArgumentException | 'Invalid Candidate Version: BUILD-SNAPSHOT'
        '7.0.0.'               || IllegalArgumentException | 'Invalid Candidate Version: .'
        '7.0.0-rc1'            || IllegalArgumentException | 'Invalid Candidate Version: rc1'
        '7.0.0-RC'             || IllegalArgumentException | 'Invalid Candidate Version: RC'
        '7.0.0-RC1-SNAPSHOT'   || IllegalArgumentException | 'Invalid Candidate Version: RC1-SNAPSHOT'
        '99999999999.0.0'      || NumberFormatException    | 'For input string: "99999999999"'
        '7.0.0-RC99999999999'  || NumberFormatException    | 'For input string: "99999999999"'
    }

    void "versions written differently that rank the same are equal, and keep their text"() {
        expect:
        GrailsVersion.parse('7.0.0RC1') == GrailsVersion.parse('7.0.0-RC1')
        GrailsVersion.parse('7.0.0-') == GrailsVersion.parse('7.0.0')
        GrailsVersion.parse('7.0.0RC1').hashCode() == GrailsVersion.parse('7.0.0-RC1').hashCode()
        GrailsVersion.parse('7.0.0RC1').toString() == '7.0.0RC1'
        GrailsVersion.parse('7.0.0-RC1') != GrailsVersion.parse('7.0.0-RC2')
    }

    @Unroll
    void "'#written' is the same version as '#version', in the natural order and the build order"(String written, String version) {
        given:
        GrailsVersion left = GrailsVersion.parse(written)
        GrailsVersion right = GrailsVersion.parse(version)

        expect:
        left == right
        left.equals(right) && right.equals(left)
        left.hashCode() == right.hashCode()
        left.compareTo(right) == 0
        GrailsVersion.BUILD_ORDER.compare(left, right) == 0
        left.toString() == written

        where:
        written                || version
        '7.0.0.M1'             || '7.0.0-M1'
        '7.0.0.RC1'            || '7.0.0-RC1'
        '7.0.0.SNAPSHOT'       || '7.0.0-SNAPSHOT'
        '3.0.0.BUILD-SNAPSHOT' || '3.0.0-SNAPSHOT'
        '3.0.0-BUILD-SNAPSHOT' || '3.0.0-SNAPSHOT'
        '0.5.5.RC1'            || '0.5.5-RC1'
        '3.3.10.BUILD-SNAPSHOT' || '3.3.10-SNAPSHOT'
    }

    void "a version is parsed without failing"() {
        expect:
        GrailsVersion.tryParse('7.0.0-RC1').get() == GrailsVersion.parse('7.0.0-RC1')
    }

    @Unroll
    void "in the natural order #older is older than #newer"(String older, String newer) {
        given:
        GrailsVersion olderVersion = GrailsVersion.parse(older)
        GrailsVersion newerVersion = GrailsVersion.parse(newer)

        expect:
        olderVersion < newerVersion
        newerVersion > olderVersion
        olderVersion != newerVersion

        where:
        older            | newer
        '7.0.0'          | '7.0.1'
        '7.0.9'          | '7.0.10'
        '7.0.10'         | '7.1.0'
        '7.9.9'          | '8.0.0-SNAPSHOT'
        '7.0.0'          | '7.0.1-SNAPSHOT'
        '7.0.0-SNAPSHOT' | '7.0.0-M1'
        '7.0.0-SNAPSHOT' | '7.0.0-RC9'
        '7.0.0-SNAPSHOT' | '7.0.0'
        '7.0.0-M1'       | '7.0.0-M2'
        '7.0.0-M2'       | '7.0.0-M10'
        '7.0.0-M10'      | '7.0.0-RC1'
        '7.0.0-RC2'      | '7.0.0-RC10'
        '7.0.0-RC10'     | '7.0.0'
        '7.0.0.M1'       | '7.0.0.RC1'
        '7.0.0.RC1'      | '7.0.0'
        '3.0.0.BUILD-SNAPSHOT' | '3.0.0.M1'
        '2.99.99-SNAPSHOT' | '3.0.0.BUILD-SNAPSHOT'
    }

    @Unroll
    void "in the build order #older is older than #newer"(String older, String newer) {
        expect:
        GrailsVersion.BUILD_ORDER.compare(GrailsVersion.parse(older), GrailsVersion.parse(newer)) < 0
        GrailsVersion.BUILD_ORDER.compare(GrailsVersion.parse(newer), GrailsVersion.parse(older)) > 0

        where:
        older            | newer
        '7.0.0'          | '7.0.1-SNAPSHOT'
        '7.9.9'          | '8.0.0-M1'
        '7.0.0-M1'       | '7.0.0-M2'
        '7.0.0-M10'      | '7.0.0-RC1'
        '7.0.0-RC2'      | '7.0.0-RC10'
        '7.0.0-M9'       | '7.0.0-SNAPSHOT'
        '7.0.0-RC9'      | '7.0.0-SNAPSHOT'
        '7.0.0-SNAPSHOT' | '7.0.0'
        '3.3.1'          | '3.3.10.BUILD-SNAPSHOT'
        '0.5.1'          | '0.5.5.RC1'
    }

    void "both orders agree on which versions are the same"() {
        given:
        GrailsVersion version = GrailsVersion.parse('7.0.0-RC2')

        expect:
        version.compareTo(GrailsVersion.parse('7.0.0-RC2')) == 0
        GrailsVersion.BUILD_ORDER.compare(version, GrailsVersion.parse('7.0.0-RC2')) == 0
        version == GrailsVersion.parse('7.0.0-RC2')
        version.hashCode() == GrailsVersion.parse('7.0.0-RC2').hashCode()
        version != GrailsVersion.parse('7.0.0-RC1')
        !version.equals('7.0.0-RC2')
        !version.equals(null)
    }

    void "versions sort from the oldest to the newest in each order"() {
        given:
        List<String> natural = ['7.0.0-SNAPSHOT', '7.0.0-M1', '7.0.0-M2', '7.0.0-RC1', '7.0.0', '7.0.1-SNAPSHOT', '7.0.1', '8.0.0-M1']
        List<String> build = ['7.0.0-M1', '7.0.0-M2', '7.0.0-RC1', '7.0.0-SNAPSHOT', '7.0.0', '7.0.1-SNAPSHOT', '7.0.1', '8.0.0-M1']

        expect:
        natural.reverse().collect { GrailsVersion.parse(it) }.sort()*.toString() == natural
        build.reverse().collect { GrailsVersion.parse(it) }.toSorted(GrailsVersion.BUILD_ORDER)*.toString() == build
    }

    @Unroll
    void "#version meets the minimum #minimum: #expected"(String version, String minimum, GrailsVersionCheck expected) {
        expect:
        GrailsVersion.parse(version).meetsMinimum(GrailsVersion.parse(minimum)) == expected

        where:
        version          | minimum          || expected
        // different numbers: the numbers decide
        '9.0.1-SNAPSHOT' | '9.0.0'          || YES
        '9.0.1'          | '9.0.0-SNAPSHOT' || YES
        '9.1.0-M1'       | '9.0.5'          || YES
        '10.0.0'         | '9.9.9'          || YES
        '8.1.2'          | '9.0.0'          || NO
        '8.9.9-SNAPSHOT' | '9.0.0-M1'       || NO
        '9.0.0'          | '9.0.1-SNAPSHOT' || NO
        // the same numbers, both published: the stability decides
        '9.0.0'          | '9.0.0-RC1'      || YES
        '9.0.0-RC1'      | '9.0.0-M2'       || YES
        '9.0.0-RC2'      | '9.0.0-RC1'      || YES
        '9.0.0-M3'       | '9.0.0-M2'       || YES
        '9.0.0-RC1'      | '9.0.0'          || NO
        '9.0.0-M2'       | '9.0.0-RC1'      || NO
        '9.0.0-RC1'      | '9.0.0-RC2'      || NO
        // the same numbers, exactly one a snapshot: unknown
        '9.0.0-SNAPSHOT' | '9.0.0-RC1'      || UNKNOWN
        '9.0.0-SNAPSHOT' | '9.0.0'          || UNKNOWN
        '9.0.0-SNAPSHOT' | '9.0.0-M1'       || UNKNOWN
        '9.0.0-RC1'      | '9.0.0-SNAPSHOT' || UNKNOWN
        '9.0.0'          | '9.0.0-SNAPSHOT' || UNKNOWN
        // equal versions
        '9.0.0'          | '9.0.0'          || YES
        '9.0.0-RC1'      | '9.0.0-RC1'      || YES
        '9.0.0-SNAPSHOT' | '9.0.0-SNAPSHOT' || YES
        // the qualifier after a dot, and BUILD-SNAPSHOT, are read as after a hyphen
        '4.0.1'          | '3.0.0.BUILD-SNAPSHOT' || YES
        '9.0.0'          | '9.0.0.BUILD-SNAPSHOT' || UNKNOWN
        '9.0.0.RC1'      | '9.0.0.M2'       || YES
        '9.0.0.M1'       | '9.0.0-RC1'      || NO
    }

    void "the newest version is taken from the accepted release types in the natural order"() {
        given:
        List<GrailsVersion> versions = ['7.0.0', '7.0.5', '7.0.5-RC1', '7.1.0-M1', '7.0.10', '7.1.0-SNAPSHOT', '8.1.1', '8.1.2-SNAPSHOT']
                .collect { GrailsVersion.parse(it) }

        expect:
        GrailsVersion.newest(versions, [RELEASE] as Set).get().toString() == '8.1.1'
        GrailsVersion.newest(versions, RC.andMoreStable()).get().toString() == '8.1.1'
        GrailsVersion.newest(versions, SNAPSHOT.andMoreStable()).get().toString() == '8.1.2-SNAPSHOT'
        GrailsVersion.newest(versions, [RC] as Set).get().toString() == '7.0.5-RC1'
        GrailsVersion.newest(versions, [MILESTONE, SNAPSHOT] as Set).get().toString() == '8.1.2-SNAPSHOT'
    }

    void "among versions with the same numbers the most published one is the newest"() {
        given:
        List<GrailsVersion> versions = ['7.1.0-SNAPSHOT', '7.1.0-RC1', '7.1.0-M1'].collect { GrailsVersion.parse(it) }

        expect:
        GrailsVersion.newest(versions, SNAPSHOT.andMoreStable()).get().toString() == '7.1.0-RC1'
    }

    void "there is no newest version when no version is accepted"() {
        given:
        List<GrailsVersion> versions = ['7.0.0', '7.0.5'].collect { GrailsVersion.parse(it) }

        expect:
        !GrailsVersion.newest(versions, [SNAPSHOT] as Set).present
        !GrailsVersion.newest(versions, [] as Set).present
        !GrailsVersion.newest([], RELEASE.andMoreStable()).present
    }
}
