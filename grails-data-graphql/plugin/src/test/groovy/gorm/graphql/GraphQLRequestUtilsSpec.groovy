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

import grails.web.mime.MimeType
import org.grails.gorm.graphql.plugin.GormGraphqlGrailsPlugin
import org.grails.gorm.graphql.plugin.GraphQLRequest
import org.grails.gorm.graphql.plugin.GraphQLRequestUtils
import org.springframework.mock.web.MockHttpServletRequest
import spock.lang.Specification
import spock.lang.Unroll

class GraphQLRequestUtilsSpec extends Specification {

    @Unroll
    void "a body of #size bytes is read to its end when the request gives its length as #length"() {
        given: 'a length that is not the one of the body, as a filter that decompresses it leaves it'
        String document = '{' + 'a' * (size - 2) + '}'
        MockHttpServletRequest request = new RequestOfLength(length)
        request.contentType = 'application/graphql'
        request.content = document.getBytes('UTF-8')

        when:
        GraphQLRequest graphQLRequest = GraphQLRequestUtils.graphQLRequestWithBody(request)

        then:
        graphQLRequest.query == document
        graphQLRequest.operationName == null
        graphQLRequest.variables == [:]
        graphQLRequest.validate()

        where:
        size  | length
        100   | 100
        100   | -1
        100   | 10
        100   | 99
        100   | 1000
        40000 | 40000
        40000 | -1
        40000 | 100
    }

    void "a JSON body is read into the request it describes"() {
        given:
        MockHttpServletRequest request = new MockHttpServletRequest('POST', '/graphql')
        request.contentType = 'application/json'
        request.characterEncoding = 'UTF-8'
        request.content = '{"query":"{ é }","operationName":"O","variables":{"a":[1,{"b":null}]},"extensions":{}}'.getBytes('UTF-8')

        when:
        GraphQLRequest graphQLRequest = GraphQLRequestUtils.graphQLRequestWithBody(request)

        then:
        graphQLRequest.query == '{ é }'
        graphQLRequest.operationName == 'O'
        graphQLRequest.variables == [a: [1, [b: null]]]
    }

    @Unroll
    void "a body is read as the first type known of #mimeTypes"() {
        expect:
        GraphQLRequestUtils.graphQLRequestWithBodyAndMimeTypes('{"query":"q"}', mimeTypes as MimeType[])?.query == query

        where:
        mimeTypes                                                   | query
        [MimeType.JSON]                                             | 'q'
        [GormGraphqlGrailsPlugin.GRAPHQL_MIME]                      | '{"query":"q"}'
        [GormGraphqlGrailsPlugin.GRAPHQL_MIME, MimeType.JSON]       | 'q'
        [MimeType.HTML]                                             | null
        []                                                          | null
        null                                                        | null
    }

    private static class RequestOfLength extends MockHttpServletRequest {

        private final int length

        RequestOfLength(int length) {
            super('POST', '/graphql')
            this.length = length
        }

        @Override
        int getContentLength() {
            length
        }
    }
}
