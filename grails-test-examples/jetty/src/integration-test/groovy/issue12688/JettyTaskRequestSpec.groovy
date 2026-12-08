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
package issue12688

import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Tag
import spock.util.concurrent.PollingConditions

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport

/**
 * Tasks started during a request on Jetty: a task that outlives the request runs outside it once Jetty is done with
 * it, and a task of asynchronous processing keeps the request although Jetty ends the dispatch that started it.
 */
@Integration
@Tag('http-client')
class JettyTaskRequestSpec extends Specification implements HttpClientSupport {

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task that outlives its request runs outside a request once the request has completed'() {
        when:
        def response = http('/taskRequest/outlive?run=outlive')

        then:
        response.assertEquals(200, 'started')

        and: 'the task read the live request, and binds as outside a request once it has completed'
        new PollingConditions(timeout: 30).eventually {
            Map seen = http('/taskRequest/seen').json()
            assert seen.outlive == [live: 'books', detached: true, title: 'Grails', bindingErrors: []]
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task of asynchronous processing still has the request'() {
        when:
        def response = http('/taskRequest/asynchronous?run=asynchronous')

        then:
        response.assertEquals(200, 'web request: true, model: books, run: asynchronous')
    }
}
