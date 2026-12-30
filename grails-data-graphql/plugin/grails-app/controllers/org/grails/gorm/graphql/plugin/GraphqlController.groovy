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

import grails.compiler.GrailsCompileStatic
import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.Constraint
import grails.io.IOUtils
import grails.validation.Constrained
import grails.web.mapping.LinkGenerator
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import org.springframework.context.MessageSource

@GrailsCompileStatic
class GraphqlController {

    static responseFormats = ['json', 'xml']

    GraphQL graphQL

    LinkGenerator grailsLinkGenerator

    GrailsGraphQLConfiguration grailsGraphQLConfiguration

    MessageSource messageSource

    GraphQLContextBuilder graphQLContextBuilder

    def index() {
        if (!grailsGraphQLConfiguration.enabled) {
            render(status: 404)
            return
        }

        GraphQLRequest graphQLRequest

        if (request.contentLength != 0 && !'GET'.equalsIgnoreCase(request.method)) {
            graphQLRequest = GraphQLRequestUtils.graphQLRequestWithBody(request)
        } else {
            graphQLRequest = GraphQLRequestUtils.graphQLRequestWithParams(params)
        }

        if (!isValid(graphQLRequest)) {
            String message = messageSource.getMessage('graphql.invalid.request', [] as Object[], 'Invalid GraphQL request', request.locale)
            render view: '/graphql/invalidRequest', model: [error: message]
            return
        }

        Object context = graphQLContextBuilder.buildContext(currentRequestAttributes())

        Map<String, Object> result = new LinkedHashMap<>()

        ExecutionResult executionResult = graphQL.execute(ExecutionInput.newExecutionInput()
                .query(graphQLRequest.query)
                .operationName(graphQLRequest.operationName)
                .context(context)
                .root(context) // This we are doing do be backwards compatible
                .variables(graphQLRequest.variables)
                .build())

        if (executionResult.errors.size() > 0) {
            result.put('errors', executionResult.errors)
        }

        final Map extensions = executionResult.extensions
        if (Objects.nonNull(extensions) && extensions.size() > 0) {
            result.put('extensions', extensions)
        }
        result.put('data', executionResult.data)

        result
    }

    private volatile EvaluatedConstraints evaluatedConstraints

    /**
     * Evaluating the constraints of a request costs far more than checking them, and they are the same for every
     * request until they are cleared: its query and its variables are not null. A request is validated by the
     * constraints only if the default constraints of the application add others to these.
     */
    private boolean isValid(GraphQLRequest graphQLRequest) {
        if (graphQLRequest == null || graphQLRequest.query == null || graphQLRequest.variables == null) {
            return false
        }
        // another map once the constraints are cleared and evaluated again
        Map<String, Constrained> constraintsMap = GraphQLRequest.constraintsMap
        EvaluatedConstraints evaluated = evaluatedConstraints
        if (evaluated == null || !evaluated.constraintsMap.is(constraintsMap)) {
            evaluated = new EvaluatedConstraints(constraintsMap)
            evaluatedConstraints = evaluated
        }
        evaluated.onlyNullable || graphQLRequest.validate()
    }

    /**
     * Whether a map of constraints has none but nullable ones, together with the map this was found out for
     */
    private static final class EvaluatedConstraints {

        final Map<String, Constrained> constraintsMap
        final boolean onlyNullable

        EvaluatedConstraints(Map<String, Constrained> constraintsMap) {
            this.constraintsMap = constraintsMap
            this.onlyNullable = constraintsMap.values().every { Constrained constrained ->
                constrained instanceof ConstrainedProperty && ((ConstrainedProperty) constrained).appliedConstraints.every { Constraint constraint ->
                    constraint.name == ConstrainedProperty.NULLABLE_CONSTRAINT
                }
            }
        }
    }

    private String resolvedBrowserHtml

    def browser() {
        if (grailsGraphQLConfiguration.enabled && grailsGraphQLConfiguration.browser) {
            if (resolvedBrowserHtml == null) {
                InputStream resource = this.class.classLoader.getResourceAsStream('graphiql.html')
                if (resource == null) {
                    // The bundled GraphiQL assets (graphiql.html/css/js) were removed
                    // upstream. The browser feature is effectively retired unless the
                    // host application supplies its own graphiql.html on the classpath.
                    render(status: 404)
                    return
                }
                String endpoint = grailsLinkGenerator.link(controller: 'graphql', action: 'index')
                String staticBase = grailsLinkGenerator.resource([:])

                if (!staticBase.endsWith('/')) {
                    staticBase = staticBase + '/'
                }

                resolvedBrowserHtml = IOUtils.toString(resource, 'UTF8')
                        .replaceAll(/\{endpoint}/, endpoint)
                        .replaceAll(/\{staticBase}/, staticBase)
            }

            render(text: resolvedBrowserHtml, contentType: 'text/html')
        } else {
            render(status: 404)
        }
    }
}
