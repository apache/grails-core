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
package testselection.example

import spock.lang.Specification

import grails.testing.services.ServiceUnitTest

class PricingServiceSpec extends Specification implements ServiceUnitTest<PricingService> {

    void 'a discount of #percent percent on #price is #expected'() {
        expect:
        service.discounted(price, percent) == expected

        where:
        price  | percent || expected
        10.00  | 0       || 10.00
        10.00  | 25      || 7.50
        9.99   | 10      || 8.99
    }

    void 'the sale label is the formatted discounted price'() {
        expect:
        service.saleLabel(20, 50) == '10.00'
    }
}
