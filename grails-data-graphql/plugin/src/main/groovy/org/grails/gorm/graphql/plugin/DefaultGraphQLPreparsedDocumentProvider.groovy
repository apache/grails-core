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

package org.grails.gorm.graphql.plugin

import graphql.ExecutionInput
import graphql.GraphQLContext
import graphql.ParseAndValidate
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.execution.preparsed.PreparsedDocumentProvider
import graphql.introspection.GoodFaithIntrospection
import graphql.parser.ParserOptions
import graphql.validation.QueryComplexityLimits
import groovy.transform.CompileStatic

import java.util.concurrent.CompletableFuture
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Function

/**
 * Keeps the most recently used GraphQL documents parsed and validated, so that a document a client sends again is
 * executed without being parsed and validated again. The errors of a document that is not valid are kept as well.
 *
 * <p>A document is found by its text and the locale of the execution, which its error messages are written in. An
 * execution whose {@link GraphQLContext} sets parser options, query complexity limits or validation rules of its own
 * is always parsed and validated under them, and what comes of it is not kept.</p>
 *
 * <p>The memory in use is bounded by the number of documents kept and by the length of their text, at an average of
 * 4,096 characters for each. The least recently used documents make room for a new one.</p>
 *
 * <p>Whether a document is valid depends on the schema, so an instance serves the {@link graphql.GraphQL} of one schema
 * only. It is safe for use by concurrent executions.</p>
 *
 * @since 10.0
 */
@CompileStatic
class DefaultGraphQLPreparsedDocumentProvider implements PreparsedDocumentProvider {

    /**
     * The number of documents kept by default
     */
    static final int DEFAULT_MAX_SIZE = 1024

    private static final int AVERAGE_MAX_LENGTH = 4096

    /** What an execution can set in its context to be parsed or validated differently from the others. */
    private static final Object[] EXECUTION_RULES = [
        ParserOptions,
        QueryComplexityLimits.KEY,
        GoodFaithIntrospection.GOOD_FAITH_INTROSPECTION_DISABLED,
        ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT
    ] as Object[]

    private final int maxSize
    private final long maxLength
    private final ReentrantLock lock = new ReentrantLock()
    private final LinkedHashMap<DocumentKey, PreparsedDocumentEntry> documents = new LinkedHashMap<>(16, 0.75f, true)
    private long length

    DefaultGraphQLPreparsedDocumentProvider() {
        this(DEFAULT_MAX_SIZE)
    }

    /**
     * @param maxSize the number of documents to keep; with zero or less every document is parsed and validated each time
     */
    DefaultGraphQLPreparsedDocumentProvider(int maxSize) {
        this.maxSize = maxSize
        this.maxLength = (long) maxSize * AVERAGE_MAX_LENGTH
    }

    @Override
    CompletableFuture<PreparsedDocumentEntry> getDocumentAsync(ExecutionInput executionInput,
            Function<ExecutionInput, PreparsedDocumentEntry> parseAndValidateFunction) {
        String query = executionInput.query
        if (maxSize <= 0 || query.length() > maxLength || hasRulesOfItsOwn(executionInput.graphQLContext)) {
            return CompletableFuture.completedFuture(parseAndValidateFunction.apply(executionInput))
        }

        DocumentKey key = new DocumentKey(query, executionInput.locale)
        PreparsedDocumentEntry entry = find(key)
        if (entry == null) {
            // outside the lock, so that a document that is slow to parse holds up no other: executions that first meet
            // the same document at the same time each parse it
            entry = immutable(parseAndValidateFunction.apply(executionInput))
            keep(key, entry)
        }
        CompletableFuture.completedFuture(entry)
    }

    private static boolean hasRulesOfItsOwn(GraphQLContext context) {
        for (int i = 0; i < EXECUTION_RULES.length; i++) {
            if (context.hasKey(EXECUTION_RULES[i])) {
                return true
            }
        }
        false
    }

    /**
     * A document is immutable, but the errors of one that is not valid come in the list they were collected in. Only
     * its errors are answered, so the document itself is not kept.
     */
    private static PreparsedDocumentEntry immutable(PreparsedDocumentEntry entry) {
        entry.hasErrors() ? new PreparsedDocumentEntry(List.copyOf(entry.errors)) : entry
    }

    private PreparsedDocumentEntry find(DocumentKey key) {
        lock.lock()
        try {
            return documents.get(key)
        }
        finally {
            lock.unlock()
        }
    }

    private void keep(DocumentKey key, PreparsedDocumentEntry entry) {
        lock.lock()
        try {
            if (documents.putIfAbsent(key, entry) != null) {
                return
            }
            length += key.query.length()
            Iterator<DocumentKey> leastRecentlyUsed = documents.keySet().iterator()
            while (documents.size() > maxSize || length > maxLength) {
                length -= leastRecentlyUsed.next().query.length()
                leastRecentlyUsed.remove()
            }
        }
        finally {
            lock.unlock()
        }
    }

    private static final class DocumentKey {

        final String query
        final Locale locale

        DocumentKey(String query, Locale locale) {
            this.query = query
            this.locale = locale
        }

        @Override
        boolean equals(Object other) {
            other instanceof DocumentKey && query.equals(((DocumentKey) other).query) &&
                    Objects.equals(locale, ((DocumentKey) other).locale)
        }

        @Override
        int hashCode() {
            31 * query.hashCode() + Objects.hashCode(locale)
        }
    }
}
