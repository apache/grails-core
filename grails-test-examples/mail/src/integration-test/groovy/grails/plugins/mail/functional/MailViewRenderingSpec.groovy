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

package grails.plugins.mail.functional

import com.icegreen.greenmail.util.GreenMailUtil
import jakarta.mail.internet.MimeMessage
import spock.lang.Issue
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import testapp1.GreenMailService
import testapp1.OrderService

@Integration
class MailViewRenderingSpec extends Specification implements HttpClientSupport {

    GreenMailService greenMailService
    OrderService orderService

    PollingConditions conditions = new PollingConditions(timeout: 15)

    def cleanup() {
        greenMailService.reset()
        orderService.failures.clear()
    }

    void "a mail sent during a request renders a relative view path under the request's controller"() {
        given:
        final email = 'during-request@example.com'

        when: 'the controller sends the mail, rendered from a view relative to its views'
        final response = http("/order/confirm?email=${email}")

        then:
        response.assertEquals(200, 'ok')

        and: "the mail is rendered from the controller's view"
        conditions.eventually {
            assert bodyOfMailTo(email) == 'Message from the order views is: confirmed'
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/17311')
    void 'an event subscriber sends a mail rendered from a view after the request that published the event has completed'() {
        given:
        final email = 'buyer@example.com'

        when: 'a request publishes the event, waits until the subscriber has started with its web request, and completes'
        final response = http("/order/checkout?email=${email}")

        then:
        response.assertEquals(200, 'ok')

        and: 'the subscriber sends the mail, rendered from the view'
        conditions.eventually {
            assert orderService.failures[email] == null
            assert bodyOfMailTo(email) == 'Message is: confirmed'
        }
    }

    @Issue('https://github.com/apache/grails-core/issues/17311')
    void 'an event subscriber sends a mail with an explicit locale, rendered from a view, after the request that published the event has completed'() {
        given:
        final email = 'english-buyer@example.com'

        when: 'a request publishes the event, waits until the subscriber has started with its web request, and completes'
        final response = http("/order/checkoutInEnglish?email=${email}")

        then:
        response.assertEquals(200, 'ok')

        and: 'the subscriber sends the mail, rendered from the view'
        conditions.eventually {
            assert orderService.failures[email] == null
            assert bodyOfMailTo(email) == 'Message is: confirmed'
        }
    }

    private String bodyOfMailTo(String email) {
        final message = greenMailService.greenMail.receivedMessages.find { MimeMessage received ->
            email in received.allRecipients*.toString()
        }
        message ? GreenMailUtil.getBody(message).trim() : null
    }
}
