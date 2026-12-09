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

package testapp1

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

import grails.events.EventPublisher
import grails.events.annotation.Subscriber
import grails.plugins.mail.MailMessageBuilder
import grails.plugins.mail.MailService
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * Sends the confirmation of an order from an event subscriber, which the event bus runs on the promise executor,
 * once the request that published the event has completed.
 */
class OrderService implements EventPublisher {

    private static final long REQUEST_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(10)

    MailService mailService

    /**
     * The exceptions the subscribers failed with, by recipient, as the event bus only logs them.
     */
    final Map<String, Throwable> failures = new ConcurrentHashMap<>()

    void checkout(String email) {
        notify('checkout', email)
    }

    void checkoutInEnglish(String email) {
        notify('checkoutInEnglish', email)
    }

    @Subscriber('checkout')
    void sendConfirmation(String email) {
        sendAfterRequest(email) {
            to(email)
            subject('Order confirmation')
            body(view: '/mail/confirmation', model: [msg: 'confirmed'])
        }
    }

    @Subscriber('checkoutInEnglish')
    void sendConfirmationInEnglish(String email) {
        sendAfterRequest(email) {
            to(email)
            subject('Order confirmation')
            locale('en')
            body(view: '/mail/confirmation', model: [msg: 'confirmed'])
        }
    }

    private void sendAfterRequest(String email, @DelegatesTo(MailMessageBuilder) Closure mail) {
        try {
            awaitRequestRecycled()
            mailService.sendMail(mail)
        }
        catch (Throwable e) {
            failures[email] = e
            throw e
        }
    }

    // Like a subscriber that takes longer than the request that published its event
    private static void awaitRequestRecycled() {
        long deadline = System.nanoTime() + REQUEST_TIMEOUT_NANOS
        while (canReadRequest()) {
            if (System.nanoTime() - deadline > 0) {
                throw new IllegalStateException('The request that published the event was not recycled in time')
            }
            Thread.sleep(20)
        }
    }

    // Whether the subscriber can still read the request its task was submitted during, which it can no longer once
    // the container has recycled the request
    private static boolean canReadRequest() {
        final attributes = RequestContextHolder.requestAttributes
        if (!(attributes instanceof ServletRequestAttributes)) {
            return false
        }
        try {
            attributes.request.getAttribute(OrderService.name)
            return true
        }
        catch (IllegalStateException ignored) {
            return false
        }
    }
}
