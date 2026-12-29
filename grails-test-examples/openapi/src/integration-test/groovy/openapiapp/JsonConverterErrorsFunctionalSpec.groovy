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
package openapiapp

import org.springframework.test.context.TestPropertySource
import spock.lang.Specification

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport

/**
 * Confirms the validation errors an application answers with, and how they are described, where it has the JSON
 * converter rather than Spring MVC write JSON.
 */
@Integration
@TestPropertySource(properties = 'grails.web.rendering.json.spring=false')
class JsonConverterErrorsFunctionalSpec extends Specification implements HttpClientSupport {

    void 'a failed validation answers with the errors the JSON converter writes, as described'() {
        given:
        Map document = http('/v3/api-docs').json()
        Map content = (Map) document.paths['/books'].post.responses['422'].content
        Map described = (Map) document.components.schemas.JsonValidationErrors
        Map item = (Map) described.get('properties').errors.items

        when:
        def response = httpPostJson('/books', '{"genre":"poetry"}').assertStatus(422)
        Map errors = response.json()

        then: 'as JSON rather than as a problem'
        content.keySet() == ['application/json'] as Set
        content['application/json'].schema.'$ref' == '#/components/schemas/JsonValidationErrors'
        !document.components.schemas.containsKey('ValidationProblem')
        response.headers().firstValue('Content-Type').get().startsWith('application/json')

        and: 'with the codes of each error'
        errors.keySet() == ['errors'] as Set
        errors.errors
        errors.errors.every { Map error ->
            error.codes && item.get('properties').keySet().containsAll(error.keySet()) &&
                    error.keySet().containsAll(item.required)
        }
    }
}
