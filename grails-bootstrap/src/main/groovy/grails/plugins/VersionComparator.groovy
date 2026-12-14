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
package grails.plugins

import java.util.regex.Matcher
import java.util.regex.Pattern

import groovy.transform.CompileStatic

/**
 * A comparator that orders versions from oldest to newest, following SemVer 2.0 precedence
 * rules while preserving Grails's established milestone/RC/snapshot tier order.
 *
 * <p>Build metadata ({@code +build}) is ignored for precedence per SemVer 2.0 section 10.
 * Core numeric components are compared first (padding shorter versions with zeros so {@code 7.0}
 * equals {@code 7.0.0}). Any pre-release version sorts strictly before the final release of the
 * same core version:</p>
 *
 * <pre>
 * 10.0.0-0 &lt; 10.0.0-alpha.1 &lt; 10.0.0-beta.1 &lt; 10.0.0-M1 &lt; 10.0.0-RC1 &lt; 10.0.0-SNAPSHOT &lt; 10.0.0
 * </pre>
 *
 * <p>Both dotted ({@code 7.0.0.M1}) and hyphenated ({@code 7.0.0-M1}) forms are accepted.
 * Other pre-release identifiers are compared dot-by-dot per SemVer 2.0 section 11.</p>
 */
@CompileStatic
class VersionComparator implements Comparator<String> {

    private static final String SNAPSHOT = 'SNAPSHOT'
    private static final String RELEASE_CANDIDATE = 'RC'
    private static final String MILESTONE = 'M'
    private static final String BETA = 'BETA'
    private static final String ALPHA = 'ALPHA'
    private static final Set<String> FINAL_QUALIFIERS = ['RELEASE', 'FINAL', 'GA'].toSet().asImmutable()

    static private final List<String> SNAPSHOT_SUFFIXES = ['-SNAPSHOT', '.BUILD-SNAPSHOT'].asImmutable()

    private static final Pattern DIGITS = ~/\d+/
    private static final Pattern NUMERIC_PREFIX = ~/(\d+)-(.+)/
    private static final Pattern TRAILING_DIGITS = ~/(\d+)$/

    private static final int TIER_FINAL = 6
    private static final int TIER_SNAPSHOT = 5
    private static final int TIER_RELEASE_CANDIDATE = 4
    private static final int TIER_MILESTONE = 3
    private static final int TIER_BETA = 2
    private static final int TIER_ALPHA = 1
    private static final int TIER_OTHER_PRERELEASE = 0

    int compare(String o1, String o2) {
        String left = o1?.trim()
        String right = o2?.trim()

        if (left == '*') {
            return right == '*' ? 0 : 1
        }
        if (right == '*') {
            return -1
        }

        ParsedVersion v1
        try {
            v1 = parse(left)
        }
        catch (NumberFormatException e) {
            throw new InvalidVersionException("Cannot compare versions, left side [$o1] is invalid: ${e.message}")
        }
        ParsedVersion v2
        try {
            v2 = parse(right)
        }
        catch (NumberFormatException e) {
            throw new InvalidVersionException("Cannot compare versions, right side [$o2] is invalid: ${e.message}")
        }

        int result = compareNumbers(v1.numbers, v2.numbers)
        if (result == 0) {
            result = compareQualifiers(v1, v2)
        }
        return result
    }

    boolean equals(obj) { false }

    /**
     * Removes any suffixes that indicate that the version is a kind of snapshot
     */
    @CompileStatic
    protected String deSnapshot(String version) {
        String suffix = SNAPSHOT_SUFFIXES.find { String it -> version?.endsWith(it) }
        if (suffix) {
            return version[0..-(suffix.size() + 1)]
        } else {
            return version
        }
    }

    @CompileStatic
    protected boolean isSnapshot(String version) {
        SNAPSHOT_SUFFIXES.any { String it -> version?.endsWith(it) }
    }

    /**
     * Splits a version into its leading numeric components and an optional pre-release qualifier,
     * ignoring any SemVer 2.0 {@code +build} metadata.
     *
     * @throws NumberFormatException if a numeric component cannot be parsed as an {@code int};
     *   callers are expected to translate this into an {@link InvalidVersionException}.
     */
    private static ParsedVersion parse(String version) {
        List<Integer> numbers = []
        String qualifier = null
        if (version) {
            String withoutBuild = stripBuildMetadata(version)
            String[] parts = withoutBuild.split(/\./)
            for (int i = 0; i < parts.length; i++) {
                String token = parts[i]
                if (DIGITS.matcher(token).matches()) {
                    numbers.add(Integer.parseInt(token))
                    continue
                }
                StringBuilder rest = new StringBuilder()
                Matcher matcher = NUMERIC_PREFIX.matcher(token)
                if (matcher.matches()) {
                    numbers.add(Integer.parseInt(matcher.group(1)))
                    rest.append(matcher.group(2))
                } else {
                    rest.append(token)
                }
                for (int j = i + 1; j < parts.length; j++) {
                    rest.append('.').append(parts[j])
                }
                qualifier = normalizeQualifier(rest.toString())
                break
            }
        }
        int tier = qualifierTier(qualifier)
        int number = isNumberedTier(tier) ? qualifierNumber(qualifier) : 0
        return new ParsedVersion(numbers, qualifier, tier, number)
    }

    private static String stripBuildMetadata(String version) {
        int plus = version.indexOf('+')
        return plus >= 0 ? version.substring(0, plus) : version
    }

    private static boolean isNumberedTier(int tier) {
        tier == TIER_ALPHA || tier == TIER_BETA || tier == TIER_MILESTONE || tier == TIER_RELEASE_CANDIDATE
    }

    private static int compareNumbers(List<Integer> a, List<Integer> b) {
        int max = Math.max(a.size(), b.size())
        for (int i = 0; i < max; i++) {
            int left = i < a.size() ? a.get(i) : 0
            int right = i < b.size() ? b.get(i) : 0
            int result = Integer.compare(left, right)
            if (result != 0) {
                return result
            }
        }
        return 0
    }

    private static int compareQualifiers(ParsedVersion v1, ParsedVersion v2) {
        if (v1.qualifierTier != v2.qualifierTier) {
            return Integer.compare(v1.qualifierTier, v2.qualifierTier)
        }
        if (isNumberedTier(v1.qualifierTier)) {
            return Integer.compare(v1.qualifierNumber, v2.qualifierNumber)
        }
        if (v1.qualifierTier == TIER_OTHER_PRERELEASE) {
            return comparePreReleaseIdentifiers(v1.qualifier, v2.qualifier)
        }
        return 0
    }

    private static int comparePreReleaseIdentifiers(String q1, String q2) {
        String[] p1 = q1.split(/\./)
        String[] p2 = q2.split(/\./)
        int min = Math.min(p1.length, p2.length)
        for (int i = 0; i < min; i++) {
            String a = p1[i]
            String b = p2[i]
            boolean aNum = DIGITS.matcher(a).matches()
            boolean bNum = DIGITS.matcher(b).matches()
            int cmp
            if (aNum && bNum) {
                cmp = Integer.compare(Integer.parseInt(a), Integer.parseInt(b))
            } else if (aNum != bNum) {
                // SemVer 2.0 section 11.4.3: numeric identifiers always have lower precedence than non-numeric
                cmp = aNum ? -1 : 1
            } else {
                cmp = a.compareTo(b)
            }
            if (cmp != 0) {
                return cmp
            }
        }
        return Integer.compare(p1.length, p2.length)
    }

    private static String normalizeQualifier(String qualifier) {
        if (qualifier == null) {
            return null
        }
        String upper = qualifier.toUpperCase(Locale.ROOT)
        return upper.contains(SNAPSHOT) ? SNAPSHOT : upper
    }

    private static int qualifierTier(String qualifier) {
        if (qualifier == null || qualifier.isEmpty() || FINAL_QUALIFIERS.contains(qualifier)) {
            return TIER_FINAL
        }
        if (qualifier.contains(SNAPSHOT)) {
            return TIER_SNAPSHOT
        }
        if (matchesPrefix(qualifier, RELEASE_CANDIDATE)) {
            return TIER_RELEASE_CANDIDATE
        }
        if (matchesPrefix(qualifier, MILESTONE)) {
            return TIER_MILESTONE
        }
        if (matchesPrefix(qualifier, BETA)) {
            return TIER_BETA
        }
        if (matchesPrefix(qualifier, ALPHA)) {
            return TIER_ALPHA
        }
        return TIER_OTHER_PRERELEASE
    }

    private static boolean matchesPrefix(String qualifier, String prefix) {
        if (!qualifier.startsWith(prefix)) {
            return false
        }
        if (qualifier.length() == prefix.length()) {
            return true
        }
        char next = qualifier.charAt(prefix.length())
        return Character.isDigit(next) || next == (char) '.' || next == (char) '-'
    }

    private static int qualifierNumber(String qualifier) {
        if (qualifier == null) {
            return 0
        }
        Matcher matcher = TRAILING_DIGITS.matcher(qualifier)
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0
    }

    @CompileStatic
    private static class ParsedVersion {

        final List<Integer> numbers
        final String qualifier
        final int qualifierTier
        final int qualifierNumber

        ParsedVersion(List<Integer> numbers, String qualifier, int qualifierTier, int qualifierNumber) {
            this.numbers = numbers
            this.qualifier = qualifier
            this.qualifierTier = qualifierTier
            this.qualifierNumber = qualifierNumber
        }
    }
}
