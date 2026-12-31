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

class GrailsReleaseTypeSpec extends Specification {

    void "the release types are ranked from the least stable to the most stable"() {
        expect:
        GrailsReleaseType.values() as List == [SNAPSHOT, MILESTONE, RC, RELEASE]
        [RELEASE, SNAPSHOT, RC, MILESTONE].toSorted(GrailsReleaseType.byStability()) == [SNAPSHOT, MILESTONE, RC, RELEASE]
    }

    void "the release types are ranked by how recent the code of a build of the same version is"() {
        expect:
        [RELEASE, SNAPSHOT, RC, MILESTONE].toSorted(GrailsReleaseType.byBuildOrder()) == [MILESTONE, RC, SNAPSHOT, RELEASE]
    }

    @Unroll
    void "accepting #type as the least stable release type accepts #expected"(GrailsReleaseType type, List<GrailsReleaseType> expected) {
        expect:
        type.andMoreStable() as List == expected

        where:
        type      || expected
        RELEASE   || [RELEASE]
        RC        || [RELEASE, RC]
        MILESTONE || [RELEASE, RC, MILESTONE]
        SNAPSHOT  || [RELEASE, RC, MILESTONE, SNAPSHOT]
    }

    void "the accepted release types cannot be changed"() {
        when:
        RC.andMoreStable().add(SNAPSHOT)

        then:
        thrown(UnsupportedOperationException)
    }

    @Unroll
    void "#type is at least as stable as #other: #expected"(GrailsReleaseType type, GrailsReleaseType other, boolean expected) {
        expect:
        type.isAtLeastAsStableAs(other) == expected

        where:
        type      | other     || expected
        RELEASE   | RELEASE   || true
        RELEASE   | SNAPSHOT  || true
        RC        | MILESTONE || true
        RC        | RELEASE   || false
        MILESTONE | RC        || false
        SNAPSHOT  | MILESTONE || false
        SNAPSHOT  | SNAPSHOT  || true
    }

    @Unroll
    void "#type is published: #published, and numbered: #numbered"(GrailsReleaseType type, boolean published, boolean numbered) {
        expect:
        type.published == published
        type.numbered == numbered

        where:
        type      || published | numbered
        RELEASE   || true      | false
        RC        || true      | true
        MILESTONE || true      | true
        SNAPSHOT  || false     | false
    }

    void "the names of the release types are the names configuration uses"() {
        expect:
        GrailsReleaseType.valueOf('RELEASE') == RELEASE
        GrailsReleaseType.valueOf('RC') == RC
        GrailsReleaseType.valueOf('MILESTONE') == MILESTONE
        GrailsReleaseType.valueOf('SNAPSHOT') == SNAPSHOT
    }
}
