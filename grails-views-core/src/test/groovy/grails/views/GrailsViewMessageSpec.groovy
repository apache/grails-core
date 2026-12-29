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
import org.springframework.context.support.DefaultMessageSourceResolvable
import org.springframework.context.support.StaticMessageSource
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

    void 'a resolvable without a default supplies a fallback before lookup'() {
        given:
        def source = Mock(MessageSource)
        template.messageSource = source
        def error = new DefaultMessageSourceResolvable(['specific', 'general'] as String[])

        when:
        def message = view.g.message(error: error)

        then:
        1 * source.getMessage({ it.codes == error.codes && it.defaultMessage == 'specific' }, Locale.FRANCE) >> 'specific'
        0 * source._
        message == 'specific'
        error.defaultMessage == null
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
}
