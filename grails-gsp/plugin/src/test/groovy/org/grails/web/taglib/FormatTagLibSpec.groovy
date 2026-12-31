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
package org.grails.web.taglib

import java.math.RoundingMode

import org.springframework.context.MessageSource
import org.springframework.context.support.StaticMessageSource

import grails.testing.web.taglib.TagLibUnitTest
import org.grails.plugins.web.DefaultGrailsTagDateHelper
import org.grails.plugins.web.taglib.FormatTagLib
import spock.lang.IgnoreIf
import spock.lang.Specification

class FormatTagLibSpec extends Specification implements TagLibUnitTest<FormatTagLib> {

    void 'currency formatting keeps locale and rounding local to the call and sees updated messages'() {
        given:
        def messages = new StaticMessageSource()
        def tags = new FormatTagLib(messageSource: messages)
        def amount = { Locale locale, String rounding ->
            tags.formatNumber(number: 12.345G, type: 'currency', currencyCode: 'EUR',
                    currencySymbol: 'EUR', locale: locale, roundingMode: rounding,
                    minFractionDigits: 2, maxFractionDigits: 2)
        }

        expect:
        amount(Locale.US, 'HALF_UP') == 'EUR12.35'
        amount(Locale.GERMANY, 'HALF_EVEN').replace('\u00a0', ' ') == '12,34 EUR'
        amount(Locale.US, 'HALF_UP') == 'EUR12.35'
        tags.formatBoolean(boolean: true, locale: Locale.US) == 'True'

        when:
        messages.addMessage('boolean.true', Locale.US, 'Yes')

        then:
        tags.formatBoolean(boolean: true, locale: Locale.US) == 'Yes'
    }

    void 'default formats use only nullable lookups when both message keys are missing'() {
        given:
        MessageSource messages = Mock()
        def tags = new FormatTagLib(messageSource: messages, grailsTagDateHelper: new DefaultGrailsTagDateHelper())

        when:
        def yes = tags.formatBoolean(boolean: true, locale: Locale.US)
        def no = tags.formatBoolean(boolean: 'false', locale: Locale.US)
        def date = tags.formatDate(date: new Date(0), timeZone: 'UTC', locale: Locale.US)
        def number = tags.formatNumber(number: 12.3, locale: Locale.US)

        then:
        1 * messages.getMessage('boolean.true', null, null, Locale.US) >> null
        1 * messages.getMessage('default.boolean.true', null, null, Locale.US) >> null
        1 * messages.getMessage('boolean.false', null, null, Locale.US) >> null
        1 * messages.getMessage('default.boolean.false', null, null, Locale.US) >> null
        1 * messages.getMessage('date.format', null, null, Locale.US) >> null
        1 * messages.getMessage('default.date.format', null, null, Locale.US) >> null
        1 * messages.getMessage('number.format', null, null, Locale.US) >> null
        1 * messages.getMessage('default.number.format', null, null, Locale.US) >> null
        0 * messages._
        [yes, no, date, number] == ['True', 'False', '1970-01-01 00:00:00 UTC', '12']
    }

    void 'an empty translation and explicit labels do not trigger fallback lookups'() {
        given:
        MessageSource messages = Mock()
        def tags = new FormatTagLib(messageSource: messages)

        when:
        def translated = tags.formatBoolean(boolean: true, locale: 'fr_FR')
        def explicit = tags.formatBoolean(boolean: false, false: '')

        then:
        1 * messages.getMessage('boolean.true', null, null, Locale.FRANCE) >> ''
        0 * messages._
        translated == ''
        explicit == ''
    }

    void 'numbers are rounded by #roundingMode of type #roundingMode.class.simpleName'() {
        given:
        def tags = new FormatTagLib(messageSource: new StaticMessageSource())

        expect:
        tags.formatNumber(number: 2.5G, format: '0', locale: Locale.US, roundingMode: roundingMode) == expected

        where:
        roundingMode                        || expected
        BigDecimal.ROUND_HALF_UP            || '3'
        BigDecimal.ROUND_HALF_DOWN          || '2'
        (short) BigDecimal.ROUND_HALF_UP    || '3'
        (short) BigDecimal.ROUND_HALF_DOWN  || '2'
        (byte) BigDecimal.ROUND_HALF_UP     || '3'
        (byte) BigDecimal.ROUND_HALF_DOWN   || '2'
        RoundingMode.HALF_UP                || '3'
        RoundingMode.HALF_DOWN              || '2'
        'HALF_UP'                           || '3'
        "${'HALF'}_DOWN"                    || '2'
    }

    void 'a legacy rounding constant works in a page'() {
        expect:
        applyTemplate('<g:formatNumber number="${number}" format="0" locale="en_US" roundingMode="${mode}"/>',
                [number: 1.5G, mode: BigDecimal.ROUND_HALF_UP]) == '2'
    }

    void testFormatCurrency() {
        given:
        BigDecimal number = "3.12325678" as BigDecimal
        "3,12${new String([160] as char[])}€" == applyTemplate('<g:formatNumber type="currency" number="${number}" locale="fi_FI" />', [number: number])
    }

    @IgnoreIf({ jvm.isJava8() })
    void testFormatCurrencyWithCodeAndLocale() {
        given:
        BigDecimal number = "3.12325678" as BigDecimal

        expect:
        "3,12${new String([160] as char[])}\$" == applyTemplate('<g:formatNumber type="currency" currencyCode="USD" number="${number}" locale="fi_FI" />',  [number: number])
    }
}
