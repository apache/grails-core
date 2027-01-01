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
package org.grails.orm.hibernate.query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;

import jakarta.annotation.Nullable;

/**
 * Immutable lexical plan for power-of-2 padded scalar expansion of eligible named {@code IN (:param)}
 * and {@code IN :param} clauses in HQL queries.
 *
 * <p>In Hibernate 7, {@code SqmInterpretationsKey.isCacheable()} returns {@code false} whenever any
 * multi-valued parameter binding is present ({@code setParameterList}), bypassing the native
 * {@code QueryInterpretationCache} for {@code SelectQueryPlan} and forcing full SQM-to-SQL compilation
 * on every call. Rewriting small, non-empty, non-null scalar {@code IN} lists to a bounded power-of-2
 * number of scalar named parameters ({@code 1, 2, 4, 8, 16, 32, 64}, repeating the last element) lets
 * Hibernate 7 cache and reuse at most 7 query plans per HQL string natively.</p>
 *
 * <p>Instances hold only immutable {@link String} and primitive state — never entity, class, or session
 * references — so they are safe to cache on {@link HqlText}.</p>
 */
final class HqlInClausePlan {

    static final int MAX_PADDED_IN_SIZE = 64;
    static final int MAX_TOTAL_PARAMETERS = 512;
    private static final int BUCKET_COUNT = 7; // 1, 2, 4, 8, 16, 32, 64
    private static final String DEFAULT_PREFIX = "__gorm_in_";
    private static final int PRECOMPUTED_PARAM_SLOTS = 4;

    private static final String[][] DEFAULT_SLOT_NAMES = new String[PRECOMPUTED_PARAM_SLOTS][MAX_PADDED_IN_SIZE];
    private static final String[][] DEFAULT_PLACEHOLDER_LISTS = new String[PRECOMPUTED_PARAM_SLOTS][BUCKET_COUNT];

    private static final Set<String> NON_FUNCTION_PREFIX_KEYWORDS = Set.of(
            "where", "and", "or", "not", "having", "when", "then", "else", "on", "select", "case"
    );

    static {
        for (int p = 0; p < PRECOMPUTED_PARAM_SLOTS; p++) {
            for (int s = 0; s < MAX_PADDED_IN_SIZE; s++) {
                DEFAULT_SLOT_NAMES[p][s] = DEFAULT_PREFIX + p + "_" + s;
            }
            for (int b = 0; b < BUCKET_COUNT; b++) {
                int count = 1 << b;
                DEFAULT_PLACEHOLDER_LISTS[p][b] = buildPlaceholderList(DEFAULT_PREFIX, p, count);
            }
        }
    }

    static final HqlInClausePlan EMPTY = new HqlInClausePlan(
            "", new Occurrence[0], new String[0], false);

    record Occurrence(String paramName, int paramIndex, int replaceStart, int replaceEnd) {}

    record Expansion(String hql, QueryParameters parameters) {}

    private final String baseHql;
    private final Occurrence[] occurrences;
    private final String[] eligibleParamNames;
    private final boolean hasDefaultPrefixCollision;
    private final @Nullable AtomicReferenceArray<String> singleParamBuckets;

    private HqlInClausePlan(
            String baseHql,
            Occurrence[] occurrences,
            String[] eligibleParamNames,
            boolean hasDefaultPrefixCollision) {
        this.baseHql = baseHql;
        this.occurrences = occurrences;
        this.eligibleParamNames = eligibleParamNames;
        this.hasDefaultPrefixCollision = hasDefaultPrefixCollision;
        this.singleParamBuckets = (eligibleParamNames.length == 1 && !hasDefaultPrefixCollision) ?
                new AtomicReferenceArray<>(BUCKET_COUNT) :
                null;
    }

    boolean isEmpty() {
        return occurrences.length == 0;
    }

    /**
     * Scans an HQL string once using {@link SqlText} (ignoring string literals, quoted identifiers,
     * and block comments) and records all named parameters that appear exclusively in eligible
     * {@code IN (:name)} or {@code IN :name} contexts.
     */
    static HqlInClausePlan analyze(String hql) {
        // Conservatively skip expansion when the HQL contains backslashes so Java-style escaped literals
        // (e.g. j'a\' in (:ids) b' or "a\"...") can never be misclassified by SqlText.
        if (hql == null || hql.indexOf(':') < 0 || hql.indexOf('\\') >= 0) {
            return EMPTY;
        }
        SqlText scan = SqlText.hql(hql);
        int len = scan.length();
        List<RawOccurrence> candidates = null;
        Set<String> disqualified = null;
        boolean defaultPrefixCollision = false;

        for (int i = 0; i < len; i++) {
            if (!scan.isPlain(i) || hql.charAt(i) != ':') {
                continue;
            }
            // Skip PostgreSQL-style :: cast operators
            if (i + 1 < len && scan.isPlain(i + 1) && hql.charAt(i + 1) == ':') {
                i++;
                continue;
            }
            if (i > 0 && scan.isPlain(i - 1) && hql.charAt(i - 1) == ':') {
                continue;
            }

            int nameStart = i + 1;
            if (nameStart >= len) {
                continue;
            }
            // Hibernate accepts whitespace or block comments between ':' and the parameter name
            // (e.g. ': ids', ':/*c*/ids') as well as quoted identifiers. Conservatively skip expansion
            // so we never miss a parameter occurrence and leave it unbound.
            if (!scan.isPlain(nameStart) || Character.isWhitespace(hql.charAt(nameStart))) {
                return EMPTY;
            }
            if (!isParamStart(hql.charAt(nameStart))) {
                continue;
            }
            int nameEnd = nameStart + 1;
            while (nameEnd < len && scan.isPlain(nameEnd) && isParamPart(hql.charAt(nameEnd))) {
                nameEnd++;
            }

            int colonIdx = i;
            i = nameEnd - 1;
            String paramName = hql.substring(nameStart, nameEnd);
            if (!defaultPrefixCollision && paramName.startsWith(DEFAULT_PREFIX)) {
                defaultPrefixCollision = true;
            }
            if (disqualified != null && disqualified.contains(paramName)) {
                continue;
            }

            int beforeColon = prevTokenChar(hql, scan, colonIdx);
            int afterName = nextTokenChar(hql, scan, nameEnd);

            // Form A: IN ( :name )
            if (beforeColon >= 0 && scan.isPlain(beforeColon) && hql.charAt(beforeColon) == '(' &&
                    afterName >= 0 && scan.isPlain(afterName) && hql.charAt(afterName) == ')' &&
                    scan.depthAt(beforeColon) == scan.depthAt(afterName)) {
                int inStart = findPrecedingInKeyword(hql, scan, beforeColon);
                if (inStart >= 0 && isValidInContext(hql, scan, inStart)) {
                    if (candidates == null) {
                        candidates = new ArrayList<>(2);
                    }
                    candidates.add(new RawOccurrence(paramName, beforeColon, afterName + 1));
                    continue;
                }
            } else {
                // Form B: IN :name
                int inStart = findPrecedingInKeyword(hql, scan, colonIdx);
                if (inStart >= 0 && isValidInContext(hql, scan, inStart) &&
                        isSafeAfterBareInParam(hql, scan, afterName)) {
                    if (candidates == null) {
                        candidates = new ArrayList<>(2);
                    }
                    candidates.add(new RawOccurrence(paramName, colonIdx, nameEnd));
                    continue;
                }
            }

            if (disqualified == null) {
                disqualified = new HashSet<>(4);
            }
            disqualified.add(paramName);
        }

        if (candidates == null || candidates.isEmpty()) {
            return EMPTY;
        }

        Map<String, Integer> paramIndexByName = new LinkedHashMap<>();
        List<Occurrence> finalOccurrences = new ArrayList<>(candidates.size());
        for (RawOccurrence raw : candidates) {
            if (disqualified != null && disqualified.contains(raw.paramName)) {
                continue;
            }
            int paramIdx = paramIndexByName.computeIfAbsent(raw.paramName, k -> paramIndexByName.size());
            finalOccurrences.add(new Occurrence(raw.paramName, paramIdx, raw.replaceStart, raw.replaceEnd));
        }

        if (finalOccurrences.isEmpty()) {
            return EMPTY;
        }

        String[] eligibleNames = paramIndexByName.keySet().toArray(new String[0]);
        return new HqlInClausePlan(
                hql,
                finalOccurrences.toArray(new Occurrence[0]),
                eligibleNames,
                defaultPrefixCollision
        );
    }

    /**
     * Expands eligible multi-valued named parameters into power-of-2 padded scalar slots,
     * or returns {@code null} when no parameter qualifies for expansion.
     */
    @Nullable Expansion expand(QueryParameters parameters) {
        if (isEmpty() || !parameters.hasNamed()) {
            return null;
        }
        Map<String, Object> named = parameters.named();

        if (eligibleParamNames.length == 1) {
            return expandSingleEligibleParam(parameters, named);
        }
        return expandMultipleEligibleParams(parameters, named);
    }

    private @Nullable Expansion expandSingleEligibleParam(
            QueryParameters parameters, Map<String, Object> named) {
        String paramName = eligibleParamNames[0];
        if (HqlQueryMethods.INTERNAL_SETTINGS.contains(paramName)) {
            return null;
        }
        Object rawValue = named.get(paramName);
        Object[] elements = extractEligibleElements(rawValue);
        if (elements == null) {
            return null;
        }
        if (named.size() > 1 && hasUnexpandedMultiValuedBinding(named, paramName)) {
            return null;
        }

        int size = elements.length;
        int paddedSize = nextPowerOfTwo(size);
        long totalStatementBindings = (long) occurrences.length * paddedSize +
                (named.size() - 1L) +
                parameters.positional().size();
        if (totalStatementBindings > MAX_TOTAL_PARAMETERS) {
            return null;
        }
        int bucket = Integer.numberOfTrailingZeros(paddedSize);

        boolean needsCustomPrefix = hasDefaultPrefixCollision || hasKeyWithPrefix(named, DEFAULT_PREFIX);
        String prefix = needsCustomPrefix ? findCollisionFreePrefix(named) : DEFAULT_PREFIX;

        String expandedHql;
        if (!needsCustomPrefix && singleParamBuckets != null) {
            expandedHql = singleParamBuckets.get(bucket);
            if (expandedHql == null) {
                expandedHql = buildSingleParamHql(DEFAULT_PLACEHOLDER_LISTS[0][bucket]);
                if (!singleParamBuckets.compareAndSet(bucket, null, expandedHql)) {
                    expandedHql = singleParamBuckets.get(bucket);
                }
            }
        } else {
            String placeholderList = !needsCustomPrefix ?
                    DEFAULT_PLACEHOLDER_LISTS[0][bucket] :
                    buildPlaceholderList(prefix, 0, paddedSize);
            expandedHql = buildSingleParamHql(placeholderList);
        }

        // Ultra-fast single-slot single-parameter path: avoid HashMap entirely
        if (paddedSize == 1 && named.size() == 1) {
            String slotName = !needsCustomPrefix ? DEFAULT_SLOT_NAMES[0][0] : (prefix + "0_0");
            return new Expansion(expandedHql, QueryParameters.ofOwned(
                    Collections.singletonMap(slotName, elements[0]), parameters.positional()));
        }

        Map<String, Object> expandedNamed = HashMap.newHashMap(named.size() - 1 + paddedSize);
        if (named.size() > 1) {
            named.forEach((key, value) -> {
                if (!paramName.equals(key)) {
                    expandedNamed.put(key, value);
                }
            });
        }
        populateSlots(expandedNamed, prefix, !needsCustomPrefix, 0, elements, paddedSize);
        return new Expansion(expandedHql, QueryParameters.ofOwned(expandedNamed, parameters.positional()));
    }

    private @Nullable Expansion expandMultipleEligibleParams(
            QueryParameters parameters, Map<String, Object> named) {
        int count = eligibleParamNames.length;
        Object[][] extracted = new Object[count][];
        int[] paddedSizes = new int[count];
        int expandedCount = 0;
        int totalAddedSlots = 0;

        for (int p = 0; p < count; p++) {
            String paramName = eligibleParamNames[p];
            if (HqlQueryMethods.INTERNAL_SETTINGS.contains(paramName)) {
                continue;
            }
            Object rawValue = named.get(paramName);
            Object[] elements = extractEligibleElements(rawValue);
            if (elements != null) {
                extracted[p] = elements;
                int padded = nextPowerOfTwo(elements.length);
                paddedSizes[p] = padded;
                expandedCount++;
                totalAddedSlots += padded;
            } else if (isMultiValuedBinding(rawValue)) {
                // Another multi-valued parameter stays bound via setParameterList, so Hibernate
                // will bypass SelectQueryPlan caching regardless; keep original HQL untouched.
                return null;
            }
        }

        if (expandedCount == 0) {
            return null;
        }
        if (named.size() > expandedCount && hasUnexpandedMultiValuedBinding(named, extracted)) {
            return null;
        }

        long totalStatementBindings = (named.size() - (long) expandedCount) + parameters.positional().size();
        for (Occurrence occ : occurrences) {
            if (extracted[occ.paramIndex] != null) {
                totalStatementBindings += paddedSizes[occ.paramIndex];
            }
        }
        if (totalStatementBindings > MAX_TOTAL_PARAMETERS) {
            return null;
        }

        boolean useDefaultPrefix = !hasDefaultPrefixCollision && !hasKeyWithPrefix(named, DEFAULT_PREFIX);
        String prefix = useDefaultPrefix ? DEFAULT_PREFIX : findCollisionFreePrefix(named);

        StringBuilder sb = new StringBuilder(baseHql.length() + totalAddedSlots * 16);
        int cursor = 0;
        for (Occurrence occ : occurrences) {
            if (extracted[occ.paramIndex] == null) {
                continue;
            }
            sb.append(baseHql, cursor, occ.replaceStart);
            int padded = paddedSizes[occ.paramIndex];
            if (useDefaultPrefix && occ.paramIndex < PRECOMPUTED_PARAM_SLOTS) {
                sb.append(DEFAULT_PLACEHOLDER_LISTS[occ.paramIndex][Integer.numberOfTrailingZeros(padded)]);
            } else {
                appendPlaceholderList(sb, prefix, occ.paramIndex, padded);
            }
            cursor = occ.replaceEnd;
        }
        sb.append(baseHql, cursor, baseHql.length());

        Map<String, Object> expandedNamed = HashMap.newHashMap(named.size() - expandedCount + totalAddedSlots);
        named.forEach((key, value) -> {
            if (!isExpandedParam(key, extracted)) {
                expandedNamed.put(key, value);
            }
        });
        for (int p = 0; p < count; p++) {
            if (extracted[p] != null) {
                populateSlots(expandedNamed, prefix, useDefaultPrefix, p, extracted[p], paddedSizes[p]);
            }
        }

        return new Expansion(sb.toString(), QueryParameters.ofOwned(expandedNamed, parameters.positional()));
    }

    private boolean isExpandedParam(String key, Object[][] extracted) {
        for (int p = 0; p < eligibleParamNames.length; p++) {
            if (extracted[p] != null && eligibleParamNames[p].equals(key)) {
                return true;
            }
        }
        return false;
    }

    private String buildSingleParamHql(String placeholderList) {
        StringBuilder sb = new StringBuilder(baseHql.length() + placeholderList.length() * occurrences.length);
        int cursor = 0;
        for (Occurrence occ : occurrences) {
            sb.append(baseHql, cursor, occ.replaceStart);
            sb.append(placeholderList);
            cursor = occ.replaceEnd;
        }
        sb.append(baseHql, cursor, baseHql.length());
        return sb.toString();
    }

    private static void populateSlots(
            Map<String, Object> target,
            String prefix,
            boolean useDefaultPrefix,
            int paramIndex,
            Object[] elements,
            int paddedSize) {
        int size = elements.length;
        Object lastElement = elements[size - 1];
        if (useDefaultPrefix && paramIndex < PRECOMPUTED_PARAM_SLOTS) {
            String[] slotNames = DEFAULT_SLOT_NAMES[paramIndex];
            for (int j = 0; j < size; j++) {
                target.put(slotNames[j], elements[j]);
            }
            for (int j = size; j < paddedSize; j++) {
                target.put(slotNames[j], lastElement);
            }
        } else {
            String slotPrefix = prefix + paramIndex + "_";
            for (int j = 0; j < size; j++) {
                target.put(slotPrefix + j, elements[j]);
            }
            for (int j = size; j < paddedSize; j++) {
                target.put(slotPrefix + j, lastElement);
            }
        }
    }

    /**
     * Validates a candidate multi-valued parameter value and returns its elements as an array,
     * or {@code null} if it is not eligible for padded scalar expansion (null value, scalar value,
     * primitive array such as {@code byte[]}, empty, larger than {@link #MAX_PADDED_IN_SIZE},
     * contains a {@code null} element, or contains a nested collection/array tuple element).
     */
    private static @Nullable Object[] extractEligibleElements(@Nullable Object rawValue) {
        if (rawValue instanceof Collection<?> coll) {
            int size = coll.size();
            if (size == 0 || size > MAX_PADDED_IN_SIZE) {
                return null;
            }
            Object[] elements = new Object[size];
            if (coll instanceof List<?> list && coll instanceof RandomAccess) {
                for (int i = 0; i < size; i++) {
                    Object elem = list.get(i);
                    if (!isEligibleElement(elem)) {
                        return null;
                    }
                    elements[i] = elem;
                }
            } else {
                int i = 0;
                for (Object elem : coll) {
                    if (i >= size || !isEligibleElement(elem)) {
                        return null;
                    }
                    elements[i++] = elem;
                }
                if (i != size) {
                    return null;
                }
            }
            return elements;
        }
        if (rawValue instanceof Object[] arr) {
            int size = arr.length;
            if (size == 0 || size > MAX_PADDED_IN_SIZE) {
                return null;
            }
            for (int i = 0; i < size; i++) {
                if (!isEligibleElement(arr[i])) {
                    return null;
                }
            }
            return arr;
        }
        return null;
    }

    private static boolean isEligibleElement(@Nullable Object elem) {
        return elem != null && !(elem instanceof Collection<?>) && !elem.getClass().isArray();
    }

    static int nextPowerOfTwo(int size) {
        int highest = Integer.highestOneBit(size);
        return highest == size ? size : highest << 1;
    }

    private static boolean hasKeyWithPrefix(Map<String, Object> named, String prefix) {
        for (String key : named.keySet()) {
            if (key != null && key.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private String findCollisionFreePrefix(Map<String, Object> named) {
        int suffix = 1;
        while (true) {
            String candidate = "__gorm_in_" + suffix + "_";
            if (!baseHql.contains(candidate) && !hasKeyWithPrefix(named, candidate)) {
                return candidate;
            }
            suffix++;
        }
    }

    private static String buildPlaceholderList(String prefix, int paramIndex, int count) {
        StringBuilder sb = new StringBuilder(count * (prefix.length() + 6) + 2);
        appendPlaceholderList(sb, prefix, paramIndex, count);
        return sb.toString();
    }

    private static void appendPlaceholderList(StringBuilder sb, String prefix, int paramIndex, int count) {
        sb.append('(');
        for (int j = 0; j < count; j++) {
            if (j > 0) {
                sb.append(", ");
            }
            sb.append(':').append(prefix).append(paramIndex).append('_').append(j);
        }
        sb.append(')');
    }

    // ─── Lexical helpers ─────────────────────────────────────────────────────

    private static int prevTokenChar(String hql, SqlText scan, int beforePos) {
        int p = beforePos - 1;
        while (p >= 0 && (scan.isComment(p) || (scan.isPlain(p) && Character.isWhitespace(hql.charAt(p))))) {
            p--;
        }
        return p;
    }

    private static int nextTokenChar(String hql, SqlText scan, int fromPos) {
        int len = scan.length();
        int p = fromPos;
        while (p < len && (scan.isComment(p) || (scan.isPlain(p) && Character.isWhitespace(hql.charAt(p))))) {
            p++;
        }
        return p < len ? p : -1;
    }

    private static int findPrecedingInKeyword(String hql, SqlText scan, int beforePos) {
        int end = prevTokenChar(hql, scan, beforePos);
        if (end < 1 || !scan.isPlain(end) || !scan.isPlain(end - 1)) {
            return -1;
        }
        if (!hql.regionMatches(true, end - 1, "in", 0, 2)) {
            return -1;
        }
        int inStart = end - 1;
        if (inStart == 0) {
            return -1;
        }
        char prev = hql.charAt(inStart - 1);
        if (scan.isPlain(inStart - 1) && (isParamPart(prev) || prev == '.')) {
            return -1;
        }
        return inStart;
    }

    private static boolean isValidInContext(String hql, SqlText scan, int inStart) {
        // Reject `position(expr in :param)` where `in` is a keyword inside `position(...)`
        int inDepth = scan.depthAt(inStart);
        if (inDepth > 0 && isInsidePositionFunction(hql, scan, inStart, inDepth)) {
            return false;
        }

        // Inspect the left-hand side immediately before `IN` (or `NOT IN`)
        int lhsEnd = prevTokenChar(hql, scan, inStart);
        if (lhsEnd < 0) {
            return false;
        }
        if (isStandaloneKeywordEndingAt(hql, scan, lhsEnd, "not")) {
            lhsEnd = prevTokenChar(hql, scan, lhsEnd - 2);
            if (lhsEnd < 0) {
                return false;
            }
        }

        if (scan.isPlain(lhsEnd)) {
            char c = hql.charAt(lhsEnd);
            if (c == ',' || c == '(') {
                return false;
            }
            // Reject tuple LHS such as `(a.firstName, a.lastName) in (:pairs)` while allowing
            // scalar function calls such as `coalesce(a.x, a.y) in (:vals)` and `(a.id) in (:ids)`.
            if (c == ')' && isTupleParenthesizedExpression(hql, scan, lhsEnd)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInsidePositionFunction(String hql, SqlText scan, int inStart, int inDepth) {
        for (int p = inStart - 1; p >= 0; p--) {
            if (scan.isPlain(p) && scan.depthAt(p) == inDepth && hql.charAt(p) == '(') {
                int wordEnd = prevTokenChar(hql, scan, p);
                return isStandaloneKeywordEndingAt(hql, scan, wordEnd, "position");
            }
        }
        return false;
    }

    private static boolean isTupleParenthesizedExpression(String hql, SqlText scan, int closeParenIdx) {
        int parenDepth = scan.depthAt(closeParenIdx);
        boolean hasTopLevelComma = false;
        int openParenIdx = -1;
        for (int p = closeParenIdx - 1; p >= 0; p--) {
            if (!scan.isPlain(p) || scan.depthAt(p) != parenDepth) {
                continue;
            }
            char c = hql.charAt(p);
            if (c == ',') {
                hasTopLevelComma = true;
            } else if (c == '(') {
                openParenIdx = p;
                break;
            }
        }
        if (openParenIdx < 0 || !hasTopLevelComma) {
            return false;
        }
        int beforeOpen = prevTokenChar(hql, scan, openParenIdx);
        if (beforeOpen < 0 || !scan.isPlain(beforeOpen) || !isParamPart(hql.charAt(beforeOpen))) {
            return true;
        }
        // An identifier immediately before `(` could be a clause keyword (`where (a, b)`) or a function (`coalesce(a, b)`)
        int wordStart = beforeOpen;
        while (wordStart > 0 && scan.isPlain(wordStart - 1) && isParamPart(hql.charAt(wordStart - 1))) {
            wordStart--;
        }
        String word = hql.substring(wordStart, beforeOpen + 1).toLowerCase(Locale.ROOT);
        return NON_FUNCTION_PREFIX_KEYWORDS.contains(word);
    }

    private static boolean isStandaloneKeywordEndingAt(String hql, SqlText scan, int endIdx, String keyword) {
        int kwLen = keyword.length();
        int startIdx = endIdx - kwLen + 1;
        if (startIdx < 0) {
            return false;
        }
        for (int p = startIdx; p <= endIdx; p++) {
            if (!scan.isPlain(p)) {
                return false;
            }
        }
        if (!hql.regionMatches(true, startIdx, keyword, 0, kwLen)) {
            return false;
        }
        if (startIdx == 0) {
            return true;
        }
        char prev = hql.charAt(startIdx - 1);
        return !scan.isPlain(startIdx - 1) || (!isParamPart(prev) && prev != '.');
    }

    private static boolean isSafeAfterBareInParam(String hql, SqlText scan, int afterName) {
        if (afterName < 0) {
            return true;
        }
        if (!scan.isPlain(afterName)) {
            return false;
        }
        char next = hql.charAt(afterName);
        return next == ')' || Character.isLetter(next);
    }

    private static boolean isParamStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isParamPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isMultiValuedBinding(@Nullable Object value) {
        return value instanceof Collection<?> || value instanceof Object[];
    }

    private static boolean hasUnexpandedMultiValuedBinding(Map<String, Object> named, String expandedParam) {
        for (Map.Entry<String, Object> entry : named.entrySet()) {
            String key = entry.getKey();
            if (!expandedParam.equals(key) &&
                    !HqlQueryMethods.INTERNAL_SETTINGS.contains(key) &&
                    isMultiValuedBinding(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasUnexpandedMultiValuedBinding(Map<String, Object> named, Object[][] extracted) {
        for (Map.Entry<String, Object> entry : named.entrySet()) {
            String key = entry.getKey();
            if (HqlQueryMethods.INTERNAL_SETTINGS.contains(key) || !isMultiValuedBinding(entry.getValue())) {
                continue;
            }
            boolean expanded = false;
            for (int p = 0; p < eligibleParamNames.length; p++) {
                if (extracted[p] != null && eligibleParamNames[p].equals(key)) {
                    expanded = true;
                    break;
                }
            }
            if (!expanded) {
                return true;
            }
        }
        return false;
    }

    private record RawOccurrence(String paramName, int replaceStart, int replaceEnd) {}
}
