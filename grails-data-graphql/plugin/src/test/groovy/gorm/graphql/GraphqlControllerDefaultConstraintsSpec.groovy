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

package gorm.graphql

import grails.testing.web.controllers.ControllerUnitTest
import graphql.ExecutionInput
import graphql.ExecutionResultImpl
import graphql.GraphQL
import org.grails.gorm.graphql.plugin.DefaultGraphQLContextBuilder
import org.grails.gorm.graphql.plugin.GrailsGraphQLConfiguration
import org.grails.gorm.graphql.plugin.GraphQLRequest
import org.grails.gorm.graphql.plugin.GraphqlController
import org.grails.validation.ConstraintEvalUtils
import spock.lang.Specification

class GraphqlControllerDefaultConstraintsSpec extends Specification implements ControllerUnitTest<GraphqlController> {

    def setup() {
        GraphQLRequest.clearConstraintsMapCache()
    }

    def cleanup() {
        GraphQLRequest.clearConstraintsMapCache()
    }

    Closure doWithConfig() {{ config ->
        config.grails.gorm.default.constraints = {
            '*'(maxSize: 3)
        }
    }}

    Closure doWithSpring() {{ ->
        graphQLContextBuilder(DefaultGraphQLContextBuilder)
    }}

    void "test graphql holds a request to the default constraints of the application"() {
        given:
        List<String> executed = []
        controller.graphQL = Stub(GraphQL) {
            execute(_ as ExecutionInput) >> { ExecutionInput input ->
                executed << input.query
                new ExecutionResultImpl('data', [])
            }
        }
        controller.grailsGraphQLConfiguration = new GrailsGraphQLConfiguration()

        when: 'a query is as long as they allow'
        params.query = 'abc'
        controller.index()

        then:
        executed == ['abc']
        view != '/graphql/invalidRequest'

        when: 'a query is longer'
        params.query = 'abcd'
        controller.index()

        then:
        executed == ['abc']
        view == '/graphql/invalidRequest'
    }

    void "test graphql holds a request to the default constraints as they are once they are changed and cleared"() {
        given:
        List<String> executed = []
        controller.graphQL = Stub(GraphQL) {
            execute(_ as ExecutionInput) >> { ExecutionInput input ->
                executed << input.query
                new ExecutionResultImpl('data', [])
            }
        }
        controller.grailsGraphQLConfiguration = new GrailsGraphQLConfiguration()

        when: 'the application has no default constraints'
        useDefaultConstraints { }
        params.query = 'abcd'
        controller.index()

        then:
        executed == ['abcd']
        view != '/graphql/invalidRequest'

        when: 'it has some that the query does not meet'
        useDefaultConstraints { '*'(maxSize: 3) }
        controller.index()

        then:
        executed == ['abcd']
        view == '/graphql/invalidRequest'

        when: 'it has none again'
        useDefaultConstraints { }
        controller.index()

        then:
        executed == ['abcd', 'abcd']

        cleanup:
        useDefaultConstraints { '*'(maxSize: 3) }
    }

    private void useDefaultConstraints(Closure<?> defaultConstraints) {
        config.grails.gorm.default.constraints = defaultConstraints
        ConstraintEvalUtils.clearDefaultConstraints()
        GraphQLRequest.clearConstraintsMapCache()
    }
}
