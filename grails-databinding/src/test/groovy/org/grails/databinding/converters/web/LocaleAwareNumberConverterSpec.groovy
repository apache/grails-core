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
package org.grails.databinding.converters.web

import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll

class LocaleAwareNumberConverterSpec extends Specification {

    private Locale defaultLocale

    void setup() {
        defaultLocale = Locale.default
    }

    void cleanup() {
        Locale.default = defaultLocale
    }

    @Unroll
    void 'converts #targetType.simpleName value with ASCII minus for #locale'() {
        given:
        Locale.default = locale
        converter.targetType = targetType

        expect:
        converter.convert(value) == expectedValue

        where:
        locale                 | converter                                  | targetType | value     | expectedValue
        new Locale('nb', 'NO') | new LocaleAwareNumberConverter()           | Long       | '-1'      | -1L
        new Locale('nb', 'NO') | new LocaleAwareBigDecimalConverter()       | BigDecimal | '-1,25'   | new BigDecimal('-1.25')
        new Locale('nb', 'NO') | new LocaleAwareBigDecimalConverter()       | BigInteger | '-1'      | new BigInteger('-1')
        Locale.US              | new LocaleAwareNumberConverter()           | Long       | '-1'      | -1L
        Locale.US              | new LocaleAwareBigDecimalConverter()       | BigDecimal | '-1.25'   | new BigDecimal('-1.25')
        Locale.US              | new LocaleAwareBigDecimalConverter()       | BigInteger | '-1'      | new BigInteger('-1')
    }

    private static final Locale EN = Locale.ENGLISH
    private static final Locale DE = Locale.GERMANY
    private static final Locale FR = Locale.FRANCE
    private static final Locale DE_CH = Locale.forLanguageTag('de-CH')
    private static final List<Locale> LOCALES = [EN, DE, FR, DE_CH]
    // the grouping separators Java's NumberFormat uses in French and Swiss German
    private static final String NARROW_NO_BREAK_SPACE = ' '
    private static final String RIGHT_SINGLE_QUOTATION_MARK = '’'

    // the target type, what a number input submits, and the value it binds as in every locale
    private static final List<List> PLAIN_NUMBERS = [
            [Double, '1280.5', 1280.5d],
            [double, '0.5', 0.5d],
            [Double, '-1280.5', -1280.5d],
            [Double, '.5', 0.5d],
            [Double, '-.5', -0.5d],
            [Double, '1280', 1280d],
            [Double, '1.5e3', 1500d],
            [Double, '1.5E-3', 0.0015d],
            [Double, '2e+2', 200d],
            [Float, '1280.5', 1280.5f],
            [float, '-0.25', -0.25f],
            [BigDecimal, '1280.5', new BigDecimal('1280.5')],
            [BigDecimal, '0.1', new BigDecimal('0.1')],
            [BigDecimal, '-0.50', new BigDecimal('-0.50')],
            [BigDecimal, '1e3', new BigDecimal('1E+3')],
            [BigDecimal, '1E+3', new BigDecimal('1E+3')],
            [BigDecimal, ' 1280.5 ', new BigDecimal('1280.5')],
        [BigDecimal, '1e-1000', new BigDecimal('1e-1000')],
            [Integer, '1280', 1280],
            [int, '-1280', -1280],
            [Long, '1000000', 1000000L],
            [long, ' 42 ', 42L],
            [Short, '-1280', (short) -1280],
            [short, '1280', (short) 1280],
            [BigInteger, '1280', new BigInteger('1280')],
            [BigInteger, '-12345678901234567890', new BigInteger('-12345678901234567890')],
    ]

    private static LocaleAwareNumberConverter converterFor(Class targetType, boolean parsePlainNumbersFirst = true) {
        def converter = targetType in [BigDecimal, BigInteger] ? new LocaleAwareBigDecimalConverter() : new LocaleAwareNumberConverter()
        converter.targetType = targetType
        converter.parsePlainNumbersFirst = parsePlainNumbersFirst
        converter
    }

    @Issue('https://github.com/apache/grails-core/issues/14212')
    void "the plain number #value that a number input submits binds to #targetType.simpleName as #expected in #locale"() {
        given:
        Locale.default = locale

        when:
        def result = converterFor(targetType).convert(value)

        then:
        result == expected
        result.getClass() == expected.getClass()

        where:
        [locale, row] << [LOCALES, PLAIN_NUMBERS].combinations()
        targetType = row[0]
        value = row[1]
        expected = row[2]
    }

    void "#value binds to #targetType.simpleName as #expected in #locale"() {
        given:
        Locale.default = locale

        expect:
        converterFor(targetType).convert(value) == expected

        where:
        locale | targetType | value                                       || expected
        // localized numbers that are not in the plain form are parsed in the locale
        EN     | Double     | '1,280.5'                                   || 1280.5d
        DE     | Double     | '1.280,5'                                   || 1280.5d
        DE     | Double     | '-1.280,5'                                  || -1280.5d
        DE     | Double     | '0,5'                                       || 0.5d
        FR     | Double     | "1${NARROW_NO_BREAK_SPACE}280,5"            || 1280.5d
        FR     | Double     | '0,5'                                       || 0.5d
        DE_CH  | Double     | "1${RIGHT_SINGLE_QUOTATION_MARK}280.5"      || 1280.5d
        DE     | BigDecimal | '1.280,5'                                   || new BigDecimal('1280.5')
        FR     | BigDecimal | "1${NARROW_NO_BREAK_SPACE}280,5"            || new BigDecimal('1280.5')
        DE_CH  | BigDecimal | "1${RIGHT_SINGLE_QUOTATION_MARK}280.5"      || new BigDecimal('1280.5')
        EN     | Integer    | '1,280'                                     || 1280
        DE     | Long       | '1.000.000'                                 || 1000000L
        FR     | Integer    | "1${NARROW_NO_BREAK_SPACE}280"              || 1280
        DE_CH  | Integer    | "1${RIGHT_SINGLE_QUOTATION_MARK}280"        || 1280
        DE     | BigInteger | '1.280'                                     || new BigInteger('1280')
        // 1.280 is an integral number in German, but a decimal one in the plain form of a number input
        DE     | Integer    | '1.280'                                     || 1280
        DE     | Double     | '1.280'                                     || 1.28d
        DE     | BigDecimal | '1.280'                                     || new BigDecimal('1.280')
        // what a German number input submits for 1280.5, which the locale reads as 12805
        DE     | Double     | '1280.5'                                    || 1280.5d
        DE     | Double     | '0.5'                                       || 0.5d
        DE     | BigDecimal | '-0.5'                                      || new BigDecimal('-0.5')
        // what a French number input submits, which the locale does not read all of
        FR     | Double     | '1280.5'                                    || 1280.5d
        FR     | BigDecimal | '-0.5'                                      || new BigDecimal('-0.5')
        // an exponent in the form NumberFormat reads, not HTML's, for an integral type
        EN     | Long       | '1E3'                                       || 1000L
    }

    void "#value is not a number for #targetType.simpleName in #locale"() {
        given:
        Locale.default = locale

        when:
        converterFor(targetType).convert(value)

        then:
        thrown(NumberFormatException)

        where:
        locale | targetType | value
        EN     | Double     | 'abc'
        DE     | Double     | '1280.5x'
        FR     | Double     | '1.280,5'
        EN     | BigDecimal | '1..5'
        EN     | Double     | '1,280,5.5.5'
        EN     | Integer    | '12a'
        DE     | Long       | '--5'
        // out of range for the type, rather than a value that wrapped around
        EN     | Integer    | '3000000000'
        DE     | Short      | '40000'
        EN     | Long       | '9223372036854775808'
        // beyond the range of the type, rather than an infinity
        EN     | Double     | '1e400'
        DE     | Float      | '-1e39'
        // a scale beyond 1000 either way, as for a number in a JSON request body
        EN     | BigDecimal | '1e-1001'
        DE     | BigDecimal | '1e1001'
    }

    void "without parsePlainNumbersFirst every number is parsed in the locale, so #value binds to #targetType.simpleName as #expected in #locale"() {
        given:
        Locale.default = locale

        expect:
        converterFor(targetType, false).convert(value) == expected

        where:
        locale | targetType | value     || expected
        DE     | Double     | '1280.5'  || 12805d
        DE     | Double     | '0.5'     || 5d
        DE     | BigDecimal | '1280.5'  || new BigDecimal('12805')
        DE     | Double     | '1.280'   || 1280d
        DE     | BigDecimal | '1.280'   || new BigDecimal('1280')
        DE     | Double     | '1.280,5' || 1280.5d
        EN     | Double     | '1280.5'  || 1280.5d
        DE     | Integer    | '1.280'   || 1280
        EN     | Integer    | '-1280'   || -1280
    }

    void "without parsePlainNumbersFirst a plain number the locale does not read all of is not a number: #value in #locale"() {
        given:
        Locale.default = locale

        when:
        converterFor(targetType, false).convert(value)

        then:
        thrown(NumberFormatException)

        where:
        locale | targetType | value
        FR     | Double     | '1280.5'
        FR     | BigDecimal | '-0.5'
        EN     | Double     | '1e3'
    }

    void "#value at the edge of the range of #targetType.simpleName binds as #expected"() {
        given:
        Locale.default = EN

        expect:
        converterFor(targetType).convert(value) == expected

        where:
        targetType | value                   || expected
        Integer    | '2147483647'            || Integer.MAX_VALUE
        int        | '-2147483648'           || Integer.MIN_VALUE
        Long       | '9223372036854775807'   || Long.MAX_VALUE
        long       | '-9223372036854775808'  || Long.MIN_VALUE
        Short      | '32767'                 || Short.MAX_VALUE
        short      | '-32768'                || Short.MIN_VALUE
        Byte       | '127'                   || Byte.MAX_VALUE
        byte       | '-128'                  || Byte.MIN_VALUE
        Double     | '1.7976931348623157e308' || Double.MAX_VALUE
        Float      | '3.4028235e38'          || Float.MAX_VALUE
        BigInteger | '9' * 1000              || new BigInteger('9' * 1000)
        BigDecimal | '9' * 1000              || new BigDecimal('9' * 1000)
        BigDecimal | '0.' + '9' * 998        || new BigDecimal('0.' + '9' * 998)
    }

    void "#value just beyond the range of #targetType.simpleName is not a number"() {
        given:
        Locale.default = EN

        when:
        converterFor(targetType).convert(value)

        then:
        thrown(NumberFormatException)

        where:
        targetType | value
        Integer    | '2147483648'
        int        | '-2147483649'
        Long       | '9223372036854775808'
        long       | '-9223372036854775809'
        Short      | '32768'
        short      | '-32769'
        Byte       | '128'
        byte       | '-129'
        Double     | '1.8e308'
        Float      | '3.5e38'
        BigInteger | '9' * 1001
        BigDecimal | '9' * 1001
        BigDecimal | '0.' + '9' * 999
    }

    @Timeout(10)
    void "a text of #length digits is rejected quickly for #targetType.simpleName"() {
        given:
        Locale.default = EN
        String value = '1' * length

        when:
        converterFor(targetType).convert(value)

        then:
        thrown(NumberFormatException)

        where:
        targetType << [Integer, int, Long, long, Short, Byte, BigInteger, BigDecimal, Double, double, Float]
        length = 2_000_000
    }

    void "blank text '#value' converts to null for boxed #targetType.simpleName (parsePlainNumbersFirst=#parsePlain)"() {
        given:
        Locale.default = EN
        def converter = converterFor(targetType)
        converter.parsePlainNumbersFirst = parsePlain

        expect:
        converter.convert(value) == null

        where:
        [targetType, value, parsePlain] << [
                [Short, Integer, Long, Float, Double, BigInteger, BigDecimal],
                ['', '   '],
                [true, false]
        ].combinations()
    }

    void "blank text '#value' is rejected for primitive #targetType.simpleName (parsePlainNumbersFirst=#parsePlain)"() {
        given:
        Locale.default = EN
        def converter = converterFor(targetType, parsePlain)

        when:
        converter.convert(value)

        then:
        thrown(NumberFormatException)

        where:
        [targetType, value, parsePlain] << [
                [short, int, long, float, double],
                ['', '   '],
                [true, false]
        ].combinations()
    }
}
