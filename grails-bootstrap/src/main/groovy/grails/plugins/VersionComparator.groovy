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
 * A comparator that orders versions from oldest to newest using Grails's established pre-release
 * tier order and SemVer-style dot-by-dot comparison within a tier.
 *
 * <p>Build metadata ({@code +build}) is ignored for precedence. Core numeric components are
 * compared first (padding shorter versions with zeros so {@code 7.0} equals {@code 7.0.0}).
 * Standard Maven/Spring/Hibernate final qualifiers ({@code .RELEASE}, {@code .Final}, {@code .GA})
 * sort equal to the final release. Any pre-release version sorts strictly before the final release
 * of the same core version:</p>
 *
 * <pre>
 * 10.0.0-0 &lt; 10.0.0-alpha.1 &lt; 10.0.0-beta.1 &lt; 10.0.0-M1 &lt; 10.0.0-RC1 &lt; 10.0.0-SNAPSHOT &lt; 10.0.0
 * </pre>
 *
 * <p>Both dotted ({@code 7.0.0.M1}) and hyphenated ({@code 7.0.0-M1}) forms are accepted.
 * Within a pre-release tier, dot-separated identifiers are compared left-to-right: purely numeric
 * identifiers are compared with arbitrary numeric precision and sort before non-numeric
 * identifiers, non-numeric identifiers are compared lexically, and a longer identifier list sorts
 * after a shorter prefix.</p>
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
        return new ParsedVersion(numbers, qualifier, tier)
    }

    private static String stripBuildMetadata(String version) {
        int plus = version.indexOf('+')
        return plus >= 0 ? version.substring(0, plus) : version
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
        if (v1.qualifierTier == TIER_FINAL || v1.qualifierTier == TIER_SNAPSHOT) {
            return 0
        }
        String r1 = tierRemainder(v1.qualifier, v1.qualifierTier)
        String r2 = tierRemainder(v2.qualifier, v2.qualifierTier)
        return comparePreReleaseIdentifiers(r1, r2)
    }

    private static String tierRemainder(String qualifier, int tier) {
        String prefix
        switch (tier) {
            case TIER_ALPHA:
                prefix = ALPHA
                break
            case TIER_BETA:
                prefix = BETA
                break
            case TIER_MILESTONE:
                prefix = MILESTONE
                break
            case TIER_RELEASE_CANDIDATE:
                prefix = RELEASE_CANDIDATE
                break
            default:
                return qualifier
        }
        String rest = qualifier.substring(prefix.length())
        if (!rest.isEmpty() && (rest.charAt(0) == (char) '.' || rest.charAt(0) == (char) '-')) {
            rest = rest.substring(1)
        }
        return rest
    }

    private static int comparePreReleaseIdentifiers(String q1, String q2) {
        boolean e1 = q1 == null || q1.isEmpty()
        boolean e2 = q2 == null || q2.isEmpty()
        if (e1 || e2) {
            return e1 == e2 ? 0 : (e1 ? -1 : 1)
        }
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
                cmp = new BigInteger(a).compareTo(new BigInteger(b))
            } else if (aNum != bNum) {
                // Numeric identifiers always have lower precedence than non-numeric
                cmp = aNum ? -1 : 1
            } else {
                cmp = Integer.signum(a.compareTo(b))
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

    @CompileStatic
    private static class ParsedVersion {

        final List<Integer> numbers
        final String qualifier
        final int qualifierTier

        ParsedVersion(List<Integer> numbers, String qualifier, int qualifierTier) {
            this.numbers = numbers
            this.qualifier = qualifier
            this.qualifierTier = qualifierTier
        }
    }
}
