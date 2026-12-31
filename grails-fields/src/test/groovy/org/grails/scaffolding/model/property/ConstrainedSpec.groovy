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
package org.grails.scaffolding.model.property

import grails.gorm.validation.DisplayType

import spock.lang.Specification

class ConstrainedSpec extends Specification {

    void 'without constraints everything is optional and displayed'() {
        given:
        def constrained = new Constrained(null)

        expect:
        !constrained.nullable
        !constrained.blank
        constrained.display
        constrained.displayType == null
        constrained.displayInput
        constrained.displayOutput
        constrained.order == 0
        !constrained.hasAppliedConstraint('nullable')
        constrained.callMethod('isNullable', null) == null
    }

    void 'the constraints of the property are passed on'() {
        given:
        def constraints = Stub(grails.gorm.validation.Constrained) {
            isNullable() >> true
            isBlank() >> true
            getOrder() >> 3
            getDisplayType() >> DisplayType.INPUT_ONLY
            hasAppliedConstraint('inList') >> true
        }
        def constrained = new Constrained(constraints)

        expect:
        constrained.nullable
        constrained.blank
        constrained.order == 3
        constrained.displayType == DisplayType.INPUT_ONLY
        constrained.displayInput
        !constrained.displayOutput
        constrained.hasAppliedConstraint('inList')
        !constrained.hasAppliedConstraint('range')
    }
}
