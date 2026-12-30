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
import grails.web.mime.MimeType
import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.ExecutionResultImpl
import graphql.GraphQL
import groovy.json.JsonException
import org.grails.gorm.graphql.plugin.DefaultGraphQLContextBuilder
import org.grails.gorm.graphql.plugin.GrailsGraphQLConfiguration
import org.grails.gorm.graphql.plugin.GraphqlController
import org.grails.web.util.GrailsApplicationAttributes
import spock.lang.Specification
import spock.lang.Unroll

class GraphqlControllerSpec extends Specification implements ControllerUnitTest<GraphqlController> {

    def setup() {
    }

    def cleanup() {
    }

    Closure doWithSpring() {{->
        graphQLContextBuilder(DefaultGraphQLContextBuilder)
    }}

    private ExecutionResult mockExecutionResult() {
        Mock(ExecutionResult) {
            1 * getErrors() >> []
            1 * getData() >> ''
            1 * getExtensions() >> [:]
        }
    }

    private GrailsGraphQLConfiguration mockConfiguration() {
        Stub(GrailsGraphQLConfiguration) {
            getEnabled() >> true
        }
    }
      
    void "test graphql with invalid request"() {
        when:
        controller.grailsGraphQLConfiguration = mockConfiguration()
        controller.index()

        then:
        view == '/graphql/invalidRequest'
        model.error == 'Invalid GraphQL request'
    }

    void "test graphql with GET request"() {
        given:
        GraphQL graphQL = Mock(GraphQL)
        controller.graphQL = graphQL
        controller.grailsGraphQLConfiguration = mockConfiguration()

        when:
        params.query = 'query'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == "query"
            assert ei.operationName == null
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables.isEmpty()
            mockExecutionResult()
        }

        when:
        params.query = 'query2'
        params.operationName = 'operationName'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == "query2"
            assert ei.operationName == "operationName"
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables.isEmpty()
            mockExecutionResult()
        }

        when:
        params.query = 'query2'
        params.operationName = 'operationName'
        params.variables = '{"foo": 2}'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == "query2"
            assert ei.operationName == "operationName"
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables == [foo: 2]
            mockExecutionResult()
        }
    }

    void "test graphql with POST body application/json (query only)"() {
        given:
        GraphQL graphQL = Mock(GraphQL)
        controller.graphQL = graphQL
        controller.grailsGraphQLConfiguration = mockConfiguration()

        when:
        request.setJson('{"query": "query"}')
        request.method = 'POST'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == "query"
            assert ei.operationName == null
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables.isEmpty()
            mockExecutionResult()
        }
    }

    void "test graphql with POST body application/json (query and operationName)"() {
        given:
        GraphQL graphQL = Mock(GraphQL)
        controller.graphQL = graphQL
        controller.grailsGraphQLConfiguration = mockConfiguration()

        when:
        request.setJson('{"query": "query2", "operationName": "operationName"}')
        request.method = 'POST'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == "query2"
            assert ei.operationName == "operationName"
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables.isEmpty()
            mockExecutionResult()
        }
    }

    void "test graphql with POST body application/json (all data)"() {
        given:
        GraphQL graphQL = Mock(GraphQL)
        controller.graphQL = graphQL
        controller.grailsGraphQLConfiguration = mockConfiguration()

        when:
        request.setJson('{"query": "query2", "operationName": "operationName", "variables": {"foo": 2}}')
        request.method = 'POST'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == "query2"
            assert ei.operationName == "operationName"
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables == [foo: 2]
            mockExecutionResult()
        }
    }

    void "test graphql with POST body application/graphql"() {
        given:
        GraphQL graphQL = Mock(GraphQL)
        controller.graphQL = graphQL
        controller.grailsGraphQLConfiguration = mockConfiguration()

        when:
        request.setJson('{"query": "query"}')
        request.setContentType("application/graphql; charset=UTF-8")
        request.method = 'POST'
        controller.index()

        then:
        1 * graphQL.execute(_) >> { ExecutionInput ei ->
            assert ei.query == '{"query": "query"}'
            assert ei.operationName == null
            assert ei.context == [locale: request.locale]
            assert ei.root == [locale: request.locale]
            assert ei.variables.isEmpty()
            mockExecutionResult()
        }
    }

    @Unroll
    void "test graphql with JSON body #body"() {
        when:
        ExecutionInput executed = post('application/json', body)

        then:
        executed.query == query
        executed.operationName == operationName
        executed.variables == variables

        where:
        body                                                       | query  | operationName | variables
        '{"query":"q","operationName":null,"variables":null}'      | 'q'    | null          | [:]
        '{"query":"q","operationName":""}'                         | 'q'    | ''            | [:]
        '{"query":"q","operationName":5}'                          | 'q'    | '5'           | [:]
        '{"query":"q","variables":"{}"}'                           | 'q'    | null          | [:]
        '{"query":"q","variables":{"a":1.5,"b":3000000000}}'       | 'q'    | null          | [a: 1.5G, b: 3000000000L]
        '{"query":"q","variables":{"c":null,"d":{"e":[1, true]}}}' | 'q'    | null          | [c: null, d: [e: [1, true]]]
        '{"query":"{ é \\u00e9 日本 }"}'                            | '{ é é 日本 }' | null | [:]
        '{"query":""}'                                             | ''     | null          | [:]
        '{"query":"  "}'                                           | '  '   | null          | [:]
        '{"query":5}'                                              | '5'    | null          | [:]
        '{"query":null}'                                           | 'null' | null          | [:]
        '{}'                                                       | 'null' | null          | [:]
        'null'                                                     | 'null' | null          | [:]
        '{"query":"q","operationName":{}}'                         | 'q'    | '[:]'         | [:]
        '{"query":"q","operationName":{"foo":"hi"}}'               | 'q'    | '[foo:hi]'    | [:]
        '{"query":"q","operationName":{"a":{"b":[1, null]}}}'      | 'q'    | '[a:[b:[1, null]]]' | [:]
        '{"query":"q","operationName":["a", {"b":"c"}]}'           | 'q'    | '[a, [b:c]]'  | [:]
        '{"query":"q","operationName":true}'                       | 'q'    | 'true'        | [:]
        '{"query":[]}'                                             | '[]'   | null          | [:]
        '{"query":["a", "b"]}'                                     | '[a, b]' | null        | [:]
        '{"query":["a", {"b":"c"}, {}]}'                           | '[a, [b:c], [:]]' | null | [:]
        '{"query":{"foo":"hi"}}'                                   | '{foo=hi}' | null      | [:]
    }

    void "test graphql keeps the types of the numbers of the variables"() {
        when:
        ExecutionInput executed = post('application/json', '{"query":"q","variables":{"a":1.5,"b":3000000000,"c":1}}')

        then:
        executed.variables.a instanceof BigDecimal
        executed.variables.b instanceof Long
        executed.variables.c instanceof Integer
    }

    @Unroll
    void "test graphql with a JSON body that is not valid: '#body'"() {
        when:
        post('application/json', body)

        then:
        thrown(JsonException)

        where:
        body << ['{"query":', '   ']
    }

    void "test graphql with a JSON body of unknown length that is empty"() {
        when:
        post('application/json', null)

        then:
        thrown(IllegalArgumentException)
    }

    @Unroll
    void "test graphql reads a body with content type #contentType as #query"() {
        when:
        ExecutionInput executed = post(contentType, '{"query":"q"}')

        then:
        executed.query == query
        executed.operationName == null
        executed.variables == [:]

        where:
        contentType                                | query
        'application/json'                         | 'q'
        'APPLICATION/JSON'                         | 'q'
        'application/json;charset=UTF-8'           | 'q'
        'application/json; Charset="utf-8"'        | 'q'
        'application/json;v=1.0'                   | 'q'
        'application/json; charset=UTF-8; v=1.0'   | 'q'
        'application/problem+json'                 | 'q'
        'application/graphql, application/json'    | 'q'
        null                                       | 'q'
        'application/graphql'                      | '{"query":"q"}'
        'Application/GraphQL; charset=UTF-8'       | '{"query":"q"}'
        'application/graphql;v=1.0'                | '{"query":"q"}'
    }

    @Unroll
    void "test graphql does not read a body with content type #contentType"() {
        when:
        ExecutionInput executed = post(contentType, '{"query":"q"}')

        then:
        executed == null
        view == '/graphql/invalidRequest'
        model.error == 'Invalid GraphQL request'

        where:
        contentType << ['text/plain', 'text/json', 'application/hal+json', 'application/jsonp', 'application/graphqlx',
                        'application/x-www-form-urlencoded']
    }

    @Unroll
    void "test graphql reads a body as the types the request is resolved to: #mimeTypes.name"() {
        when: 'the request declares another content type'
        ExecutionInput executed = post(contentType, '{"query":"q"}') {
            request.setAttribute(GrailsApplicationAttributes.REQUEST_FORMATS, mimeTypes as MimeType[])
        }

        then:
        executed?.query == query

        where:
        contentType        | mimeTypes                             | query
        'application/json' | [new MimeType('application/graphql')] | '{"query":"q"}'
        'application/json' | [new MimeType('text/plain')]          | null
        'text/plain'       | [MimeType.JSON]                       | 'q'
    }

    @Unroll
    void "test graphql decodes a #contentType body in #charset"() {
        when:
        ExecutionInput executed = post("${contentType};charset=${charset}", body.getBytes(charset))

        then:
        executed.query == '{ é }'

        where:
        contentType           | charset      | body
        'application/graphql' | 'ISO-8859-1' | '{ é }'
        'application/graphql' | 'UTF-16'     | '{ é }'
        'application/json'    | 'ISO-8859-1' | '{"query":"{ é }"}'
        'application/json'    | 'UTF-8'      | '{"query":"{ é }"}'
    }

    void "test graphql with a charset that does not exist"() {
        when:
        post('application/json;charset=bogus', '{"query":"q"}')

        then:
        thrown(UnsupportedEncodingException)
    }

    @Unroll
    void "test graphql reads the body of a #method request"() {
        when:
        ExecutionInput executed = post('application/json', '{"query":"q"}') { request.method = method }

        then:
        executed.query == 'q'

        where:
        method << ['POST', 'PUT', 'QUERY', 'PURGE']
    }

    void "test graphql reads the parameters of a GET request that has a body"() {
        when:
        ExecutionInput executed = post('application/json', '{"query":"q"}') {
            request.method = 'GET'
            params.query = 'parameter'
        }

        then:
        executed.query == 'parameter'
    }

    void "test graphql reads the parameters of a POST request with an empty body"() {
        when:
        ExecutionInput executed = post('application/json', '') { params.query = 'parameter' }

        then:
        executed.query == 'parameter'
    }

    @Unroll
    void "test graphql with GET parameters #parameters"() {
        when:
        ExecutionInput executed = execute { parameters.each { name, value -> params[name] = value } }

        then:
        executed?.query == query
        (view == '/graphql/invalidRequest') == (query == null)

        where:
        parameters                      | query
        [query: '']                     | ''
        [query: '  ']                   | '  '
        [query: 'q', operationName: ''] | 'q'
        [query: 'q', variables: '{}']   | 'q'
        [query: 'q', variables: 'null'] | null
        [variables: '{}']               | null
    }

    /**
     * @return what the controller executes for a POST request with a body, or null if it executes nothing
     */
    private ExecutionInput post(String contentType, Object body, Closure customizer = null) {
        execute {
            request.method = 'POST'
            if (contentType != null) {
                request.contentType = contentType
            }
            if (body != null) {
                request.content = body instanceof byte[] ? (byte[]) body : body.toString().getBytes('UTF-8')
            }
            customizer?.call()
        }
    }

    private ExecutionInput execute(Closure requestCustomizer) {
        ExecutionInput executed = null
        controller.graphQL = Stub(GraphQL) {
            execute(_ as ExecutionInput) >> { ExecutionInput input ->
                executed = input
                new ExecutionResultImpl('data', [])
            }
        }
        controller.grailsGraphQLConfiguration = new GrailsGraphQLConfiguration()
        requestCustomizer.call()
        controller.index()
        executed
    }

    void "test browser when disabled"() {
        when:
        controller.grailsGraphQLConfiguration = new GrailsGraphQLConfiguration(browser: false)
        controller.browser()

        then:
        status == 404
    }

    void "test browser"() {
        when:
        controller.grailsGraphQLConfiguration = new GrailsGraphQLConfiguration(browser: true)
        controller.browser()

        then:
        // The bundled graphiql.html was removed from this plugin (commit a9b9fa2598
        // "Remove graphql html, css and js"). Without the classpath resource the
        // controller returns 404; downstream apps that supply their own
        // graphiql.html will continue to get a 200 with the rendered page.
        status == 404
    }

}
