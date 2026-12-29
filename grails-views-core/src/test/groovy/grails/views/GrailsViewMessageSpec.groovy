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
package grails.views

import org.springframework.context.MessageSource
import org.springframework.context.MessageSourceResolvable
import org.springframework.context.NoSuchMessageException
import org.springframework.context.support.DefaultMessageSourceResolvable
import org.springframework.context.support.GenericApplicationContext
import org.springframework.context.support.StaticMessageSource
import org.springframework.validation.FieldError
import spock.lang.Specification

class GrailsViewMessageSpec extends Specification {

    private final GrailsViewTemplate template = new GrailsViewTemplate(MessageView)
    private final MessageView view = new MessageView(viewTemplate: template, locale: Locale.FRANCE)

    void 'string errors and messages use a nullable lookup and preserve empty translations'() {
        given:
        def source = Mock(MessageSource)
        template.messageSource = source

        when:
        def missing = view.g.message(error: 'unknown')
        def empty = view.g.message(message: 'empty')

        then:
        1 * source.getMessage('unknown', null, null, Locale.FRANCE) >> null
        1 * source.getMessage('empty', null, null, Locale.FRANCE) >> ''
        0 * source._
        missing == 'unknown'
        empty == ''
    }

    void 'a later validation code wins over a custom single-code fallback'() {
        given:
        def source = new StaticMessageSource() {
            @Override
            protected String getDefaultMessage(String code) {
                'Fallback ' + code
            }
        }
        template.messageSource = source
        def error = new FieldError('book', 'title', null, false,
                ['book.title.required', 'required'] as String[], null, null)
        source.addMessage('required', Locale.FRANCE, 'Required')

        expect:
        view.g.message(error: error) == 'Required'
    }

    void 'resolvable messages use all codes before falling back to a template or the literal first code'() {
        given:
        def source = new StaticMessageSource()
        template.messageSource = source
        def codes = ['unknown.{0}', 'hello'] as String[]
        def args = ['Sam'] as Object[]
        def error = new DefaultMessageSourceResolvable(codes, args)
        def withDefault = new DefaultMessageSourceResolvable(codes, args, 'Default {0}')

        expect:
        view.g.message(error: error) == 'unknown.{0}'
        view.g.message(message: withDefault) == 'Default Sam'

        when:
        source.addMessage('hello', Locale.FRANCE, 'Bonjour {0}')

        then:
        view.g.message(error: error) == 'Bonjour Sam'
        view.g.message(code: 'hello', args: ['Sam']) == 'Bonjour Sam'
        view.g.message(code: 'other', default: 'Fallback') == 'Fallback'
    }

    void 'a source of unknown behavior receives the original resolvable once'() {
        given:
        def source = Mock(MessageSource)
        template.messageSource = source
        def error = new DefaultMessageSourceResolvable(['specific', 'general'] as String[])

        when:
        def message = view.g.message(error: error)

        then:
        1 * source.getMessage({ it.is(error) }, Locale.FRANCE) >> { throw new NoSuchMessageException('general') }
        0 * source._
        message == 'specific'
    }

    void 'a source that translates by field receives the original error #via with the default message #defaultMessage'() {
        given:
        def context = via == 'through a context' ? contextWith(source) : null
        template.messageSource = context ?: source

        expect:
        view.g.message(error: new FieldError('book', 'title', null, false, ['required'] as String[], null, defaultMessage)) == 'Title is required'

        cleanup:
        context?.close()

        where:
        [source, via, defaultMessage] << [
                [new FieldMessageSource(), new FieldDefaultMessageSource()],
                ['directly', 'through a context'],
                [null, 'Default title message']
        ].combinations()
    }

    void 'a source that translates by field still falls back for an error it does not know'() {
        given:
        template.messageSource = new FieldMessageSource()

        expect:
        view.g.message(error: new FieldError('book', 'author', null, false, ['required'] as String[], null, defaultMessage)) == expected

        where:
        defaultMessage           || expected
        null                     || 'required'
        'Default author message' || 'Default author message'
    }

    void 'an error without any message is looked up without an exception'() {
        given:
        def messages = new RecordingMessageSource()
        template.messageSource = messages
        def codes = ['book.title.required', 'required'] as String[]

        expect:
        view.g.message(error: new FieldError('book', 'title', null, false, codes, null, null)) == 'book.title.required'
        messages.defaultChecks == codes.length
    }

    void 'an error without codes or a default message has no message'() {
        given:
        template.messageSource = new StaticMessageSource()

        expect:
        view.g.message(error: new DefaultMessageSourceResolvable(codes, null, null)) == null

        where:
        codes << [null, [] as String[]]
    }

    void 'an unresolved nested argument retains the outer error code'() {
        given:
        template.messageSource = new StaticMessageSource()
        def nested = new DefaultMessageSourceResolvable('missing')
        def error = new DefaultMessageSourceResolvable(['invalid'] as String[], [nested] as Object[], 'Bad {0}')

        expect:
        view.g.message(error: error) == 'invalid'
    }

    private static class MessageView extends AbstractWritableScript {

        @Override
        Object run() { null }

        @Override
        Writer doWrite(Writer writer) { writer }
    }

    private static GenericApplicationContext contextWith(MessageSource source) {
        def context = new GenericApplicationContext()
        context.beanFactory.registerSingleton('messageSource', source)
        context.refresh()
        context
    }

    /** Translates by the field of an error, which its codes alone do not carry. */
    private static class FieldMessageSource implements MessageSource {

        @Override
        String getMessage(String code, Object[] args, String defaultMessage, Locale locale) { defaultMessage }

        @Override
        String getMessage(String code, Object[] args, Locale locale) { throw new NoSuchMessageException(code, locale) }

        @Override
        String getMessage(MessageSourceResolvable resolvable, Locale locale) {
            if (resolvable instanceof FieldError && resolvable.objectName == 'book' && resolvable.field == 'title') {
                return 'Title is required'
            }
            if (resolvable.defaultMessage != null) {
                return resolvable.defaultMessage
            }
            throw new NoSuchMessageException(resolvable.codes[0], locale)
        }
    }

    /** Spring declares the lookup of a resolvable final, so its subclasses customize the default message. */
    private static class FieldDefaultMessageSource extends StaticMessageSource {

        @Override
        protected String getDefaultMessage(MessageSourceResolvable resolvable, Locale locale) {
            resolvable instanceof FieldError && resolvable.field == 'title' ?
                    'Title is required' :
                    super.getDefaultMessage(resolvable, locale)
        }
    }

    /** Nullable lookups check the flag per miss. A resolvable checks it only once after all codes miss. */
    private static class RecordingMessageSource extends StaticMessageSource {

        int defaultChecks

        @Override
        protected boolean isUseCodeAsDefaultMessage() {
            defaultChecks++
            super.isUseCodeAsDefaultMessage()
        }
    }
}
