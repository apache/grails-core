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
package org.apache.grails.common.aot

import org.springframework.aot.AotDetector
import org.springframework.context.aot.AbstractAotProcessor
import org.springframework.core.SpringProperties

import spock.lang.Specification
import spock.lang.Unroll

/**
 * Covers how an application tells that it is being processed ahead of time, or runs on what that generated, from the
 * flags Spring sets around its processing and reads when the application starts.
 */
class AheadOfTimeProcessingSpec extends Specification {

    void cleanup() {
        SpringProperties.setProperty(AbstractAotProcessor.AOT_PROCESSING, null)
        SpringProperties.setProperty(AotDetector.AOT_ENABLED, null)
    }

    void 'an application started as it was compiled is neither generating code nor told why'() {
        expect:
        !AheadOfTimeProcessing.generatingCode
        AheadOfTimeProcessing.describeAheadOfTimeStart() == null
    }

    @Unroll
    void 'an application #how is told so'() {
        given:
        SpringProperties.setProperty(flag, 'true')

        expect:
        AheadOfTimeProcessing.generatingCode == generating
        AheadOfTimeProcessing.describeAheadOfTimeStart() == described

        where:
        how                                                       | flag                                | generating || described
        'being processed ahead of time'                           | AbstractAotProcessor.AOT_PROCESSING | true       || 'the application is being processed ahead of time'
        'running on the bean definitions generated ahead of time' | AotDetector.AOT_ENABLED             | false      || 'the application runs on the bean definitions generated ahead of time'
    }
}
