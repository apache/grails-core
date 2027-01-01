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
 * Evaluates SemVer 2.0 version range expressions for Grails plugins and {@code grailsVersion}
 * compatibility checks.
 *
 * <p>Supported expressions:</p>
 * <ul>
 *     <li>{@code *} — matches any version (including unversioned plugins)</li>
 *     <li>Exact version: {@code 9.0.0}, {@code 9.0.0-RC1}</li>
 *     <li>Comparators (space-separated AND): {@code >=9.0.0}, {@code >=9.0.0 <10.0.0}, {@code >9.0.0 <=9.5.0}</li>
 *     <li>Disjunction (OR): {@code >=9.0.0 <10.0.0 || >=10.2.0}</li>
 *     <li>Caret range: {@code ^9.1.2} ({@code >=9.1.2 <10.0.0}), {@code ^0.2.3} ({@code >=0.2.3 <0.3.0})</li>
 *     <li>Tilde range: {@code ~9.1.2} ({@code >=9.1.2 <9.2.0}), {@code ~9} ({@code >=9.0.0 <10.0.0})</li>
 *     <li>Interval notation: {@code [9.0.0,10.0.0)}, {@code [9.0.0,10.0.0]}, {@code (9.0.0,10.0.0)}, {@code [9.0.0,)}</li>
 * </ul>
 *
 * <p>Pre-release qualifiers follow {@link VersionComparator} ordering
 * ({@code M1 < M2 < RC1 < SNAPSHOT < final}) rather than stripping qualifiers.</p>
 */
@CompileStatic
class GrailsVersionUtils {

    private static final Pattern INTERVAL_PATTERN = ~/^([\[\(])\s*([^,]*)\s*,\s*([^\)\]]*)\s*([\)\]])$/
    private static final Pattern COMPARATOR_PATTERN = ~/^(>=|<=|==|>|<|=|\^|~)\s*(.+)$/
    private static final String VERSION_TOKEN = /\d+(?:\.\d+)*(?:[.-][0-9A-Za-z][0-9A-Za-z._-]*+)?(?:\+[0-9A-Za-z][0-9A-Za-z._-]*+)?/
    private static final String LEGACY_ENDPOINT = '(?:\\*|' + VERSION_TOKEN + ')'
    private static final Pattern VERSION_PATTERN = Pattern.compile('^' + VERSION_TOKEN + '$')
    private static final Pattern LEGACY_RANGE_PATTERN = Pattern.compile('^(' + LEGACY_ENDPOINT + /)(?:\s+>\s+|>\s*)(/ + LEGACY_ENDPOINT + ')$')
    private static final Set<String> COMPARATOR_OPERATORS = Set.of('>=', '<=', '==', '>', '<', '=', '^', '~')
    private static final Pattern NUMERIC_PART = ~/^(\d+)/

    /**
     * Check if the candidate version satisfies the required version range expression.
     *
     * <p>A required version of {@code *}, which a dependency declared by name alone requires, accepts every
     * version. A plugin without a version, one compiled outside a build that sets it, cannot be checked against
     * any other range, so it meets only {@code *}.</p>
     *
     * @param pluginVersion The actual version, or {@code null} when unknown
     * @param requiredVersion The required SemVer version range expression
     * @return {@code true} if {@code pluginVersion} satisfies {@code requiredVersion}
     */
    static boolean isValidVersion(String pluginVersion, String requiredVersion) {
        if (requiredVersion == null) {
            return false
        }
        String trimmedRange = requiredVersion.trim()
        if (trimmedRange == '*') {
            return true
        }
        if (pluginVersion == null || pluginVersion.trim().isEmpty()) {
            return false
        }
        String candidate = pluginVersion.trim()
        if (!isValidVersionToken(candidate)) {
            return false
        }
        VersionComparator comparator = new VersionComparator()

        // Disjunction (OR): any branch satisfying the candidate matches
        String[] branches = trimmedRange.split(/\s*\|\|\s*/)
        for (String branch : branches) {
            String expr = branch.trim()
            if (expr && matchesBranch(candidate, expr, comparator)) {
                return true
            }
        }
        return false
    }

    private static boolean matchesBranch(String candidate, String branch, VersionComparator comparator) {
        if (branch == '*') {
            return true
        }
        Matcher interval = INTERVAL_PATTERN.matcher(branch)
        if (interval.matches()) {
            return matchesInterval(candidate, interval.group(1) == '[', interval.group(2).trim(),
                    interval.group(3).trim(), interval.group(4) == ']', comparator)
        }
        Matcher legacy = LEGACY_RANGE_PATTERN.matcher(branch)
        if (legacy.matches()) {
            String lower = legacy.group(1).trim()
            String upper = legacy.group(2).trim()
            boolean lowerOk = lower == '*' || comparator.compare(candidate, lower) >= 0
            boolean upperOk = upper == '*' || comparator.compare(candidate, upper) <= 0
            return lowerOk && upperOk
        }

        // Conjunction (AND): space-separated comparators (normalizing operator + space + version)
        List<String> tokens = tokenizeComparators(branch)
        if (tokens.isEmpty()) {
            return false
        }
        for (String token : tokens) {
            if (!matchesSingleToken(candidate, token, comparator)) {
                return false
            }
        }
        return true
    }

    private static List<String> tokenizeComparators(String branch) {
        String[] raw = branch.split(/\s+/)
        List<String> tokens = []
        int i = 0
        while (i < raw.length) {
            String part = raw[i]
            if (COMPARATOR_OPERATORS.contains(part) && i + 1 < raw.length && !startsWithOperator(raw[i + 1])) {
                tokens.add(part + raw[i + 1])
                i += 2
            } else {
                tokens.add(part)
                i++
            }
        }
        return tokens
    }

    private static boolean startsWithOperator(String token) {
        if (!token) {
            return false
        }
        char first = token.charAt(0)
        first == ('>' as char) || first == ('<' as char) || first == ('=' as char) ||
                first == ('^' as char) || first == ('~' as char)
    }

    private static boolean isValidVersionToken(String token) {
        token != null && VERSION_PATTERN.matcher(token).matches()
    }

    private static boolean matchesSingleToken(String candidate, String token, VersionComparator comparator) {
        if (token == '*') {
            return true
        }
        Matcher m = COMPARATOR_PATTERN.matcher(token)
        if (m.matches()) {
            String op = m.group(1)
            String target = m.group(2).trim()
            if (target == '*') {
                return true
            }
            if (!isValidVersionToken(target)) {
                return false
            }
            switch (op) {
                case '>=':
                    return comparator.compare(candidate, target) >= 0
                case '>':
                    return comparator.compare(candidate, target) > 0
                case '<=':
                    return comparator.compare(candidate, target) <= 0
                case '<':
                    return comparator.compare(candidate, target) < 0
                case '=':
                case '==':
                    return comparator.compare(candidate, target) == 0
                case '^':
                    return matchesCaret(candidate, target, comparator)
                case '~':
                    return matchesTilde(candidate, target, comparator)
            }
        }
        if (!isValidVersionToken(token)) {
            return false
        }
        return comparator.compare(candidate, token) == 0
    }

    private static boolean matchesInterval(String candidate, boolean lowerInclusive, String lower,
            String upper, boolean upperInclusive, VersionComparator comparator) {
        if (lower && lower != '*') {
            if (!isValidVersionToken(lower)) {
                return false
            }
            int cmp = comparator.compare(candidate, lower)
            if (lowerInclusive ? cmp < 0 : cmp <= 0) {
                return false
            }
        }
        if (upper && upper != '*') {
            if (!isValidVersionToken(upper)) {
                return false
            }
            int cmp = comparator.compare(candidate, upper)
            if (upperInclusive ? cmp > 0 : cmp >= 0) {
                return false
            }
        }
        return true
    }

    private static boolean matchesCaret(String candidate, String base, VersionComparator comparator) {
        if (comparator.compare(candidate, base) < 0) {
            return false
        }
        return comparator.compare(candidate, caretUpperBound(base)) < 0
    }

    private static String caretUpperBound(String base) {
        int[] parts = parseCoreParts(base)
        if (parts[0] > 0) {
            return "${parts[0] + 1}.0.0-0"
        }
        if (parts[1] > 0) {
            return "0.${parts[1] + 1}.0-0"
        }
        return "0.0.${parts[2] + 1}-0"
    }

    private static boolean matchesTilde(String candidate, String base, VersionComparator comparator) {
        if (comparator.compare(candidate, base) < 0) {
            return false
        }
        return comparator.compare(candidate, tildeUpperBound(base)) < 0
    }

    private static String tildeUpperBound(String base) {
        String core = stripSuffixes(base)
        String[] rawParts = core.split(/\./)
        int[] parts = parseCoreParts(base)
        return rawParts.length == 1
                ? "${parts[0] + 1}.0.0-0"
                : "${parts[0]}.${parts[1] + 1}.0-0"
    }

    private static String stripSuffixes(String version) {
        String s = version
        int plus = s.indexOf('+')
        if (plus >= 0) {
            s = s.substring(0, plus)
        }
        int dash = s.indexOf('-')
        if (dash >= 0) {
            s = s.substring(0, dash)
        }
        s
    }

    private static int[] parseCoreParts(String version) {
        String core = stripSuffixes(version)
        String[] tokens = core.split(/\./)
        int[] parts = [0, 0, 0] as int[]
        for (int i = 0; i < Math.min(3, tokens.length); i++) {
            Matcher m = NUMERIC_PART.matcher(tokens[i])
            if (m.find()) {
                parts[i] = Integer.parseInt(m.group(1))
            }
        }
        return parts
    }

    /**
     * Returns true if rightVersion is greater than leftVersion.
     */
    static boolean isVersionGreaterThan(String leftVersion, String rightVersion) {
        if (leftVersion == rightVersion) {
            return false
        }
        return new VersionComparator().compare(leftVersion, rightVersion) < 0
    }

    /**
     * Returns the upper version bound of a range expression, or {@code *} when unbounded.
     */
    static String getUpperVersion(String pluginVersion) {
        extractBounds(pluginVersion).upper
    }

    /**
     * Returns the lower version bound of a range expression.
     */
    static String getLowerVersion(String pluginVersion) {
        extractBounds(pluginVersion).lower
    }

    private static Bounds extractBounds(String pluginVersion) {
        if (!pluginVersion) {
            return Bounds.UNBOUNDED
        }
        String trimmed = pluginVersion.trim()
        if (!trimmed || trimmed == '*') {
            return Bounds.UNBOUNDED
        }
        VersionComparator comparator = new VersionComparator()
        String[] branches = trimmed.split(/\s*\|\|\s*/)
        String unionLower = null
        String unionUpper = null
        for (String branch : branches) {
            String expr = branch.trim()
            if (!expr) {
                continue
            }
            Bounds branchBounds = extractBranchBounds(expr, comparator)
            if (branchBounds == null) {
                continue
            }
            unionLower = unionLower == null ? branchBounds.lower : minLower(unionLower, branchBounds.lower, comparator)
            unionUpper = unionUpper == null ? branchBounds.upper : maxUpper(unionUpper, branchBounds.upper, comparator)
        }
        if (unionLower == null || unionUpper == null) {
            return Bounds.UNBOUNDED
        }
        new Bounds(unionLower, unionUpper)
    }

    private static Bounds extractBranchBounds(String branch, VersionComparator comparator) {
        if (branch == '*') {
            return Bounds.UNBOUNDED
        }
        Matcher interval = INTERVAL_PATTERN.matcher(branch)
        if (interval.matches()) {
            boolean lowerInclusive = interval.group(1) == '['
            String lower = interval.group(2).trim()
            String upper = interval.group(3).trim()
            boolean upperInclusive = interval.group(4) == ']'
            if (lower && lower != '*' && !isValidVersionToken(lower)) {
                return null
            }
            if (upper && upper != '*' && !isValidVersionToken(upper)) {
                return null
            }
            String resolvedLower = lower ?: '*'
            String resolvedUpper = upper ?: '*'
            if (isEmptyRange(resolvedLower, lowerInclusive, resolvedUpper, upperInclusive, comparator)) {
                return null
            }
            return new Bounds(resolvedLower, resolvedUpper)
        }
        Matcher legacy = LEGACY_RANGE_PATTERN.matcher(branch)
        if (legacy.matches()) {
            String lower = legacy.group(1).trim()
            String upper = legacy.group(2).trim()
            if (isEmptyRange(lower, true, upper, true, comparator)) {
                return null
            }
            return new Bounds(lower, upper)
        }
        List<String> tokens = tokenizeComparators(branch)
        if (tokens.isEmpty()) {
            return null
        }
        Bound lower = Bound.UNBOUNDED
        Bound upper = Bound.UNBOUNDED
        for (String token : tokens) {
            if (token == '*') {
                continue
            }
            Matcher m = COMPARATOR_PATTERN.matcher(token)
            if (m.matches()) {
                String op = m.group(1)
                String target = m.group(2).trim()
                if (target == '*') {
                    continue
                }
                if (!isValidVersionToken(target)) {
                    return null
                }
                switch (op) {
                    case '>=':
                        lower = maxLowerBound(lower, new Bound(target, true), comparator)
                        break
                    case '>':
                        lower = maxLowerBound(lower, new Bound(target, false), comparator)
                        break
                    case '<=':
                        upper = minUpperBound(upper, new Bound(target, true), comparator)
                        break
                    case '<':
                        upper = minUpperBound(upper, new Bound(target, false), comparator)
                        break
                    case '=':
                    case '==':
                        lower = maxLowerBound(lower, new Bound(target, true), comparator)
                        upper = minUpperBound(upper, new Bound(target, true), comparator)
                        break
                    case '^':
                        lower = maxLowerBound(lower, new Bound(target, true), comparator)
                        upper = minUpperBound(upper, new Bound(caretUpperBound(target), false), comparator)
                        break
                    case '~':
                        lower = maxLowerBound(lower, new Bound(target, true), comparator)
                        upper = minUpperBound(upper, new Bound(tildeUpperBound(target), false), comparator)
                        break
                }
            } else {
                if (!isValidVersionToken(token)) {
                    return null
                }
                lower = maxLowerBound(lower, new Bound(token, true), comparator)
                upper = minUpperBound(upper, new Bound(token, true), comparator)
            }
        }
        if (isEmptyRange(lower.version, lower.inclusive, upper.version, upper.inclusive, comparator)) {
            return null
        }
        new Bounds(lower.version, upper.version)
    }

    private static boolean isEmptyRange(String lower, boolean lowerInclusive,
            String upper, boolean upperInclusive, VersionComparator comparator) {
        if (lower == '*' || upper == '*') {
            return false
        }
        int cmp = comparator.compare(lower, upper)
        cmp > 0 || (cmp == 0 && !(lowerInclusive && upperInclusive))
    }

    private static String minLower(String a, String b, VersionComparator comparator) {
        if (a == '*' || b == '*') {
            return '*'
        }
        comparator.compare(a, b) <= 0 ? a : b
    }

    private static Bound maxLowerBound(Bound current, Bound candidate, VersionComparator comparator) {
        if (current.version == '*') {
            return candidate
        }
        int cmp = comparator.compare(candidate.version, current.version)
        if (cmp > 0) {
            return candidate
        }
        if (cmp == 0) {
            return new Bound(current.version, current.inclusive && candidate.inclusive)
        }
        current
    }

    private static Bound minUpperBound(Bound current, Bound candidate, VersionComparator comparator) {
        if (current.version == '*') {
            return candidate
        }
        int cmp = comparator.compare(candidate.version, current.version)
        if (cmp < 0) {
            return candidate
        }
        if (cmp == 0) {
            return new Bound(current.version, current.inclusive && candidate.inclusive)
        }
        current
    }

    private static String maxUpper(String a, String b, VersionComparator comparator) {
        if (a == '*' || b == '*') {
            return '*'
        }
        comparator.compare(a, b) >= 0 ? a : b
    }

    @CompileStatic
    private static final class Bound {
        static final Bound UNBOUNDED = new Bound('*', true)
        final String version
        final boolean inclusive

        Bound(String version, boolean inclusive) {
            this.version = version
            this.inclusive = inclusive
        }
    }

    @CompileStatic
    private static final class Bounds {
        static final Bounds UNBOUNDED = new Bounds('*', '*')
        final String lower
        final String upper

        Bounds(String lower, String upper) {
            this.lower = lower
            this.upper = upper
        }
    }

    static boolean supportsAtLeastVersion(String pluginVersion, String requiredVersion) {
        String lowerVersion = getLowerVersion(pluginVersion)
        lowerVersion != '*' && isValidVersion(lowerVersion, ">=${requiredVersion}")
    }
}
