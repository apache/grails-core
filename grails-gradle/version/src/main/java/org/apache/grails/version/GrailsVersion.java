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

import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A version of Apache Grails, in the format Grails publishes its versions in: {@code X.Y.Z} for a
 * release, {@code X.Y.Z-M<n>} for a milestone, {@code X.Y.Z-RC<n>} for a release candidate and
 * {@code X.Y.Z-SNAPSHOT} for a development build, such as {@code 7.0.0}, {@code 7.0.0-M2},
 * {@code 7.0.0-RC1} or {@code 7.0.0-SNAPSHOT}.
 *
 * <p>{@link #parse(String)} also reads the forms older Grails versions and plugin descriptors use: the
 * qualifier may follow a dot instead of a hyphen, as in {@code 7.0.0.RC1}, or nothing, as in
 * {@code 7.0.0RC1}, and {@code BUILD-SNAPSHOT} is a snapshot, as in {@code 3.0.0.BUILD-SNAPSHOT}. A
 * release may end with a hyphen, as in {@code 7.0.0-}. The qualifiers {@code M}, {@code RC},
 * {@code SNAPSHOT} and {@code BUILD-SNAPSHOT} are case-sensitive, and no other text is a version.
 * {@link #parseStrict(String)} reads exactly the versions the Grails wrapper has always read, which
 * do not include a qualifier after a dot or {@code BUILD-SNAPSHOT}.</p>
 *
 * <p>Versions are ordered in two ways, from the oldest to the newest. Both compare the numbers
 * first, {@code major}, {@code minor} and {@code patch}, and then the number of a milestone or
 * release candidate of the same kind; they differ in how they rank the release types of versions
 * with the same numbers:</p>
 *
 * <ul>
 *     <li>The natural order ranks them by {@link GrailsReleaseType#byStability() stability}:
 *     {@code 7.0.0-SNAPSHOT < 7.0.0-M1 < 7.0.0-RC1 < 7.0.0}. It answers which version is the more
 *     final one.</li>
 *     <li>{@link #BUILD_ORDER} ranks them by {@link GrailsReleaseType#byBuildOrder() build order}:
 *     {@code 7.0.0-M1 < 7.0.0-RC1 < 7.0.0-SNAPSHOT < 7.0.0}. It answers which build has the newest
 *     code.</li>
 * </ul>
 *
 * <p>Two versions are equal, and have the same hash code, when they have the same numbers, release type
 * and milestone or release candidate number, however they are written: {@code 7.0.0RC1} and
 * {@code 7.0.0.RC1} equal {@code 7.0.0-RC1}, and {@code 3.0.0.BUILD-SNAPSHOT} equals
 * {@code 3.0.0-SNAPSHOT}. {@link #toString()} returns the text a version was written as. Instances are
 * immutable.</p>
 */
public final class GrailsVersion implements Comparable<GrailsVersion> {

    /** The qualifier follows a hyphen, a dot or nothing; a dot only when a qualifier follows it. */
    private static final Pattern VERSION = Pattern.compile("^(\\d+)[.](\\d+)[.](\\d+)(?:-|\\.(?=.))?(.*)$");

    /** The format the Grails wrapper has always read: the qualifier follows a hyphen or nothing. */
    private static final Pattern STRICT_VERSION = Pattern.compile("^(\\d+)[.](\\d+)[.](\\d+)-?(.*)$");

    private static final Pattern RELEASE_CANDIDATE = Pattern.compile("^RC(\\d+)$");

    private static final Pattern MILESTONE = Pattern.compile("^M(\\d+)$");

    private static final Pattern SNAPSHOT = Pattern.compile("^(?:BUILD-)?SNAPSHOT$");

    private static final Pattern STRICT_SNAPSHOT = Pattern.compile("^SNAPSHOT$");

    private static final Comparator<GrailsVersion> NUMBERS = Comparator
            .comparingInt(GrailsVersion::getMajor)
            .thenComparingInt(GrailsVersion::getMinor)
            .thenComparingInt(GrailsVersion::getPatch);

    private static final Comparator<GrailsVersion> NATURAL_ORDER = ordering(GrailsReleaseType.byStability());

    /**
     * Orders versions by which build has the newest code: by their numbers, then milestones, release candidates,
     * snapshots and releases, then by the number of a milestone or release candidate. A snapshot of a version is
     * newer than its milestones and release candidates and older than its release.
     */
    public static final Comparator<GrailsVersion> BUILD_ORDER = ordering(GrailsReleaseType.byBuildOrder());

    private final String text;
    private final int major;
    private final int minor;
    private final int patch;
    private final GrailsReleaseType releaseType;
    private final Integer qualifierNumber;

    private GrailsVersion(String text, int major, int minor, int patch, GrailsReleaseType releaseType, Integer qualifierNumber) {
        this.text = text;
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.releaseType = releaseType;
        this.qualifierNumber = qualifierNumber;
    }

    /**
     * Parses a version, with its qualifier after a hyphen, a dot or nothing, such as {@code 7.0.0-RC1},
     * {@code 7.0.0.RC1} or {@code 3.0.0.BUILD-SNAPSHOT}.
     *
     * @param text the version, such as {@code 7.0.0-RC1}
     * @return the version
     * @throws IllegalArgumentException if the text is not a version in the Grails format, or a
     *         {@link NumberFormatException} if a number in it is too large
     */
    public static GrailsVersion parse(String text) {
        return parse(text, VERSION, SNAPSHOT);
    }

    /**
     * Parses a version exactly as the Grails wrapper has always read one: the qualifier {@code M<n>},
     * {@code RC<n>} or {@code SNAPSHOT} follows a hyphen or nothing, as in {@code 7.0.0-RC1} or
     * {@code 7.0.0RC1}. A qualifier after a dot, such as {@code 7.0.0.M1}, and {@code BUILD-SNAPSHOT}
     * are not read.
     *
     * @param text the version, such as {@code 7.0.0-RC1}
     * @return the version
     * @throws IllegalArgumentException if the text is not a version the wrapper reads: with the message
     *         {@code Invalid Grails Version format: <text>} if it does not start with three numbers, or
     *         {@code Invalid Candidate Version: <qualifier>} for an unknown qualifier; or a
     *         {@link NumberFormatException} if a number in it is too large
     */
    public static GrailsVersion parseStrict(String text) {
        return parse(text, STRICT_VERSION, STRICT_SNAPSHOT);
    }

    private static GrailsVersion parse(String text, Pattern format, Pattern snapshot) {
        if (text == null) {
            throw new IllegalArgumentException("Invalid Grails Version format: null");
        }
        Matcher matcher = format.matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid Grails Version format: " + text);
        }
        int major = Integer.parseInt(matcher.group(1));
        int minor = Integer.parseInt(matcher.group(2));
        int patch = Integer.parseInt(matcher.group(3));

        String qualifier = matcher.group(4);
        if (qualifier.isEmpty()) {
            return new GrailsVersion(text, major, minor, patch, GrailsReleaseType.RELEASE, null);
        }
        Matcher releaseCandidate = RELEASE_CANDIDATE.matcher(qualifier);
        if (releaseCandidate.matches()) {
            return new GrailsVersion(text, major, minor, patch, GrailsReleaseType.RC, Integer.parseInt(releaseCandidate.group(1)));
        }
        Matcher milestone = MILESTONE.matcher(qualifier);
        if (milestone.matches()) {
            return new GrailsVersion(text, major, minor, patch, GrailsReleaseType.MILESTONE, Integer.parseInt(milestone.group(1)));
        }
        if (snapshot.matcher(qualifier).matches()) {
            return new GrailsVersion(text, major, minor, patch, GrailsReleaseType.SNAPSHOT, null);
        }
        throw new IllegalArgumentException("Invalid Candidate Version: " + qualifier);
    }

    /**
     * Parses a version, as {@link #parse(String)} does, without failing on text that is not one.
     *
     * @param text the version, may be {@code null}
     * @return the version, or empty if the text is not a version in the Grails format
     */
    public static Optional<GrailsVersion> tryParse(String text) {
        try {
            return Optional.of(parse(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The newest of the versions whose release type is accepted, in the natural order: the versions are filtered
     * by their release type first, and the newest of the rest is taken.
     *
     * @param versions the versions to choose from
     * @param acceptedTypes the release types to accept
     * @return the newest accepted version, or empty if no version is accepted
     */
    public static Optional<GrailsVersion> newest(Collection<GrailsVersion> versions, Set<GrailsReleaseType> acceptedTypes) {
        return versions.stream()
                .filter(Objects::nonNull)
                .filter(version -> acceptedTypes.contains(version.releaseType))
                .max(NATURAL_ORDER);
    }

    /**
     * @return the major version
     */
    public int getMajor() {
        return major;
    }

    /**
     * @return the minor version
     */
    public int getMinor() {
        return minor;
    }

    /**
     * @return the patch version
     */
    public int getPatch() {
        return patch;
    }

    /**
     * @return the release type
     */
    public GrailsReleaseType getReleaseType() {
        return releaseType;
    }

    /**
     * @return the number of a milestone or release candidate, such as {@code 2} for {@code RC2}, or {@code null}
     *         for a release or a snapshot
     */
    public Integer getQualifierNumber() {
        return qualifierNumber;
    }

    /**
     * @return {@code true} if this is a development build
     */
    public boolean isSnapshot() {
        return releaseType == GrailsReleaseType.SNAPSHOT;
    }

    /**
     * Whether this version meets a minimum version.
     *
     * <ul>
     *     <li>Versions with different numbers are decided by their numbers: {@code 9.0.1-SNAPSHOT} meets
     *     {@code 9.0.0}, and {@code 8.1.2} does not.</li>
     *     <li>Equal versions meet each other, also two snapshots of the same version.</li>
     *     <li>Two published versions with the same numbers are decided by their stability: {@code 9.0.0} meets
     *     {@code 9.0.0-RC1}, {@code 9.0.0-RC1} meets {@code 9.0.0-M2}, and {@code 9.0.0-RC1} does not meet
     *     {@code 9.0.0}.</li>
     *     <li>A snapshot and a published version with the same numbers cannot be decided: the snapshot can hold the
     *     code of any build of its version.</li>
     * </ul>
     *
     * @param minimum the minimum version
     * @return {@link GrailsVersionCheck#YES}, {@link GrailsVersionCheck#NO} or {@link GrailsVersionCheck#UNKNOWN}
     */
    public GrailsVersionCheck meetsMinimum(GrailsVersion minimum) {
        int numbers = NUMBERS.compare(this, minimum);
        if (numbers != 0) {
            return numbers > 0 ? GrailsVersionCheck.YES : GrailsVersionCheck.NO;
        }
        if (equals(minimum)) {
            return GrailsVersionCheck.YES;
        }
        if (isSnapshot() || minimum.isSnapshot()) {
            return GrailsVersionCheck.UNKNOWN;
        }
        return compareTo(minimum) > 0 ? GrailsVersionCheck.YES : GrailsVersionCheck.NO;
    }

    /**
     * Compares versions in their natural order, from the oldest to the newest: by their numbers, then by the
     * stability of their release type, then by the number of a milestone or release candidate.
     */
    @Override
    public int compareTo(GrailsVersion other) {
        return NATURAL_ORDER.compare(this, other);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GrailsVersion version && compareTo(version) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(major, minor, patch, releaseType, qualifierNumber);
    }

    /**
     * @return the version as it was written
     */
    @Override
    public String toString() {
        return text;
    }

    /**
     * Every order of versions compares their numbers first and the number of a milestone or release candidate last;
     * they differ only in how they rank the release types of versions with the same numbers.
     */
    private static Comparator<GrailsVersion> ordering(Comparator<GrailsReleaseType> releaseTypes) {
        return NUMBERS
                .thenComparing(GrailsVersion::getReleaseType, releaseTypes)
                .thenComparing(GrailsVersion::getQualifierNumber, Comparator.nullsFirst(Comparator.<Integer>naturalOrder()));
    }
}
