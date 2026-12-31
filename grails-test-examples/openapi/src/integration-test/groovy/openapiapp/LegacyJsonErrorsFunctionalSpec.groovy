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
 * Confirms the validation errors an application answers with, and how they are described, with the settings that keep
 * the JSON of Grails 9.
 */
@Integration
@TestPropertySource(properties = [
        'grails.web.rendering.json.spring=false',
        'grails.converters.json.legacy=true',
        'grails.databinding.json.jackson=false'
])
class LegacyJsonErrorsFunctionalSpec extends Specification implements HttpClientSupport {

    void 'a failed validation answers with the errors as Grails 9 wrote them, as described'() {
        given:
        Map document = http('/v3/api-docs').json()
        Map content = (Map) document.paths['/books'].post.responses['422'].content
        Map described = (Map) document.components.schemas.ValidationErrors
        Map item = (Map) described.get('properties').errors.items

        when:
        def response = httpPostJson('/books', '{"genre":"poetry"}').assertStatus(422)
        Map errors = response.json()

        then: 'as JSON rather than as a problem'
        content.keySet() == ['application/json'] as Set
        content['application/json'].schema.'$ref' == '#/components/schemas/ValidationErrors'
        !document.components.schemas.containsKey('ValidationProblem')
        response.headers().firstValue('Content-Type').get().startsWith('application/json')

        and: 'with the rejected value of each error'
        errors.keySet() == described.get('properties').keySet()
        errors.errors.any { Map error -> error.'rejected-value' == 'poetry' }
        errors.errors.every { Map error ->
            item.get('properties').keySet().containsAll(error.keySet()) && error.keySet().containsAll(item.required)
        }
    }

    void 'the validation errors are described apart from a class of that name a Spring MVC endpoint returns'() {
        when:
        Map shelf = http('/v3/api-docs/shelf').json()

        then: 'the class keeps its name, as the Spring MVC endpoint describes it'
        shelf.paths['/spring/checks'].post.responses['200'].content['application/json'].schema.'$ref' ==
                '#/components/schemas/ValidationErrors'
        shelf.components.schemas.ValidationErrors.get('properties').keySet() == ['count', 'problems'] as Set

        and: 'the Grails endpoints answer a failed validation with the errors, under the name of their class'
        shelf.paths['/books'].post.responses['422'].content['application/json'].schema.'$ref' ==
                '#/components/schemas/grails.validation.ValidationErrors'
        shelf.components.schemas['grails.validation.ValidationErrors'].get('properties').errors
    }
}
