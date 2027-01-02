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

import grails.testing.web.controllers.ControllerUnitTest
import org.grails.validation.ConstraintEvalUtils

/**
 * Pins what each way of binding binds for each class of {@link BindableMatrixFixtures}, in both data binding modes,
 * when no datastore maps the domain classes, as in a controller unit test that mocks none.
 * {@link BindableMatrixExpectations#NO_DATASTORE} holds the result of each row.
 */
class BindableMatrixNoDatastoreSpec extends Specification implements ControllerUnitTest<BindableMatrixController> {

    Closure doWithConfig() {{ config ->
        config['grails.gorm.default.constraints'] = {
            '*'(nullable: true)
            bcShared(maxSize: 50)
        }
        config['dataSources'] = [secondary: [url: 'jdbc:h2:mem:secondary']]
    }}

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
        BindableMatrix.check('NO_DATASTORE', row, BindableMatrix.measure(row, grailsApplication, controller, params),
                BindableMatrixExpectations.NO_DATASTORE)

        where:
        row << BindableMatrix.rows(BindableMatrix.FIXTURES.keySet().toList())
    }

    private static void clearValidateableCaches() {
        [BcCommand, BcSubCommand, BcDirectSubCommand, BcImportingCommand]*.clearConstraintsMapCache()
    }
}
