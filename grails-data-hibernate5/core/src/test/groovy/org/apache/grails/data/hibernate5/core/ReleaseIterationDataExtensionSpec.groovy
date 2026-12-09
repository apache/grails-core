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
package org.apache.grails.data.hibernate5.core

import org.spockframework.runtime.model.IterationInfo
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Stepwise

/**
 * The iterations of a feature hold the data values of their rows while they run, and release them once they have
 * run, through {@link ReleaseIterationDataExtension}.
 */
@Stepwise
class ReleaseIterationDataExtensionSpec extends Specification {

    @Shared
    List<IterationInfo> iterations = []

    void 'the iteration of row #row holds the values of its row while it runs'() {
        when:
        iterations << specificationContext.currentIteration

        then:
        specificationContext.currentIteration.dataValues.toList() == [row, query, expected]
        query.call() == expected

        where:
        row | query       || expected
        1   | { 'first' }  || 'first'
        2   | { 'second' } || 'second'
    }

    void 'the iterations that ran no longer hold the values of their rows'() {
        expect:
        iterations.size() == 2
        iterations.every { IterationInfo iteration -> iteration.dataValues.every { it == null } }
    }
}
