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
package org.grails.plugins.databinding

import grails.web.databinding.WebDataBinding
import org.grails.config.PropertySourcesConfig
import org.grails.databinding.converters.web.LocaleAwareNumberConverter
import org.grails.testing.GrailsUnitTest
import spock.lang.Specification

class ParsePlainNumbersFirstConfigurationSpec extends Specification implements GrailsUnitTest {

    private Locale defaultLocale

    Closure doWithConfig() {{ PropertySourcesConfig config ->
        config.merge([grails: [databinding: [parsePlainNumbersFirst: false]]])
    }}

    void setup() {
        defaultLocale = Locale.default
    }

    void cleanup() {
        Locale.default = defaultLocale
    }

    void "grails.databinding.parsePlainNumbersFirst: false reaches every number converter"() {
        when:
        def converters = grailsApplication.mainContext.getBeansOfType(LocaleAwareNumberConverter).values()

        then:
        converters.size() == 12
        converters.every { !it.parsePlainNumbersFirst }
    }

    void "with grails.databinding.parsePlainNumbersFirst: false a decimal is bound in the locale, as before Grails 9"() {
        given:
        Locale.default = Locale.GERMANY
        def amounts = new Amounts()

        when:
        amounts.properties = [ratio: '1280.5', total: '1.280,5', count: '1.280']

        then:
        amounts.ratio == 12805d
        amounts.total == new BigDecimal('1280.5')
        amounts.count == 1280
    }

    static class Amounts implements WebDataBinding {
        Double ratio
        BigDecimal total
        Integer count
    }
}
