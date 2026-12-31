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

import graphql.GraphQL
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.schema.GraphQLSchema
import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.apache.grails.data.graphql.core.querytail.QueryTailInstrumentation

import java.util.function.Consumer

/**
 * Tells {@link DefaultGraphQLPreparsedDocumentProvider} which schema each execution is executed against, so that it
 * never answers an execution with a document that was validated against another schema.
 *
 * <p>An instrumentation can have a request executed against another schema than the one of the {@link GraphQL}, so this
 * one has to be asked for the schema last: chain every other instrumentation before it.</p>
 *
 * <p>The GORM GraphQL plugin adds this instrumentation to the GraphQL it builds when that caches documents; a GraphQL an
 * application builds itself with a {@link DefaultGraphQLPreparsedDocumentProvider} is given it with
 * {@link #install(GraphQL)}.</p>
 *
 * @since 10.0
 */
@CompileStatic
class DocumentCacheInstrumentation extends SimplePerformantInstrumentation {

    /**
     * Adds the instrumentation to a GraphQL, after the instrumentation it has.
     *
     * @param graphQL a GraphQL
     * @return a GraphQL that is the one given with this instrumentation added
     */
    static GraphQL install(GraphQL graphQL) {
        Instrumentation existing = graphQL.instrumentation
        Instrumentation instrumentation = existing.getClass() == SimplePerformantInstrumentation ?
                new DocumentCacheInstrumentation() :
                new ChainedInstrumentation(existing, new DocumentCacheInstrumentation())
        transform(graphQL) { GraphQL.Builder builder -> builder.instrumentation(instrumentation) }
    }

    /**
     * Transforms a GraphQL as {@link GraphQL#transform} does, and also keeps its value unboxer and whether data loaders
     * are dispatched manually, which that one resets to their defaults.
     */
    @PackageScope
    static GraphQL transform(GraphQL graphQL, Consumer<GraphQL.Builder> change) {
        graphQL.transform { GraphQL.Builder builder ->
            builder.valueUnboxer(graphQL.valueUnboxer)
            if (graphQL.doNotAutomaticallyDispatchDataLoader) {
                builder.doNotAutomaticallyDispatchDataLoader()
            }
            change.accept(builder)
        }
    }

    /**
     * @return whether an instrumentation is known to need nothing of the parsing and validation of a document
     */
    @PackageScope
    static boolean allowsCaching(Instrumentation instrumentation) {
        if (instrumentation.getClass() == ChainedInstrumentation) {
            return ((ChainedInstrumentation) instrumentation).instrumentations.every { Instrumentation chained -> allowsCaching(chained) }
        }
        allowsCachingOfType(instrumentation.getClass())
    }

    /**
     * @return whether every instrumentation of a type is known to need nothing of the parsing and validation of a
     * document; one of a subclass of a known type can need anything
     */
    @PackageScope
    static boolean allowsCachingOfType(Class<?> type) {
        type == SimplePerformantInstrumentation || type == QueryTailInstrumentation || type == DocumentCacheInstrumentation
    }

    @Override
    GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, InstrumentationState state) {
        DefaultGraphQLPreparsedDocumentProvider.executingAgainst(schema, parameters.executionInput)
        schema
    }
}
