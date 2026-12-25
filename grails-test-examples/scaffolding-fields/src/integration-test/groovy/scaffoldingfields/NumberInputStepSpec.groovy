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
package scaffoldingfields

import grails.plugin.geb.ContainerGebSpec
import grails.testing.mixin.integration.Integration
import spock.lang.Unroll

/**
 * Browser functional tests verifying HTML5 step validation and form submission
 * for scaled numeric controls rendered by {@code <f:widget>}.
 */
@Integration
class NumberInputStepSpec extends ContainerGebSpec {

    def "untouched misaligned BigDecimal with aligned zero min submits when editing another field"() {
        given:
        go '/numberInputStep/edit'
        waitFor { title == 'Number Input Step Validation' }

        and: 'f:widget falls back to step="any" so the initial value 0.005 does not fail browser step validation'
        def amountInput = $('input[name="zeroMinMisaligned"]')
        assert amountInput.attr('type') == 'number'
        assert amountInput.attr('min') == '0'
        assert amountInput.attr('step') == 'any'
        assert amountInput.value() == '0.005'
        assert !js.exec('return document.querySelector("input[name=\'zeroMinMisaligned\']").validity.stepMismatch')

        when: 'the user edits only another field and submits the form'
        $('input[name="note"]').value('updated')
        $('#submit-zeroMinMisaligned').click()

        then: 'Chrome submits the form and Grails accepts and rounds the value to scale 2'
        waitFor { title == 'Number Input Step Result' }
        $('#result-valid').text() == 'true'
        $('#result-field').text() == 'zeroMinMisaligned'
        $('#result-note').text() == 'updated'
        $('#result-value').text() == '0.01'
        $('#result-errors').text() == '0'
    }

    def "aligned zero min and aligned initial BigDecimal retains scale step and accepts valid edits"() {
        given:
        go '/numberInputStep/edit'
        waitFor { title == 'Number Input Step Validation' }

        and:
        def amountInput = $('input[name="zeroMinAligned"]')
        assert amountInput.attr('type') == 'number'
        assert amountInput.attr('min') == '0'
        assert amountInput.attr('step') == '0.01'
        assert amountInput.value() == '0.05'

        when:
        amountInput.value('1.00')
        $('#submit-zeroMinAligned').click()

        then:
        waitFor { title == 'Number Input Step Result' }
        $('#result-valid').text() == 'true'
        $('#result-field').text() == 'zeroMinAligned'
        new BigDecimal($('#result-value').text()) == 1.00G
        $('#result-errors').text() == '0'
    }

    def "explicit step attribute is preserved even when min is aligned and initial value is misaligned"() {
        given:
        go '/numberInputStep/edit'
        waitFor { title == 'Number Input Step Validation' }

        when:
        def amountInput = $('input[name="zeroMinExplicitStep"]')

        then: 'explicit step="0.05" is emitted verbatim'
        amountInput.attr('type') == 'number'
        amountInput.attr('min') == '0'
        amountInput.attr('step') == '0.05'
        amountInput.value() == '0.005'
        js.exec('return document.querySelector("input[name=\'zeroMinExplicitStep\']").validity.stepMismatch') == true
    }

    @Unroll
    def "editing #fieldName from 0.5 to 1.00 submits cleanly across the high-scale step boundary (expected step=#expectedStep)"() {
        given:
        go '/numberInputStep/edit'
        waitFor { title == 'Number Input Step Validation' }

        and:
        def input = $("input[name='${fieldName}']")
        assert input.attr('type') == 'number'
        assert input.attr('step') == expectedStep
        assert input.value() == '0.5'

        when: 'the user replaces 0.5 with 1.00 and submits the form'
        input.value('1.00')
        assert !js.exec("return document.querySelector('input[name=\"${fieldName}\"]').validity.stepMismatch")
        $("#submit-${fieldName}").click()

        then: 'Chrome submits without stepMismatch and Grails binds and validates 1.00'
        waitFor { title == 'Number Input Step Result' }
        $('#result-valid').text() == 'true'
        $('#result-field').text() == fieldName
        new BigDecimal($('#result-value').text()) == 1.00G
        $('#result-errors').text() == '0'

        where:
        fieldName  | expectedStep
        'scale15'  | "0.${'0' * 14}1"
        'scale16'  | 'any'
        'scale19'  | 'any'
        'scale323' | 'any'
    }

    @Unroll
    def "range input for #fieldName preserves initial value #initialValue and submits cleanly"() {
        given:
        go '/numberInputStep/edit'
        waitFor { title == 'Number Input Step Validation' }

        and:
        def input = $("input[name='${fieldName}']")
        assert input.attr('type') == 'range'
        assert input.attr('step') == 'any'
        assert input.value() == initialValue

        when:
        $("#submit-${fieldName}").click()

        then:
        waitFor { title == 'Number Input Step Result' }
        $('#result-valid').text() == 'true'
        $('#result-field').text() == fieldName
        new BigDecimal($('#result-value').text()) == expectedBound
        $('#result-errors').text() == '0'

        where:
        fieldName         | initialValue | expectedBound
        'rangeMisaligned' | '0.005'      | 0.01G
        'rangeScale16'    | '0.5'        | 0.5G
    }
}
