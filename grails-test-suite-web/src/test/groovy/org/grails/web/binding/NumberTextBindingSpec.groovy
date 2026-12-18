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
package org.grails.web.binding

import grails.artefact.Artefact
import grails.testing.web.controllers.ControllerUnitTest
import grails.validation.Validateable
import spock.lang.Specification

class NumberTextBindingSpec extends Specification implements ControllerUnitTest<NumberTextController> {

    void "a form field of more than 1000 characters is a type mismatch of a BigDecimal, a BigInteger or a Number property"() {
        given:
        request.method = 'POST'
        params.note = 'n'
        params[property] = value

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then: 'the number is not bound, the other property is'
        numbers.note == 'n'
        numbers[property] == null
        'typeMismatch' in numbers.errors.getFieldError(property).codes

        where:
        property | value
        'amount' | '1' * 1001
        'amount' | '0.' + '5' * 999
        'count'  | '1' * 1001
        'total'  | '1' * 1001
    }

    void "a form field of 400,000 digits is a type mismatch without being converted"() {
        given: 'fields of 400 KB, which took about 2.5 seconds to convert to a BigDecimal or a Number, and 5 to a BigInteger'
        request.method = 'POST'
        params.amount = '5' * 400_000
        params.count = '5' * 400_000
        params.total = '5' * 400_000

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then:
        numbers.amount == null
        numbers.count == null
        numbers.total == null
        'typeMismatch' in numbers.errors.getFieldError('amount').codes
        'typeMismatch' in numbers.errors.getFieldError('count').codes
        'typeMismatch' in numbers.errors.getFieldError('total').codes
    }

    void "a repeated form field or an array field of 400,000 digits is a type mismatch without being converted"() {
        given: 'fields of 400 KB, which took as long to convert as the first of repeated fields or to an array'
        request.method = 'POST'
        params.amount = ['5' * 400_000, '2'] as String[]
        params.count = ['5' * 400_000, '2'] as String[]
        params.total = ['5' * 400_000, '2'] as String[]
        params.amountArray = '5' * 400_000
        params.countArray = ['5' * 400_000] as String[]
        params.totalArray = '5' * 400_000

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then:
        numbers.amount == null
        numbers.count == null
        numbers.total == null
        numbers.amountArray == null
        numbers.countArray == null
        numbers.totalArray == null
        'typeMismatch' in numbers.errors.getFieldError('amount').codes
        'typeMismatch' in numbers.errors.getFieldError('count').codes
        'typeMismatch' in numbers.errors.getFieldError('total').codes
        'typeMismatch' in numbers.errors.getFieldError('amountArray').codes
        'typeMismatch' in numbers.errors.getFieldError('countArray').codes
        'typeMismatch' in numbers.errors.getFieldError('totalArray').codes
    }

    void "a form field of up to 1000 characters is bound to a BigDecimal, a BigInteger or a Number property as before"() {
        given:
        request.method = 'POST'
        params[property] = value

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then:
        !numbers.hasErrors()
        numbers[property] == expected

        where:
        property | value                          | expected
        'amount' | '1' * 1000                     | new BigDecimal('1' * 1000)
        'amount' | '12.5'                         | new BigDecimal('12.5')
        'amount' | ['1' * 1000, '2'] as String[] | new BigDecimal('1' * 1000)
        'count'  | '1' * 1000                     | new BigInteger('1' * 1000)
        'total'  | '1' * 1000                     | new BigDecimal('1' * 1000)
    }

    void "a repeated form field with a value of more than 1000 characters is a type mismatch of a BigDecimal, a BigInteger or a Number property"() {
        given:
        request.method = 'POST'
        params.note = 'n'
        params[property] = values as String[]

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then: 'whichever value is the long one'
        numbers.note == 'n'
        numbers[property] == null
        'typeMismatch' in numbers.errors.getFieldError(property).codes

        where:
        property | values
        'amount' | ['1' * 1001, '2']
        'amount' | ['2', '1' * 1001]
        'count'  | ['1' * 1001, '2']
        'total'  | ['1' * 1001, '2']
    }

    void "a form field of more than 1000 characters is a type mismatch of a BigDecimal[], a BigInteger[] or a Number[] property, as an invalid number is"() {
        given:
        request.method = 'POST'
        params.note = 'n'
        params[property] = value

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then:
        numbers.note == 'n'
        numbers[property] == null
        'typeMismatch' in numbers.errors.getFieldError(property).codes

        where:
        property      | value
        'amountArray' | '1' * 1001
        'amountArray' | 'abc'
        'amountArray' | ['1' * 1001, '2'] as String[]
        'amountArray' | ['abc', '2'] as String[]
        'amountArray' | '2,' + '1' * 1001
        'amountArray' | '2,abc'
        'countArray'  | '1' * 1001
        'countArray'  | 'abc'
        'totalArray'  | '1' * 1001
        'totalArray'  | 'abc'
    }

    void "a form field of up to 1000 characters, or of parts of up to 1000 separated by commas, is bound to a BigDecimal[], a BigInteger[] or a Number[] property as before"() {
        given:
        request.method = 'POST'
        params[property] = value

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then:
        !numbers.hasErrors()
        numbers[property] as List == expected

        where:
        property      | value                            | expected
        'amountArray' | '1' * 1000                       | [new BigDecimal('1' * 1000)]
        'amountArray' | ['1' * 1000, '2.5'] as String[] | [new BigDecimal('1' * 1000), new BigDecimal('2.5')]
        'amountArray' | '1' * 600 + ',' + '2' * 600      | [new BigDecimal('1' * 600), new BigDecimal('2' * 600)]
        'countArray'  | '1' * 1000                       | [new BigInteger('1' * 1000)]
        'totalArray'  | '1' * 1000                       | [new BigDecimal('1' * 1000)]
    }

    void "form fields of a list with an element of more than 1000 characters are a type mismatch, as with an invalid number"() {
        given:
        request.method = 'POST'
        params[property] = ['1.5', element] as String[]

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then: 'the element before it is kept'
        numbers[property] == [new BigDecimal('1.5')]
        'typeMismatch' in numbers.errors.getFieldError(property).codes

        where:
        property  | element
        'amounts' | '1' * 1001
        'amounts' | 'abc'
        'totals'  | '1' * 1001
        'totals'  | 'abc'
    }

    void "an indexed form field of more than 1000 characters is not converted, as an invalid number is not"() {
        given:
        request.method = 'POST'
        params[property + '[0]'] = element

        when:
        final numbers = controller.bindParams().numbers as TextNumberCommand

        then:
        !numbers[property]

        where:
        property  | element
        'amounts' | '1' * 1001
        'amounts' | 'abc'
        'totals'  | '1' * 1001
        'totals'  | 'abc'
    }

    void "a quoted JSON value of more than 1000 characters is a type mismatch of a BigDecimal, a BigInteger or a Number property"() {
        given:
        request.method = 'POST'
        request.json = '{"note": "n", "amount": "' + '1' * 1001 + '", "count": "' + '1' * 1001 +
                '", "total": "' + '1' * 1001 + '"}'

        when: 'request.JSON is bound with bindData, or the body is bound to a command object'
        final numbers = controller."${action}"().numbers as TextNumberCommand

        then:
        numbers.note == 'n'
        numbers.amount == null
        numbers.count == null
        numbers.total == null
        'typeMismatch' in numbers.errors.getFieldError('amount').codes
        'typeMismatch' in numbers.errors.getFieldError('count').codes
        'typeMismatch' in numbers.errors.getFieldError('total').codes

        where:
        action << ['bindJson', 'bindCommand']
    }

    void "a text of more than 1000 characters in a JSON array is a type mismatch of a BigDecimal, a BigInteger or a Number property, or of an array or a list of one of them"() {
        given:
        request.method = 'POST'
        request.json = '{"note": "n", "' + property + '": ' + json.replace('TEXT', '"' + '1' * 1001 + '"') + '}'

        when: 'request.JSON is bound with bindData, or the body is bound to a command object'
        final numbers = controller."${action}"().numbers as TextNumberCommand

        then:
        numbers.note == 'n'
        !numbers[property]
        'typeMismatch' in numbers.errors.getFieldError(property).codes

        where:
        [action, property, json] << [['bindJson', 'bindCommand'], [
                ['amount', '[TEXT]'],
                ['amount', '[[TEXT]]'],
                ['count', '[TEXT]'],
                ['total', '[TEXT]'],
                ['amountArray', '[TEXT]'],
                ['amountArray', '[[TEXT]]'],
                ['countArray', '[TEXT]'],
                ['totalArray', '[TEXT]'],
                ['amounts', '[[TEXT]]'],
                ['totals', '[[TEXT]]'],
        ]].combinations().collect { actionName, row -> [actionName] + row }
    }

    void "a text of up to 1000 characters in a JSON array is bound as before"() {
        given:
        request.method = 'POST'
        request.json = '{"' + property + '": ' + json.replace('TEXT', '"' + '1' * 1000 + '"') + '}'

        when:
        final numbers = controller."${action}"().numbers as TextNumberCommand

        then:
        !numbers.hasErrors()
        numbers[property] == expected

        where:
        [action, property, json, expected] << [['bindJson', 'bindCommand'], [
                ['amount', '[TEXT]', new BigDecimal('1' * 1000)],
                ['amountArray', '[TEXT, "2.5"]', [new BigDecimal('1' * 1000), new BigDecimal('2.5')] as BigDecimal[]],
                ['totals', '[TEXT]', [new BigDecimal('1' * 1000)]],
        ]].combinations().collect { actionName, row -> [actionName] + row }
    }
}

class TextNumberCommand implements Validateable {

    String note
    BigDecimal amount
    BigInteger count
    Number total
    BigDecimal[] amountArray
    BigInteger[] countArray
    Number[] totalArray
    List<BigDecimal> amounts
    List<Number> totals

    static constraints = {
        note nullable: true
        amount nullable: true
        count nullable: true
        total nullable: true
        amountArray nullable: true
        countArray nullable: true
        totalArray nullable: true
        amounts nullable: true
        totals nullable: true
    }
}

@Artefact('Controller')
class NumberTextController {

    def bindParams() {
        final bound = new TextNumberCommand()
        bindData(bound, params)
        [numbers: bound]
    }

    def bindJson() {
        final bound = new TextNumberCommand()
        bindData(bound, request.JSON)
        [numbers: bound]
    }

    def bindCommand(TextNumberCommand numbers) {
        [numbers: numbers]
    }
}
