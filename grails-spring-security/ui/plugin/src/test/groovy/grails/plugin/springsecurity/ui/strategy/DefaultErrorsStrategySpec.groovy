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
package grails.plugin.springsecurity.ui.strategy

import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.context.support.StaticMessageSource
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.Errors
import spock.lang.Specification
import spock.lang.Unroll

import grails.plugin.springsecurity.ui.CommandObject

/**
 * The default error handling, which needs a message source and no UI service.
 */
class DefaultErrorsStrategySpec extends Specification {

    StaticMessageSource messageSource = new StaticMessageSource()
    DefaultErrorsStrategy strategy = new DefaultErrorsStrategy(messageSource: messageSource)

    void setup() {
        messageSource.addMessage 'book.title.blank', LocaleContextHolder.locale, 'Title is required'
    }

    void 'a bean with validation errors is discarded and its transaction rolled back, and its errors are resolved with the message source'() {
        given:
        def book = new ErrorsBook(title: '')
        book.errors.rejectValue 'title', 'book.title.blank'
        def status = new SimpleTransactionStatus()

        when:
        strategy.handleValidationErrors book, 'a source', 'saveBook', status

        then:
        book.discards == 1
        status.rollbackOnly

        and:
        strategy.beanErrors(book) == '\n\tTitle is required'
    }

    @Unroll
    void 'an exception with #description rolls the transaction back and discards the bean unless it is a command object'() {
        given:
        def status = new SimpleTransactionStatus()

        when:
        strategy.handleException new IllegalStateException('boom'), bean, [title: 'x'], 'a source', 'saveBook', status

        then:
        status.rollbackOnly
        discards(bean) == expectedDiscards

        where:
        description           | bean                          || expectedDiscards
        'a domain class bean' | new ErrorsBook(attached: true) || 1
        'a command object'    | new ErrorsCommand()           || 0
        'no bean'             | null                          || 0
    }

    void 'an exception outside a transaction leaves the bean alone'() {
        given:
        def book = new ErrorsBook(attached: true)

        when:
        strategy.handleException new IllegalStateException('boom'), book, null, 'a source', 'sendMail', null

        then:
        book.discards == 0
    }

    @Unroll
    void '#description is attached: #expected'() {
        expect:
        strategy.isAttached(bean) == expected

        where:
        description                  | bean                           || expected
        'an attached bean'           | new ErrorsBook(attached: true)  || true
        'a detached bean'            | new ErrorsBook(attached: false) || false
        'a command object'           | new ErrorsCommand()             || false
        'no bean'                    | null                            || false
    }

    void 'a command object is not discarded when its transaction is rolled back'() {
        given:
        def command = new ErrorsCommand()
        def status = new SimpleTransactionStatus()

        when:
        strategy.rollbackAndDiscard command, status

        then:
        command.discards == 0
        status.rollbackOnly
    }

    private static int discards(bean) {
        bean == null ? 0 : bean.discards
    }
}

class ErrorsBook {

    String title
    boolean attached
    int discards
    Errors errors = new BeanPropertyBindingResult(this, 'book')

    void discard() {
        discards++
    }

    @Override
    String toString() {
        "ErrorsBook($title)"
    }
}

class ErrorsCommand implements CommandObject {

    int discards

    void discard() {
        discards++
    }
}
