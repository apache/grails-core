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
package org.grails.web.binding.bindable

import spock.lang.Specification
import spock.lang.Unroll

import grails.testing.gorm.DataTest
import grails.testing.web.controllers.ControllerUnitTest
import org.grails.validation.ConstraintEvalUtils

/**
 * Pins what each way of binding binds for each class of {@link BindableMatrixFixtures}, in both data binding modes,
 * when the domain classes are mapped by the in-memory datastore of a unit test. Each row is bound on a fresh
 * instance; {@link BindableMatrix} describes a row and {@link BindableMatrixExpectations#DATA_TEST} holds the
 * result of each.
 */
class BindableMatrixDataTestSpec extends Specification implements ControllerUnitTest<BindableMatrixController>, DataTest {

    static final List<String> DOMAINS = BindableMatrix.FIXTURES.findAll { it.value.domain }.keySet().toList()

    Closure doWithConfig() {{ config ->
        config['grails.gorm.default.constraints'] = {
            '*'(nullable: true)
            bcShared(maxSize: 50)
        }
        config['dataSources'] = [secondary: [url: 'jdbc:h2:mem:secondary']]
    }}

    Class<?>[] getDomainClassesToMock() {
        DOMAINS.collect { BindableMatrix.FIXTURES[it].type } as Class<?>[]
    }

    void setup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        clearValidateableCaches()
    }

    void cleanup() {
        ConstraintEvalUtils.clearDefaultConstraints()
        clearValidateableCaches()
    }

    @Unroll
    void 'binding #row'() {
        expect:
        BindableMatrix.check('DATA_TEST', row, BindableMatrix.measure(row, grailsApplication, controller, params),
                BindableMatrixExpectations.DATA_TEST)

        where:
        row << BindableMatrix.rows(BindableMatrix.FIXTURES.keySet().toList())
    }

    private static void clearValidateableCaches() {
        [BcCommand, BcSubCommand, BcDirectSubCommand, BcImportingCommand]*.clearConstraintsMapCache()
    }
}
