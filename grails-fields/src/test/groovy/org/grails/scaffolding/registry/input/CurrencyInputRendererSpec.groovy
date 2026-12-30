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
package org.grails.scaffolding.registry.input

import org.grails.scaffolding.ClosureCapture
import org.grails.scaffolding.ClosureCaptureSpecification
import org.grails.scaffolding.model.property.DomainProperty
import spock.lang.Shared
import spock.lang.Subject

@Subject(CurrencyInputRenderer)
class CurrencyInputRendererSpec extends ClosureCaptureSpecification {

    @Shared
    CurrencyInputRenderer renderer

    Locale originalDefaultLocale
    Map<Locale.Category, Locale> originalCategoryLocales

    void setup() {
        renderer = new CurrencyInputRenderer()
        originalDefaultLocale = Locale.default
        originalCategoryLocales = Locale.Category.values().collectEntries { [(it): Locale.getDefault(it)] }
    }

    void cleanup() {
        Locale.default = originalDefaultLocale
        originalCategoryLocales.each { category, locale -> Locale.setDefault(category, locale) }
    }

    void "test supports"() {
        given:
        DomainProperty property

        when:
        property = Mock(DomainProperty) {
            1 * getType() >> Currency
        }

        then:
        renderer.supports(property)
    }

    void "test option key and value"() {
        given:
        Currency currency = Currency.getInstance("USD")

        expect:
        renderer.getOptionKey(currency) == "USD"
        renderer.getOptionValue(currency) == "USD"
    }

    void "test default option uses the currency for the default locale"() {
        given:
        Locale.default = Locale.US

        expect:
        renderer.defaultOption == Currency.getInstance("USD")
    }

    void "test default option uses the Unicode currency override for the default locale"() {
        given:
        Locale.default = Locale.forLanguageTag("en-u-cu-usd")

        expect:
        renderer.defaultOption == Currency.getInstance("USD")
    }

    void "test default option is null when the default locale currency cannot be resolved"() {
        given:
        Locale.default = new Locale.Builder().setRegion("ZZ").build()

        expect:
        renderer.defaultOption == null
    }

    void "render selects only the available default currency for #languageTag"() {
        given:
        Locale.default = Locale.forLanguageTag(languageTag)

        when:
        ClosureCapture closureCapture = getClosureCapture(renderer.renderInput([:], Mock(DomainProperty)))

        then:
        closureCapture.calls[0].name == "select"
        def options = closureCapture.calls[0].findAll { it.name == "option" }
        options.any { it.args[1].value == "USD" }
        options.findAll { it.args[1].containsKey("selected") }.collect { it.args[1].value } == selected

        where:
        languageTag   | selected
        "en"          | []
        "en-AQ"       | []
        "ja-JP"       | []
        "en-u-cu-usd" | ["USD"]
    }
}
