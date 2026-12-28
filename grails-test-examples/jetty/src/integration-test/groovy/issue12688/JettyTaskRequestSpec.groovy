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
 * it, and a task of asynchronous processing keeps the request although Jetty ends the dispatch that started it, as
 * tasks keep it while the error page answers a request whose dispatch Jetty ended before it.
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
        response.assertEquals(200, 'dispatch ended: true, web request: true, model: books, run: asynchronous')
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'tasks keep the request while the error page answers an error the action sent, and run outside it once it has completed'() {
        when: 'the action sends an error, which Jetty answers with the error page once it has ended the dispatch of the action'
        final response = http('/taskRequest/answeredByErrorPage?run=answeredByErrorPage')

        then:
        response.assertEquals(418, 'answered by the error page')

        and: 'a task started before the error and a task the error page started read the request while the error page answered'
        new PollingConditions(timeout: 30).eventually {
            final seen = http('/taskRequest/seen').json()
            assert seen.answeredByErrorPage == [
                    beforeError: [live: 'books', detached: true],
                    fromErrorPage: [live: 'books', detached: true]
            ]
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'tasks keep the request while the error page answers an exception, and run outside it once it has completed'() {
        when: 'a filter fails once it has started tasks, and Jetty answers the exception with the error page once it has ended the dispatch'
        final response = http('/taskRequest/failedInFilter?run=failedInFilter')

        then:
        response.assertEquals(418, 'answered by the error page')

        and: 'a task started before the exception, a task that only started once Jetty had ended the dispatch, before the error page, and a task the error page started read the request while the error page answered'
        new PollingConditions(timeout: 30).eventually {
            final seen = http('/taskRequest/seen').json()
            assert seen.failedInFilter == [
                    beforeError: [live: 'books', detached: true],
                    betweenDispatches: [afterDispatchEnded: true, startedBeforeErrorPage: true, live: 'books', detached: true],
                    fromErrorPage: [live: 'books', detached: true]
            ]
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/15851')
    void 'a task has the request while a listener of the application cleans up after it, and runs outside it once that is done'() {
        when: 'the request queues a task, which a listener ordered ahead of the default lets read the request once Jetty has ended the request'
        final response = http('/taskRequest/readDuringCleanup?run=readDuringCleanup')

        then:
        response.assertEquals(200, 'queued')

        and: 'the task read the request while the listener cleaned up, and runs outside it once the listener is done'
        new PollingConditions(timeout: 30).eventually {
            final seen = http('/taskRequest/seen').json()
            assert seen.readDuringCleanup == [cleanup: true, live: 'books', detached: true]
        }
    }
}
