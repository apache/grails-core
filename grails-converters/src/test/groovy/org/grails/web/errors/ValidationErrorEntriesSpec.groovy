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
package org.grails.web.errors

import org.springframework.context.MessageSource
import org.springframework.context.NoSuchMessageException
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.context.support.DefaultMessageSourceResolvable
import org.springframework.context.support.DelegatingMessageSource
import org.springframework.context.support.StaticApplicationContext
import org.springframework.context.support.StaticMessageSource
import org.springframework.validation.FieldError
import org.springframework.validation.ObjectError
import spock.lang.Specification

class ValidationErrorEntriesSpec extends Specification {

    private final Locale locale = LocaleContextHolder.locale
    private final StaticMessageSource messages = new StaticMessageSource()

    void 'a source of unknown behavior receives the original error once'() {
        given:
        def source = Mock(MessageSource)
        def error = new FieldError('user', 'name', 'bad', false, ['user.invalid', 'invalid'] as String[], null, null)

        when:
        def entry = ValidationErrorEntries.toEntry(error, true, source)

        then:
        1 * source.getMessage({ it.is(error) }, locale) >> { throw new NoSuchMessageException('invalid') }
        0 * source._
        entry == [object: 'user', field: 'name', rejectedValue: 'bad', codes: ['user.invalid', 'invalid'], message: null]
    }

    void 'a later validation code wins over a custom single-code fallback'() {
        given:
        def source = new StaticMessageSource() {
            @Override
            protected String getDefaultMessage(String code) {
                'Fallback ' + code
            }
        }
        def error = new FieldError('book', 'title', null, false,
                ['book.title.required', 'required'] as String[], null, null)
        source.addMessage('required', locale, 'Required')

        expect:
        ValidationErrorEntries.toEntry(error, false, source).message == 'Required'
    }

    void 'a later translation wins even when the source uses codes as defaults'() {
        given:
        messages.useCodeAsDefaultMessage = useCode
        def error = new ObjectError('user', ['missing', 'invalid'] as String[], ['Sam'] as Object[], null)
        messages.addMessage('invalid', locale, 'Invalid {0}')

        expect:
        ValidationErrorEntries.toEntry(error, false, messages).message == 'Invalid Sam'

        where:
        useCode << [true, false]
    }

    void 'a delegating source that customizes only its lookup by code still resolves an error through its parent'() {
        given:
        messages.addMessage('required', locale, 'Required')
        def source = new CodeFallbackMessageSource(parentMessageSource: messages)
        def error = new FieldError('book', 'title', null, false,
                ['book.title.required', 'required'] as String[], null, null)

        expect:
        ValidationErrorEntries.toEntry(error, false, source).message == 'Required'
        source.codeLookups == 0
    }

    void 'a context that customizes only its lookup by code still resolves an error through its message source'() {
        given:
        def context = new CodeFallbackApplicationContext()
        context.addMessage('required', locale, 'Required')
        context.refresh()
        def error = new FieldError('book', 'title', null, false,
                ['book.title.required', 'required'] as String[], null, null)

        expect:
        ValidationErrorEntries.toEntry(error, false, context).message == 'Required'
        context.codeLookups == 0

        cleanup:
        context.close()
    }

    void 'defaults are formatted only when a source is supplied and nested misses retain the template'() {
        given:
        def error = new ObjectError('user', null, ['Sam'] as Object[], 'Invalid {0}')
        def nested = new DefaultMessageSourceResolvable('missing')
        def unresolved = new ObjectError('user', null, [nested] as Object[], 'Invalid {0}')

        expect:
        ValidationErrorEntries.toEntry(error, false).message == 'Invalid {0}'
        ValidationErrorEntries.toEntry(error, false, messages).message == 'Invalid Sam'
        ValidationErrorEntries.toEntry(unresolved, false, messages).message == 'Invalid {0}'
        ValidationErrorEntries.toEntry(new ObjectError('user', null), false, messages).message == null
    }

    private static class CodeFallbackMessageSource extends DelegatingMessageSource {

        int codeLookups

        @Override
        String getMessage(String code, Object[] args, String defaultMessage, Locale locale) {
            codeLookups++
            'Fallback ' + code
        }
    }

    private static class CodeFallbackApplicationContext extends StaticApplicationContext {

        int codeLookups

        @Override
        String getMessage(String code, Object[] args, String defaultMessage, Locale locale) {
            codeLookups++
            'Fallback ' + code
        }
    }
}
