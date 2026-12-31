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

import grails.compiler.GrailsCompileStatic
import grails.validation.Validateable
import grails.web.Controller

@Controller
@GrailsCompileStatic
class NumberInputStepController {

    def edit() {
        NumberInputStepCommand command = new NumberInputStepCommand(
                note: 'initial',
                zeroMinMisaligned: 0.005G,
                zeroMinAligned: 0.05G,
                zeroMinExplicitStep: 0.005G,
                scale15: 0.5G,
                scale16: 0.5G,
                scale19: 0.5G,
                scale323: 0.5G,
                rangeMisaligned: 0.005G,
                rangeScale16: 0.5G
        )
        [command: command]
    }

    def submit(NumberInputStepCommand command) {
        String submittedField = params.submittedField as String
        boolean valid = command.validate()
        Object boundValue = submittedField ? command.getProperty(submittedField) : null
        render(view: 'result', model: [
                valid         : valid,
                submittedField: submittedField,
                boundValue    : boundValue instanceof BigDecimal ? ((BigDecimal) boundValue).toPlainString() : boundValue?.toString(),
                note          : command.note,
                errorCount    : command.errors.errorCount
        ])
    }
}

@GrailsCompileStatic
class NumberInputStepCommand implements Validateable {

    String note
    BigDecimal zeroMinMisaligned
    BigDecimal zeroMinAligned
    BigDecimal zeroMinExplicitStep
    BigDecimal scale15
    BigDecimal scale16
    BigDecimal scale19
    BigDecimal scale323
    BigDecimal rangeMisaligned
    BigDecimal rangeScale16

    static constraints = {
        note nullable: true
        zeroMinMisaligned nullable: true, min: BigDecimal.ZERO, scale: 2
        zeroMinAligned nullable: true, min: BigDecimal.ZERO, scale: 2
        zeroMinExplicitStep nullable: true, min: BigDecimal.ZERO, scale: 2
        scale15 nullable: true, scale: 15
        scale16 nullable: true, scale: 16
        scale19 nullable: true, scale: 19
        scale323 nullable: true, scale: 323
        rangeMisaligned nullable: true, range: 0.0G..1.0G, scale: 2
        rangeScale16 nullable: true, range: 0.0G..1.0G, scale: 16
    }
}
