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
package grails.validation

import java.math.RoundingMode

import spock.lang.Specification

class ValidateableScaleSpec extends Specification {

    void "validate() rounds a BigDecimal to the scale of its scale constraint"() {
        given:
        final amounts = new ScaledAmounts(scale2: new BigDecimal(value))

        when:
        amounts.validate()

        then:
        amounts.scale2.equals(new BigDecimal(expected))

        where:
        value        | expected
        '12.345'     | '12.35'
        '12.344'     | '12.34'
        '-12.345'    | '-12.35'
        '9.995'      | '10.00'
        '0.005'      | '0.01'
        '0.007'      | '0.01'
        '0.0049'     | '0.00'
        '0.0004'     | '0.00'
        '-0.0004'    | '0.00'
        '0.00049999' | '0.00'
        '1E-1000'    | '0.00'
        '-1E-1000'   | '0.00'
        '1.5'        | '1.5'
        '1E+3'       | '1E+3'
    }

    void "validate() rounds a value of 1e-99999999 to zero without setScale"() {
        given: 'a value that setScale takes minutes to round'
        final amounts = new ScaledAmounts(scale2: new BigDecimal('1e-99999999'))

        when:
        amounts.validate()

        then:
        amounts.scale2.equals(new BigDecimal('0.00'))
    }

    void "validate() rounds a BigDecimal as setScale with RoundingMode.HALF_UP does"() {
        given: 'values of up to five digits with scales from 0 to 12, rounded to the scales 0 to 4'
        final unscaled = [1, 4, 5, 9, 10, 49, 50, 51, 99, 100, 499, 500, 501, 999, 4999, 5000, 9999, 49999, 50000, 99999]
        final values = (0..12).collectMany { int scale ->
            unscaled.collectMany { int digits -> [BigDecimal.valueOf(digits, scale), BigDecimal.valueOf(-digits, scale)] }
        }

        when:
        final mismatches = values.findAll { BigDecimal value ->
            final amounts = new ScaledAmounts(scale0: value, scale1: value, scale2: value, scale3: value, scale4: value)
            amounts.validate()
            (0..4).any { int scale ->
                final expected = value.scale() > scale ? value.setScale(scale, RoundingMode.HALF_UP) : value
                !amounts."scale$scale".equals(expected)
            }
        }

        then:
        values.size() == 520
        mismatches.empty
    }
}

class ScaledAmounts implements Validateable {

    BigDecimal scale0
    BigDecimal scale1
    BigDecimal scale2
    BigDecimal scale3
    BigDecimal scale4

    static constraints = {
        scale0 nullable: true, scale: 0
        scale1 nullable: true, scale: 1
        scale2 nullable: true, scale: 2
        scale3 nullable: true, scale: 3
        scale4 nullable: true, scale: 4
    }
}
