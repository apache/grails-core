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
import graphql.schema.GraphQLSchema
import graphql.schema.visibility.DefaultGraphqlFieldVisibility
import graphql.validation.QueryComplexityLimits
import graphql.validation.Validator
import groovy.transform.CompileStatic
import groovy.transform.PackageScope

import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.locks.ReentrantLock
import java.util.function.Function

/**
 * Keeps the most recently used GraphQL documents parsed and validated, so that a document a client sends again is
 * executed without being parsed and validated again. Only valid documents are kept: the errors of one that is not valid
 * are found each time it is sent.
 *
 * <p>Whether a document is valid depends on the schema it is executed against, which
 * {@link DocumentCacheInstrumentation} tells this provider for each execution. The {@link graphql.GraphQL} the GORM
 * GraphQL plugin builds has that instrumentation; one an application builds itself is given it with
 * {@link DocumentCacheInstrumentation#install(graphql.GraphQL)}. Without it, every document is parsed and validated each
 * time.</p>
 *
 * <p>A document is found by its text, the locale of the execution, the schema, and the rules graphql-java parses and
 * validates every document under: the default operation parser options, the default query complexity limits, the maximum
 * number of validation errors, and whether good faith introspection is enabled. An execution whose
 * {@link GraphQLContext} sets rules of its own is always parsed and validated under them, and what comes of it is not
 * kept.</p>
 *
 * <p>The memory in use is bounded by the number of documents kept and by the length of their text, at an average of
 * 4,096 characters for each. The least recently used documents make room for a new one. The documents kept for a schema
 * do not keep the schema from being garbage collected.</p>
 *
 * <p>An instance is safe for use by concurrent executions, and by more than one schema.</p>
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
    private final boolean automatic
    private final ReentrantLock lock = new ReentrantLock()
    private final LinkedHashMap<DocumentKey, PreparsedDocumentEntry> documents = new LinkedHashMap<>(16, 0.75f, true)
    private long length
    private volatile ValidationScope lastScope

    DefaultGraphQLPreparsedDocumentProvider() {
        this(DEFAULT_MAX_SIZE)
    }

    /**
     * @param maxSize the number of documents to keep; with zero or less every document is parsed and validated each time
     */
    DefaultGraphQLPreparsedDocumentProvider(int maxSize) {
        this(maxSize, false)
    }

    /**
     * @param maxSize the number of documents to keep
     * @param automatic whether documents are cached without the application asking for it, so only those whose
     * validation cannot depend on the request: none for a schema with a field visibility of its own, and none with a
     * literal coerced by a scalar of the application or a configurable date/time scalar
     */
    @PackageScope
    DefaultGraphQLPreparsedDocumentProvider(int maxSize, boolean automatic) {
        this.maxSize = maxSize
        this.maxLength = (long) maxSize * AVERAGE_MAX_LENGTH
        this.automatic = automatic
    }

    @PackageScope
    boolean isAutomatic() {
        automatic
    }

    /**
     * Tells the provider of an execution which schema it is executed against.
     */
    @PackageScope
    static void executingAgainst(GraphQLSchema schema, ExecutionInput executionInput) {
        executionInput.graphQLContext.put(ExecutedSchema, new ExecutedSchema(schema, executionInput))
    }

    @Override
    CompletableFuture<PreparsedDocumentEntry> getDocumentAsync(ExecutionInput executionInput,
            Function<ExecutionInput, PreparsedDocumentEntry> parseAndValidateFunction) {
        GraphQLSchema schema = takeSchema(executionInput)
        String query = executionInput.query
        if (schema == null || maxSize <= 0 || query.length() > maxLength || hasRulesOfItsOwn(executionInput.graphQLContext) ||
                (automatic && !hasDefaultVisibility(schema))) {
            return CompletableFuture.completedFuture(parseAndValidateFunction.apply(executionInput))
        }

        ValidationScope scope = scopeOf(schema)
        DocumentKey key = new DocumentKey(query, executionInput.locale, scope)
        PreparsedDocumentEntry entry = find(key)
        if (entry == null) {
            // outside the lock, so that a document that is slow to parse holds up no other: executions that first meet
            // the same document at the same time each parse it
            entry = parseAndValidateFunction.apply(executionInput)
            // errors are not kept, as whoever they are answered to can change them, and neither is a document that was
            // parsed while the rules changed, nor one that a scalar of the application may not accept the next time
            if (!entry.hasErrors() && scope.isCurrentFor(schema) &&
                    !(automatic && ApplicationScalarLiterals.areIn(entry.document, schema))) {
                keep(key, entry)
            }
        }
        CompletableFuture.completedFuture(entry)
    }

    /**
     * @return the schema of an execution, or null if it is not known. It is taken out of the context, so that another
     * GraphQL that executes the same input, and does not tell its schema, is not taken to execute it against this one.
     * An execution tells its schema and asks for its document on one thread, so what another thread told is of another
     * execution of the same input, and is left to that one
     */
    private static GraphQLSchema takeSchema(ExecutionInput executionInput) {
        GraphQLContext context = executionInput.graphQLContext
        ExecutedSchema executed = (ExecutedSchema) context.get(ExecutedSchema)
        if (executed == null || !executed.thread.is(Thread.currentThread())) {
            return null
        }
        context.delete(ExecutedSchema)
        executed.executionInput.is(executionInput) ? executed.schema : null
    }

    /**
     * Custom field visibility can make validation depend on the current request.
     */
    private static boolean hasDefaultVisibility(GraphQLSchema schema) {
        schema.codeRegistry.fieldVisibility.is(DefaultGraphqlFieldVisibility.DEFAULT_FIELD_VISIBILITY)
    }

    private ValidationScope scopeOf(GraphQLSchema schema) {
        ValidationScope scope = lastScope
        if (scope == null || !scope.isCurrentFor(schema)) {
            scope = new ValidationScope(schema)
            lastScope = scope
        }
        scope
    }

    private static boolean hasRulesOfItsOwn(GraphQLContext context) {
        for (int i = 0; i < EXECUTION_RULES.length; i++) {
            if (context.hasKey(EXECUTION_RULES[i])) {
                return true
            }
        }
        false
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

    /**
     * The schema of one execution, on its way to the provider in the context of the execution
     */
    private static final class ExecutedSchema {

        final GraphQLSchema schema
        final ExecutionInput executionInput
        final Thread thread = Thread.currentThread()

        ExecutedSchema(GraphQLSchema schema, ExecutionInput executionInput) {
            this.schema = schema
            this.executionInput = executionInput
        }
    }

    /**
     * What decides whether a document is valid besides its text: a schema, and the rules set for the whole JVM as they
     * are when this is created
     */
    private static final class ValidationScope {

        final WeakReference<GraphQLSchema> schema
        final int schemaHash
        final ParserOptions parserOptions = ParserOptions.getDefaultOperationParserOptions()
        final QueryComplexityLimits complexityLimits = QueryComplexityLimits.getDefaultLimits()
        final int maxValidationErrors = Validator.getMaxValidationErrors()
        final boolean goodFaithIntrospection = GoodFaithIntrospection.isEnabledJvmWide()

        ValidationScope(GraphQLSchema schema) {
            this.schema = new WeakReference<>(schema)
            this.schemaHash = System.identityHashCode(schema)
        }

        boolean isCurrentFor(GraphQLSchema other) {
            schema.refersTo(other) &&
                    parserOptions.is(ParserOptions.getDefaultOperationParserOptions()) &&
                    complexityLimits.is(QueryComplexityLimits.getDefaultLimits()) &&
                    maxValidationErrors == Validator.getMaxValidationErrors() &&
                    goodFaithIntrospection == GoodFaithIntrospection.isEnabledJvmWide()
        }

        @Override
        boolean equals(Object object) {
            if (this.is(object)) {
                return true
            }
            if (!(object instanceof ValidationScope)) {
                return false
            }
            ValidationScope other = (ValidationScope) object
            // a schema that is garbage collected is not the same as any other
            GraphQLSchema otherSchema = other.schema.get()
            otherSchema != null && schema.refersTo(otherSchema) &&
                    parserOptions.is(other.parserOptions) &&
                    complexityLimits.is(other.complexityLimits) &&
                    maxValidationErrors == other.maxValidationErrors &&
                    goodFaithIntrospection == other.goodFaithIntrospection
        }

        @Override
        int hashCode() {
            schemaHash
        }
    }

    private static final class DocumentKey {

        final String query
        final Locale locale
        final ValidationScope scope

        DocumentKey(String query, Locale locale, ValidationScope scope) {
            this.query = query
            this.locale = locale
            this.scope = scope
        }

        @Override
        boolean equals(Object other) {
            other instanceof DocumentKey && query.equals(((DocumentKey) other).query) &&
                    Objects.equals(locale, ((DocumentKey) other).locale) && scope.equals(((DocumentKey) other).scope)
        }

        @Override
        int hashCode() {
            31 * (31 * query.hashCode() + Objects.hashCode(locale)) + scope.hashCode()
        }
    }
}
