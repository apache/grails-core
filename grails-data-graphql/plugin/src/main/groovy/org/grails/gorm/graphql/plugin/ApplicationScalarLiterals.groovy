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

import graphql.Scalars
import graphql.language.ArrayValue
import graphql.language.Document
import graphql.language.Node
import graphql.language.NullValue
import graphql.language.Value
import graphql.language.VariableReference
import graphql.scalars.ExtendedScalars
import graphql.schema.GraphQLInputType
import graphql.schema.GraphQLScalarType
import graphql.schema.GraphQLSchema
import graphql.schema.GraphQLType
import graphql.schema.GraphQLTypeUtil
import graphql.validation.DocumentVisitor
import graphql.validation.LanguageTraversal
import graphql.validation.TraversalContext
import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import org.grails.gorm.graphql.types.scalars.CustomScalars
import org.grails.gorm.graphql.types.scalars.coercing.DateCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.InstantCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.LocalDateCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.LocalDateTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.LocalTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.OffsetDateTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.OffsetTimeCoercion
import org.grails.gorm.graphql.types.scalars.coercing.jsr310.ZonedDateTimeCoercion

/**
 * Finds the literals in a valid document that graphql-java has a scalar of the application coerce when it validates the
 * document. Such a scalar can accept a literal in one request and reject it in the next, so that the document is valid
 * for the first only.
 *
 * <p>The types of the literals are found as graphql-java finds them for its validation, in the arguments of fields and
 * directives, in lists and input objects, and in the default values of variables. The value of a variable is not part of
 * the document, and is coerced for each execution.</p>
 *
 * @since 10.0
 */
@CompileStatic
@PackageScope
class ApplicationScalarLiterals implements DocumentVisitor {

    /**
     * How the scalars of graphql-java and those GORM registers coerce, which depends on nothing but the literal. A
     * subclass of one of them can depend on anything.
     */
    private static final Set<Class<?>> STABLE_COERCINGS = stableCoercings()

    private final TraversalContext types
    private boolean found

    private ApplicationScalarLiterals(GraphQLSchema schema) {
        types = new TraversalContext(schema)
    }

    /**
     * @param document a document that is valid for the schema
     * @return whether validating the document has a scalar of the application coerce a literal
     */
    static boolean areIn(Document document, GraphQLSchema schema) {
        ApplicationScalarLiterals literals = new ApplicationScalarLiterals(schema)
        new LanguageTraversal().traverse(document, literals)
        literals.found
    }

    @Override
    void enter(Node node, List<Node> path) {
        // before the types enter the node, as the type of a list literal is then that of its elements
        if (!found && node instanceof Value) {
            found = isCoercedByApplication((Value) node, types.inputType)
        }
        types.enter(node, path)
    }

    @Override
    void leave(Node node, List<Node> path) {
        types.leave(node, path)
    }

    private static boolean isCoercedByApplication(Value literal, GraphQLInputType type) {
        if (type == null || literal instanceof VariableReference || literal instanceof NullValue) {
            return false
        }
        if (literal instanceof ArrayValue && GraphQLTypeUtil.isList(GraphQLTypeUtil.unwrapNonNull(type))) {
            // its elements are coerced, not the list
            return false
        }
        // a literal that is not a list is coerced as the only element where a list is expected
        GraphQLType coerced = GraphQLTypeUtil.unwrapAll(type)
        coerced instanceof GraphQLScalarType && !STABLE_COERCINGS.contains(((GraphQLScalarType) coerced).coercing.getClass())
    }

    private static Set<Class<?>> stableCoercings() {
        Set<Class<?>> coercings = [
            DateCoercion,
            InstantCoercion,
            LocalDateCoercion,
            LocalDateTimeCoercion,
            LocalTimeCoercion,
            OffsetDateTimeCoercion,
            OffsetTimeCoercion,
            ZonedDateTimeCoercion
        ] as Set<Class<?>>
        List<GraphQLScalarType> scalars = [
            Scalars.GraphQLInt,
            Scalars.GraphQLFloat,
            Scalars.GraphQLString,
            Scalars.GraphQLBoolean,
            Scalars.GraphQLID,
            ExtendedScalars.GraphQLLong,
            ExtendedScalars.GraphQLShort,
            ExtendedScalars.GraphQLByte,
            ExtendedScalars.GraphQLBigInteger,
            ExtendedScalars.GraphQLBigDecimal,
            ExtendedScalars.GraphQLChar,
            CustomScalars.GraphQLByteArray,
            CustomScalars.GraphQLCharacterArray,
            CustomScalars.GraphQLCurrency,
            CustomScalars.GraphQLSqlDate,
            CustomScalars.GraphQLTime,
            CustomScalars.GraphQLTimestamp,
            CustomScalars.GraphQLTimeZone,
            CustomScalars.GraphQLURI,
            CustomScalars.GraphQLURL,
            CustomScalars.GraphQLUUID
        ]
        for (GraphQLScalarType scalar : scalars) {
            coercings.add(scalar.coercing.getClass())
        }
        coercings
    }
}
