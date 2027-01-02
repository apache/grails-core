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
package testselection.example

import spock.lang.Specification

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport

@Integration
class AuthorControllerIntegrationSpec extends Specification implements HttpClientSupport {

    BookService bookService

    void setup() {
        Book.withNewTransaction {
            bookService.add('Emma', 'Jane Austen', 7.5)
        }
    }

    void cleanup() {
        Book.withNewTransaction {
            Book.list()*.delete(flush: true)
        }
    }

    void 'an author page renders the shared book summary template'() {
        when:
        def response = http('/author/show?name=Jane%20Austen')

        then:
        response.assertContains('<li class="book">Emma by Jane Austen</li>')
    }
}
