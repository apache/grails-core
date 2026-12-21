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
package org.apache.grails.version;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The kind of release a version is.
 *
 * <p>The constants are declared from the least stable to the most stable: a snapshot, a milestone,
 * a release candidate and a release. That stability rank is what the natural order of
 * {@link GrailsVersion} uses among versions with the same numbers, and what
 * {@link #andMoreStable()} uses to say which kinds of release a caller accepts.
 * {@link #byBuildOrder()} ranks them by how recent their code is instead.</p>
 *
 * <p>The names of the constants are part of the contract: tools read them from configuration,
 * such as an environment variable listing the release types to accept.</p>
 */
public enum GrailsReleaseType {

    /** A development build, such as {@code 7.0.0-SNAPSHOT}, never published as a release. */
    SNAPSHOT,

    /** A milestone, such as {@code 7.0.0-M1}. */
    MILESTONE,

    /** A release candidate, such as {@code 7.0.0-RC1}. */
    RC,

    /** A final release, such as {@code 7.0.0}. */
    RELEASE;

    /**
     * The release types of versions with the same numbers, from the one with the oldest code to the one with the
     * newest: development snapshots follow the milestones and release candidates they build on.
     */
    private static final List<GrailsReleaseType> BUILD_ORDER = List.of(MILESTONE, RC, SNAPSHOT, RELEASE);

    /**
     * @return {@code true} for every release type but {@link #SNAPSHOT}
     */
    public boolean isPublished() {
        return this != SNAPSHOT;
    }

    /**
     * Whether a version of this release type carries a number of its own, as {@code M2} and {@code RC2} do.
     *
     * @return {@code true} for milestones and release candidates
     */
    public boolean isNumbered() {
        return this == MILESTONE || this == RC;
    }

    /**
     * Whether this release type is at least as stable as another.
     *
     * @param other the release type to compare with
     * @return {@code true} if this release type is the other one or a more stable one
     */
    public boolean isAtLeastAsStableAs(GrailsReleaseType other) {
        return compareTo(other) >= 0;
    }

    /**
     * This release type and every release type that is more stable, the set to accept when this is the least stable
     * release type allowed.
     *
     * @return the release types, from the most stable to this one
     */
    public Set<GrailsReleaseType> andMoreStable() {
        Set<GrailsReleaseType> types = new LinkedHashSet<>();
        GrailsReleaseType[] values = values();
        for (int i = values.length - 1; i >= 0; i--) {
            if (values[i].isAtLeastAsStableAs(this)) {
                types.add(values[i]);
            }
        }
        return Collections.unmodifiableSet(types);
    }

    /**
     * Orders release types from the least stable to the most stable: snapshot, milestone, release candidate, release.
     *
     * @return a comparator by stability
     */
    public static Comparator<GrailsReleaseType> byStability() {
        return Comparator.naturalOrder();
    }

    /**
     * Orders release types by how recent the code of a build of the same version is: milestone, release candidate,
     * snapshot, release.
     *
     * @return a comparator by build order
     */
    public static Comparator<GrailsReleaseType> byBuildOrder() {
        return Comparator.comparingInt(BUILD_ORDER::indexOf);
    }
}
