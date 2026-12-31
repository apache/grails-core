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

import grails.web.mime.MimeType
import grails.web.servlet.mvc.GrailsParameterMap
import groovy.json.JsonSlurper
import groovy.transform.CompileStatic
import jakarta.servlet.http.HttpServletRequest
import org.codehaus.groovy.runtime.FormatHelper
import org.grails.web.util.GrailsApplicationAttributes

@CompileStatic
class GraphQLRequestUtils {

    // holds only its settings: it creates a parser for each text
    private static final JsonSlurper JSON_SLURPER = new JsonSlurper()

    private static final String CHARSET_PARAMETER = 'charset='

    static GraphQLRequest graphQLRequestWithParams(GrailsParameterMap params) {
        GraphQLRequest graphQLRequest = new GraphQLRequest()
        graphQLRequest.query = params.query
        graphQLRequest.operationName = params.containsKey('operationName') ? params.operationName : null
        if (params.containsKey('variables')) {
            graphQLRequest.variables = JSON_SLURPER.parseText(params.variables as String) as Map
        } else {
            graphQLRequest.variables = Collections.emptyMap() as Map<String, Object>
        }
        graphQLRequest
    }

    /**
     * Reads the body of a request as its {@code Content-Type} says: as the JSON of a GraphQL request, or as the text of
     * a GraphQL document.
     *
     * @param request the request
     * @return the GraphQL request, or null if the body is of another type
     * @since 10.0
     */
    static GraphQLRequest graphQLRequestWithBody(HttpServletRequest request) {
        String body = new String(readBody(request), request.characterEncoding ?: 'UTF-8')

        // these two types resolve to themselves whatever types are configured, unless the types are already resolved
        if (request.getAttribute(GrailsApplicationAttributes.REQUEST_FORMATS) == null) {
            String contentType = request.contentType
            if (isOfType(contentType, MimeType.JSON)) {
                return graphQLRequestWithJSONBody(body)
            }
            if (isOfType(contentType, GormGraphqlGrailsPlugin.GRAPHQL_MIME)) {
                return graphQLRequestWithGraphqlBody(body)
            }
        }

        graphQLRequestWithBodyAndMimeTypes(body, request.mimeTypes)
    }

    static GraphQLRequest graphQLRequestWithBodyAndMimeTypes(String body, MimeType[] mimeTypes) {
        if (mimeTypes == null) {
            return null
        }

        if (mimeTypes.contains(MimeType.JSON)) {
            return graphQLRequestWithJSONBody(body)
        }

        if (mimeTypes.contains(GormGraphqlGrailsPlugin.GRAPHQL_MIME)) {
            return graphQLRequestWithGraphqlBody(body)
        }

        return null
    }

    static GraphQLRequest graphQLRequestWithJSONBody(String body) {
        Map json = JSON_SLURPER.parseText(body) as Map
        Object query = json?.get('query')
        Object operationName = json?.get('operationName')
        Object variables = json?.get('variables')
        GraphQLRequest graphQLRequest = new GraphQLRequest()
        // a value that is not a string is written as Groovy writes it, but a map sent as the query as Java does: either can
        // be part of the error a client is answered with
        graphQLRequest.query = query instanceof Collection ? FormatHelper.toString(query) : String.valueOf(query)
        graphQLRequest.operationName = operationName == null || operationName instanceof String ?
                (String) operationName : FormatHelper.toString(operationName)
        graphQLRequest.variables = variables instanceof Map ? (Map<String, Object>) variables : Collections.<String, Object> emptyMap()
        graphQLRequest
    }

    static GraphQLRequest graphQLRequestWithGraphqlBody(String body) {
        GraphQLRequest graphQLRequest = new GraphQLRequest()
        graphQLRequest.query = body
        graphQLRequest.variables = Collections.<String, Object> emptyMap()
        graphQLRequest
    }

    /**
     * Reads the whole body into an array of the length the request gives. The body is read to its end all the same, as
     * a filter that decompresses it leaves the request with the length it was sent with.
     */
    private static byte[] readBody(HttpServletRequest request) {
        InputStream input = request.inputStream
        int length = request.contentLength
        if (length <= 0) {
            return input.readAllBytes()
        }
        byte[] body = input.readNBytes(length)
        int next = body.length < length ? -1 : input.read()
        if (next == -1) {
            return body
        }
        ByteArrayOutputStream longer = new ByteArrayOutputStream()
        longer.write(body, 0, body.length)
        longer.write(next)
        input.transferTo(longer)
        longer.toByteArray()
    }

    /**
     * @return whether a content type is the given type, on its own or with a charset and no other parameter
     */
    private static boolean isOfType(String contentType, MimeType type) {
        String name = type.name
        int length = name.length()
        if (contentType == null || !contentType.regionMatches(true, 0, name, 0, length)) {
            return false
        }
        if (contentType.length() == length) {
            return true
        }
        if (contentType.indexOf(';', length) != length || contentType.indexOf(';', length + 1) != -1 ||
                contentType.indexOf(',', length) != -1) {
            return false
        }
        int parameter = length + 1
        while (parameter < contentType.length() && Character.isWhitespace(contentType.charAt(parameter))) {
            parameter++
        }
        contentType.regionMatches(true, parameter, CHARSET_PARAMETER, 0, CHARSET_PARAMETER.length())
    }
}
