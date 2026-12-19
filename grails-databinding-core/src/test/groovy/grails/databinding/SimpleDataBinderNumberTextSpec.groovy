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
package grails.databinding

import grails.databinding.errors.BindingError
import grails.databinding.events.DataBindingListenerAdapter
import org.grails.databinding.converters.ConversionService
import spock.lang.Specification

class SimpleDataBinderNumberTextSpec extends Specification {

    void "a text of more than 1000 characters is not converted to a BigDecimal, a BigInteger or a Number"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property): value]), listener)

        then: 'the property is not set and gets a binding error'
        texts[property] == null
        bindingErrors*.propertyName == [property]
        bindingErrors[0].rejectedValue == value
        bindingErrors[0].cause instanceof NumberFormatException

        where:
        property          | value
        'bigDecimalValue' | '1' * 1001
        'bigDecimalValue' | '0.' + '5' * 999
        'bigDecimalValue' | '-' + '1' * 1000
        'bigDecimalValue' | '1' * 999 + 'e1'
        'bigIntegerValue' | '1' * 1001
        'numberValue'     | '1' * 1001
    }

    void "a text of more than 1000 characters in an array or a list is not given to the conversion service"() {
        given:
        final conversionService = Mock(ConversionService)
        final binder = new SimpleDataBinder(conversionService: conversionService)
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property): value]), listener)

        then: 'the property gets a binding error before the conversion service is asked'
        0 * conversionService._
        texts[property] == null
        bindingErrors*.propertyName == [property]
        bindingErrors[0].cause instanceof NumberFormatException

        where:
        property          | value
        'bigDecimalValue' | ['1' * 1001, '2'] as String[]
        'bigDecimalValue' | ['2', '1' * 1001] as String[]
        'bigIntegerValue' | ['1' * 1001]
        'numberValue'     | [['1' * 1001]]
        'bigDecimalArray' | '1' * 1001
        'bigDecimalArray' | '2,' + '1' * 1001
        'bigIntegerArray' | ['1' * 1001] as String[]
        'numberArray'     | [['1' * 1001]]
    }

    void "texts of up to 1000 characters in an array or a list, and a text of parts of up to 1000 separated by commas, are given to the conversion service as before"() {
        given:
        final conversionService = Mock(ConversionService)
        final binder = new SimpleDataBinder(conversionService: conversionService)
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property): value]), listener)

        then:
        1 * conversionService.canConvert(value.getClass(), type) >> true
        1 * conversionService.convert(value, type) >> converted
        bindingErrors.empty
        texts[property].is(converted)

        where:
        property          | type         | value                         | converted
        'bigDecimalValue' | BigDecimal   | ['1' * 1000, '2'] as String[] | new BigDecimal('1' * 1000)
        'bigDecimalArray' | BigDecimal[] | '1' * 600 + ',' + '2' * 600   | [new BigDecimal('1' * 600), new BigDecimal('2' * 600)] as BigDecimal[]
        'numberArray'     | Number[]     | [['1' * 1000]]                | [new BigDecimal('1' * 1000)] as Number[]
    }

    void "an element of more than 1000 characters is not converted to a BigDecimal or a BigInteger, as an invalid number is not"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property): value]), listener)

        then: 'the elements before it are kept and the property gets a binding error'
        texts[property] == expected
        bindingErrors*.propertyName == [property]
        bindingErrors[0].cause instanceof NumberFormatException

        where:
        property      | value                       | expected
        'bigDecimals' | ['1.5', '1' * 1001, '2.5']  | [new BigDecimal('1.5')]
        'bigDecimals' | ['1.5', 'abc', '2.5']       | [new BigDecimal('1.5')]
        'bigIntegers' | ['1' * 1001]                | []
        'bigIntegers' | ['abc']                     | []
    }

    void "an indexed element of more than 1000 characters fails the binding without being converted, as an invalid number does"() {
        given:
        final binder = new SimpleDataBinder()
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property + '[0]'): value]))

        then:
        final e = thrown(NumberFormatException)
        e.message.contains(message)

        where:
        property      | value      | message
        'bigDecimals' | '1' * 1001 | 'A text of 1001 characters is not converted to a BigDecimal'
        'bigDecimals' | 'abc'      | 'Character a is neither a decimal digit number'
        'bigIntegers' | '1' * 1001 | 'A text of 1001 characters is not converted to a BigInteger'
    }

    void "an indexed element of more than 1000 characters reports a binding error when a listener is supplied"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property + '[0]'): value]), listener)

        then:
        bindingErrors*.propertyName == [property + '[0]']
        bindingErrors[0].cause instanceof NumberFormatException
        bindingErrors[0].cause.message.contains(message)

        where:
        property      | value      | message
        'bigDecimals' | '1' * 1001 | 'A text of 1001 characters is not converted to a BigDecimal'
        'bigDecimals' | 'abc'      | 'Character a is neither a decimal digit number'
        'bigIntegers' | '1' * 1001 | 'A text of 1001 characters is not converted to a BigInteger'
    }

    void "a text of up to 1000 characters is converted to a BigDecimal or a BigInteger as before"() {
        given:
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property): value]), listener)

        then:
        bindingErrors.empty
        texts[property] == expected

        where:
        property          | value                | expected
        'bigDecimalValue' | '1' * 1000           | new BigDecimal('1' * 1000)
        'bigDecimalValue' | '0.' + '5' * 998     | new BigDecimal('0.' + '5' * 998)
        'bigDecimalValue' | '12.5'               | new BigDecimal('12.5')
        'bigIntegerValue' | '1' * 1000           | new BigInteger('1' * 1000)
        'bigDecimals'     | ['1.5', '1' * 1000]  | [new BigDecimal('1.5'), new BigDecimal('1' * 1000)]
    }

    void "a text of a million digits is not converted"() {
        given: 'a text that would take about 15 seconds to convert to a BigDecimal and more to a BigInteger'
        final binder = new SimpleDataBinder()
        final bindingErrors = []
        final listener = new DataBindingListenerAdapter() {
            void bindingError(BindingError error, errors) {
                bindingErrors << error
            }
        }
        final digits = '7' * 1_000_000
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([bigDecimalValue: digits, bigIntegerValue: digits]), listener)

        then:
        texts.bigDecimalValue == null
        texts.bigIntegerValue == null
        bindingErrors*.propertyName.sort() == ['bigDecimalValue', 'bigIntegerValue']
    }

    void "a text of more than 1000 characters is bound to a property of another type as before"() {
        given:
        final binder = new SimpleDataBinder()
        final texts = new NumberTexts()

        when:
        binder.bind(texts, new SimpleMapDataBindingSource([(property): '1' * 1001]))

        then:
        texts[property] == '1' * 1001

        where:
        property << ['stringValue', 'objectValue']
    }
}

class NumberTexts {
    BigDecimal bigDecimalValue
    BigInteger bigIntegerValue
    Number numberValue
    BigDecimal[] bigDecimalArray
    BigInteger[] bigIntegerArray
    Number[] numberArray
    String stringValue
    Object objectValue
    List<BigDecimal> bigDecimals
    List<BigInteger> bigIntegers
}
