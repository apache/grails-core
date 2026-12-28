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

import java.util.Locale;

import jakarta.annotation.Nullable;

/**
 * One reading of one HQL string: the positions of the {@code select} and {@code from} of the query itself, its
 * select clause, how many projections it has, the entity it queries and that entity's alias. The text is lowercased
 * once and scanned once, by {@link SqlText}; everything here is derived from those positions, including the
 * normalized form that gives an unaliased query the alias {@code e} and the result type the normalized query has.
 * Nothing is read twice.
 *
 * @since 8.0.1
 */
final class HqlText {

    private static final String SELECT = HqlKeyword.SELECT.text();
    private static final String FROM = HqlKeyword.FROM.text();
    private static final String DISTINCT = HqlKeyword.DISTINCT.text();
    private static final String ALL = HqlKeyword.ALL.text();
    private static final String AS = HqlKeyword.AS.text();
    private static final String NEW = HqlKeyword.NEW.text();
    private static final String SYNTHETIC_ALIAS = "e";

    private final String text;
    private final int selectIndex;
    private final int fromIndex;
    private final int projectionCount;
    /** The select clause in lower case without a leading {@code distinct} or {@code all}, or {@code null} without a select. */
    private final @Nullable String selectClauseLower;
    private final @Nullable String rootAlias;
    private final String normalized;
    /** The select clause the normalized query has, in lower case, and the alias of its root. */
    private final @Nullable String normalizedClause;
    private final @Nullable String normalizedRootAlias;
    private final @Nullable String groupedEntityName;

    private HqlText(String hql) {
        text = hql.trim();
        String lower = lowerCaseKeepingLength(text);
        SqlText scan = SqlText.hql(lower);
        String group = firstQueryGroup(text, scan);
        if (group != null) {
            HqlText first = new HqlText(group);
            groupedEntityName = first.rootEntityName();
            selectIndex = -1;
            fromIndex = -1;
            projectionCount = first.projectionCount;
            selectClauseLower = first.selectClauseLower;
            rootAlias = first.rootAlias;
            normalized = text;
            normalizedClause = first.normalizedClause;
            normalizedRootAlias = first.normalizedRootAlias;
            return;
        }
        groupedEntityName = null;
        selectIndex = findTopLevelSelect(scan, lower);
        fromIndex = scan.indexOfTopLevel(" " + FROM + " ", Math.max(selectIndex, 0));

        // the projections: none without a select or with an empty clause, one, or two or more
        String prefix = "";
        String clauseOriginal = null;
        String clauseLower = null;
        int count = 0;
        if (selectIndex >= 0) {
            int selectStart = scan.skipTrivia(selectIndex + SELECT.length());
            int selectEnd = fromIndex < 0 ? text.length() : fromIndex;
            if (selectStart > selectEnd) {
                selectStart = selectEnd;
            }
            clauseOriginal = text.substring(selectStart, selectEnd).trim();
            clauseLower = lower.substring(selectStart, selectEnd).trim();
            if (!clauseOriginal.isEmpty()) {
                count = scan.countTopLevel(',', selectStart, selectEnd) == 0 ? 1 : 2;
            }
            if (clauseLower.startsWith(DISTINCT + " ")) {
                prefix = DISTINCT + " ";
            } else if (clauseLower.startsWith(ALL + " ")) {
                prefix = ALL + " ";
            }
            clauseOriginal = clauseOriginal.substring(prefix.length()).trim();
            clauseLower = clauseLower.substring(prefix.length()).trim();
        }
        String alias = readRootAlias(lower);

        // the normalized form: an unaliased root gets the alias e, and the projection is qualified with it
        String rewritten = text;
        String rewrittenClause = clauseLower;
        String rewrittenRootAlias = alias;
        if (selectIndex >= 0 && fromIndex >= 0) {
            int afterFrom = fromIndex + FROM.length() + 2;
            int entityEnd = afterFrom;
            while (entityEnd < text.length() && !Character.isWhitespace(text.charAt(entityEnd))) entityEnd++;
            String entityName = text.substring(afterFrom, entityEnd);
            if (!entityName.isEmpty() && !hasUserAlias(entityEnd)) {
                String adjusted = qualify(clauseLower, entityName, clauseOriginal);
                rewritten = text.substring(0, selectIndex) + SELECT + " " + prefix + adjusted + " " +
                        FROM + " " + entityName + " " + SYNTHETIC_ALIAS + text.substring(entityEnd);
                rewrittenClause = lowerCaseKeepingLength(adjusted);
                rewrittenRootAlias = SYNTHETIC_ALIAS;
            }
        }
        projectionCount = count;
        selectClauseLower = clauseLower;
        rootAlias = alias;
        normalized = rewritten;
        normalizedClause = rewrittenClause;
        normalizedRootAlias = rewrittenRootAlias;
    }

    /**
     * Read the first operand for result typing only. A WITH definition has its own parenthesized query,
     * which must be skipped before looking for the root group. Keep all operands and modifiers for execution.
     */
    private static @Nullable String firstQueryGroup(String text, SqlText scan) {
        int start = scan.skipTrivia(0);
        if (text.regionMatches(true, start, "with", 0, 4) && start + 4 < text.length() &&
                !Character.isJavaIdentifierPart(text.charAt(start + 4))) {
            start += 4;
            do {
                int open = scan.nextOpeningParen(start);
                int close = scan.closingParen(open);
                if (close < 0) {
                    return null;
                }
                start = scan.skipTrivia(close + 1);
                if (start >= text.length() || text.charAt(start) != ',') {
                    break;
                }
                start++;
            } while (start < text.length());
        }
        int close = scan.closingParen(start);
        if (close < 0) {
            return null;
        }
        // Unwrap nested groups iteratively, including comments between the parentheses.
        int inner = scan.skipTrivia(start + 1);
        while (inner < close && text.charAt(inner) == '(') {
            int end = scan.closingParen(inner);
            if (end < 0 || end >= close) {
                break;
            }
            close = end;
            inner = scan.skipTrivia(inner + 1);
        }
        return text.substring(Math.min(inner, close), close);
    }

    /**
     * Locates a top-level {@code select} keyword delimited on both sides so that comments,
     * tabs, line breaks or parentheses after {@code select} are recognized for both leading
     * and trailing {@code select} clauses.
     */
    private static int findTopLevelSelect(SqlText scan, String lower) {
        int from = 0;
        while (from < lower.length()) {
            int candidate = scan.indexOfTopLevel(SELECT, from);
            if (candidate < 0) {
                return -1;
            }
            int after = candidate + SELECT.length();
            if (after < lower.length()) {
                char next = lower.charAt(after);
                if (!Character.isJavaIdentifierPart(next) && next != '.') {
                    return candidate;
                }
            }
            from = after;
        }
        return -1;
    }

    /**
     * Lowercases the text character by character, so that every index of the lowercase text is the same index of
     * the original: {@code String.toLowerCase} can lengthen a text, as it does for the dotted capital I of a
     * literal, and the reader indexes the original with positions found in the lowercase text.
     */
    private static String lowerCaseKeepingLength(String text) {
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            chars[i] = Character.toLowerCase(chars[i]);
        }
        return new String(chars);
    }

    /** Reads the HQL once; {@code null} reads as an empty query. */
    static HqlText of(@Nullable CharSequence hql) {
        return new HqlText(hql == null ? "" : hql.toString());
    }

    /** The HQL as given, trimmed. */
    String text() {
        return text;
    }

    /**
     * The number of top-level projections of the select clause: 0 without an explicit select or with an empty one,
     * 1 for a single projection (a {@code distinct x} or a {@code new map(...)} included), 2 for two or more.
     * Commas inside parentheses, string literals, quoted identifiers and comments do not separate projections.
     */
    int projectionCount() {
        return projectionCount;
    }

    /** The select clause in lower case, without a leading {@code distinct} or {@code all}; {@code null} without a select. */
    @Nullable String singleProjectionClause() {
        return selectClauseLower;
    }

    /** The alias of the entity named first after {@code from}, or {@code null} when it has none. */
    @Nullable String rootAlias() {
        return rootAlias;
    }

    /**
     * The query with the synthetic alias {@code e} given to an unaliased root, so that projection detection works
     * uniformly: {@code select name from Person} becomes {@code select e.name from Person e}, and
     * {@code select Person from Person} becomes {@code select e from Person e}. Only the select and from of the
     * query itself are read, not those of a subquery, and what precedes the select, such as a comment or the
     * {@code with} clause of a common table expression, is kept. A query that already aliases its root, or has no
     * select or from, is returned as it is. A query that starts with a parenthesized group is returned as written:
     * the group is read for the result type, and a later select is left unchanged.
     */
    String normalized() {
        return normalized;
    }

    /**
     * The result type of the normalized query: the entity for a query without a select or one that selects the
     * root alias, {@code null} for a single aggregate so that Hibernate decides, {@code Object} for one other
     * projection and {@code Object[]} for several.
     */
    @Nullable Class<?> target(Class<?> entityClass) {
        // The first operand can select an entity other than the domain that executes the query.
        Class<?> rootType = groupedEntityName == null || entityClass == null ||
                groupedEntityName.equals(entityClass.getSimpleName()) ||
                groupedEntityName.equals(entityClass.getName()) ? entityClass : Object.class;
        return switch (projectionCount) {
            case 0 -> rootType;
            case 1 -> {
                String clause = normalizedClause;
                if (clause != null && (clause.startsWith("count(") || clause.startsWith("sum(") ||
                        clause.startsWith("avg(") || clause.startsWith("min(") || clause.startsWith("max("))) {
                    yield null;
                }
                boolean root = clause == null ||
                        (normalizedRootAlias != null && clause.equals(normalizedRootAlias.toLowerCase(Locale.ROOT)));
                yield root ? rootType : Object.class;
            }
            default -> Object[].class;
        };
    }

    /**
     * Whether the token between {@code from} and {@code to} is an alias and not the keyword of the clause that
     * follows the entity.
     */
    static boolean isClauseAlias(String hql, int from, int to) {
        String token = hql.substring(from, to);
        return !token.isEmpty() && !HqlKeyword.startsClause(token);
    }

    private @Nullable String rootEntityName() {
        if (fromIndex < 0 && !text.regionMatches(true, 0, FROM + " ", 0, FROM.length() + 1)) {
            return groupedEntityName;
        }
        int start = fromIndex < 0 ? FROM.length() + 1 : fromIndex + FROM.length() + 2;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        int end = start;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        return text.substring(start, end);
    }

    /** Whether the root entity ending at {@code entityEnd} is followed by an alias of the user's, with or without {@code as}. */
    private boolean hasUserAlias(int entityEnd) {
        int cur = entityEnd;
        while (cur < text.length() && Character.isWhitespace(text.charAt(cur))) cur++;
        if (cur + AS.length() <= text.length() && text.substring(cur, cur + AS.length()).equalsIgnoreCase(AS)) {
            cur += AS.length();
            while (cur < text.length() && Character.isWhitespace(text.charAt(cur))) cur++;
        }
        int tokenEnd = cur;
        while (tokenEnd < text.length() && !Character.isWhitespace(text.charAt(tokenEnd))) tokenEnd++;
        return isClauseAlias(text, cur, tokenEnd);
    }

    /** The alias of the first entity after {@code from}, read the way GORM reads it for a root alias. */
    private @Nullable String readRootAlias(String lower) {
        int cur;
        if (fromIndex >= 0) {
            cur = fromIndex + FROM.length() + 2;
        } else if (lower.startsWith(FROM + " ")) {
            // a query that starts with from has no space before it for the top-level search to find
            cur = FROM.length() + 1;
        } else {
            return null;
        }
        while (cur < text.length() && Character.isWhitespace(text.charAt(cur))) cur++;
        while (cur < text.length() && !Character.isWhitespace(text.charAt(cur))) cur++;
        while (cur < text.length() && Character.isWhitespace(text.charAt(cur))) cur++;
        if (cur + AS.length() < text.length() &&
                text.substring(cur, cur + AS.length()).equalsIgnoreCase(AS) &&
                Character.isWhitespace(text.charAt(cur + AS.length()))) {
            cur += AS.length();
            while (cur < text.length() && Character.isWhitespace(text.charAt(cur))) cur++;
        }
        int tokenEnd = cur;
        while (tokenEnd < text.length() && !Character.isWhitespace(text.charAt(tokenEnd)) && text.charAt(tokenEnd) != ',') tokenEnd++;
        return isClauseAlias(text, cur, tokenEnd) ? text.substring(cur, tokenEnd) : null;
    }

    /** Qualifies a projection with the synthetic alias: the entity itself becomes {@code e}, a bare property {@code e.property}. */
    private static String qualify(String clauseLower, String entityName, String clauseOriginal) {
        if (clauseLower.equalsIgnoreCase(entityName)) {
            return SYNTHETIC_ALIAS;
        }
        if (!clauseLower.contains("(") && !clauseLower.contains(".") && !clauseLower.startsWith(NEW + " ")) {
            return SYNTHETIC_ALIAS + "." + clauseOriginal;
        }
        return clauseOriginal;
    }
}
