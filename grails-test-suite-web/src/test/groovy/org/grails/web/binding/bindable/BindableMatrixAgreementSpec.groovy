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

/**
 * Pins that a class binds the same whether a datastore maps it or not: each row of the data binding matrix binds the
 * same properties, and Grails computes the same lists, in a test that maps the domain classes, where their constraints
 * are read from their validators, as in one that maps none, where they are evaluated from their blocks.
 */
class BindableMatrixAgreementSpec extends Specification {

    void 'every row of the matrix binds the same with a datastore as without one'() {
        expect:
        BindableMatrixExpectations.DATA_TEST.keySet() == BindableMatrixExpectations.NO_DATASTORE.keySet()
        BindableMatrixExpectations.DATA_TEST.findAll { key, value -> BindableMatrixExpectations.NO_DATASTORE[key] != value } == [:]
    }
}
