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
package org.grails.web.converters.jackson

import java.util.function.Supplier

import tools.jackson.databind.json.JsonMapper

import org.springframework.context.MessageSource
import org.springframework.context.MessageSourceResolvable
import org.springframework.context.NoSuchMessageException
import org.springframework.context.support.GenericApplicationContext
import org.springframework.context.support.StaticMessageSource
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.FieldError
import org.springframework.validation.MapBindingResult
import org.springframework.validation.ObjectError

import spock.lang.Specification

class ConverterJsonModuleSpec extends Specification {

    void 'a module created #description writes validation errors with their default messages'() {
        given:
        def mapper = JsonMapper.builder().addModule(new ConverterJsonModule(messageSource)).build()
        def errors = new BeanPropertyBindingResult(new Object(), 'book')
        errors.addError(new ObjectError('book', ['book.invalid'] as String[], null, 'Book is invalid'))

        expect:
        mapper.writeValueAsString(errors) == '{"errors":[{"object":"book","codes":["book.invalid"],"message":"Book is invalid"}]}'

        where:
        description                                  | messageSource
        'without a message source'                   | null
        'with a supplier that has no message source' | { -> null } as Supplier<MessageSource>
    }

    void 'a source that translates by field receives the original error #via with the default message #defaultMessage'() {
        given:
        def context = null
        if (via == 'through a context') {
            source = context = contextWith(source)
        }
        else if (via == 'through a child context') {
            context = contextWith(source)
            source = new GenericApplicationContext(context)
            source.refresh()
        }

        expect:
        serialize(source, new FieldError('book', 'title', null, false, ['required'] as String[], null, defaultMessage))
                .errors[0].message == 'Title is required'

        cleanup:
        if (source instanceof GenericApplicationContext) {
            source.close()
        }
        context?.close()

        where:
        [source, via, defaultMessage] << [
                [new FieldMessageSource(), new FieldDefaultMessageSource()],
                ['directly', 'through a context', 'through a child context'],
                [null, 'Default title message']
        ].combinations()
    }

    void 'a source that translates by field still falls back for an error it does not know'() {
        expect:
        serialize(new FieldMessageSource(), new FieldError('book', 'author', null, false, ['required'] as String[], null, defaultMessage))
                .errors[0].message == defaultMessage

        where:
        defaultMessage << [null, 'Default author message']
    }

    void 'an error without any message is looked up without an exception #description'() {
        given:
        def messages = new RecordingMessageSource()
        def context = contextWith(messages)
        def codes = ['book.title.required', 'required'] as String[]

        when:
        def json = serialize(throughContext ? context : messages, new FieldError('book', 'title', null, false, codes, null, null))

        then:
        json.errors[0].message == null
        messages.missingCodes == ['book.title.required', 'required']

        cleanup:
        context.close()

        where:
        description         | throughContext
        'directly'          | false
        'through a context' | true
    }

    private static Map serialize(MessageSource source, FieldError error) {
        def mapper = JsonMapper.builder().addModule(new ConverterJsonModule({ source } as Supplier<MessageSource>)).build()
        def errors = new MapBindingResult([:], 'book')
        errors.addError(error)
        mapper.readValue(mapper.writeValueAsString(errors), Map)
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

    /** Records the codes without a message. Spring's own lookup of a resolvable asks for the first one only. */
    private static class RecordingMessageSource extends StaticMessageSource {

        final List<String> missingCodes = []

        @Override
        protected String getDefaultMessage(String code) {
            missingCodes << code
            super.getDefaultMessage(code)
        }
    }
}
