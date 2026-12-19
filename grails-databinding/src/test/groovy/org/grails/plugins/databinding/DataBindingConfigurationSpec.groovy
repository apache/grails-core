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

import grails.databinding.converters.ValueConverter
import grails.web.databinding.DataBindingUtils
import grails.web.databinding.WebDataBinding
import org.grails.databinding.converters.web.LocaleAwareNumberConverter
import org.grails.testing.GrailsUnitTest
import org.springframework.core.annotation.Order
import org.springframework.validation.Errors
import spock.lang.PendingFeature
import spock.lang.Specification

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.time.Month
import java.time.ZoneId

@SuppressWarnings("GrMethodMayBeStatic")
class DataBindingConfigurationSpec extends Specification implements GrailsUnitTest, WebDataBinding {


    void setup() {
        defineBeans {
            myValueConverter1(MyValueConverter)
            myValueConverter2(MyValueConverter2)
            myDateValueConverter(MyDateValueConverter)
        }
    }

    void "test that grailsWebDataBinder exists"() {

        expect:
        grailsApplication.mainContext.containsBean("grailsWebDataBinder")
    }

    void "the number converters read the plain form of a number input first by default"() {
        when:
        def converters = grailsApplication.mainContext.getBeansOfType(LocaleAwareNumberConverter).values()

        then:
        converters*.targetType as Set == [Short, short, Integer, int, Long, long, Float, float, Double, double, BigDecimal, BigInteger] as Set
        converters.every { it.parsePlainNumbersFirst }
    }

    void "a decimal in the plain form of a number input binds to the number it is in German too"() {
        given:
        Locale defaultLocale = Locale.default
        Locale.default = Locale.GERMANY
        def amounts = new ParsePlainNumbersFirstConfigurationSpec.Amounts()

        when:
        amounts.properties = [ratio: '1280.5', total: '1.280,5', count: '1.280']

        then:
        amounts.ratio == 1280.5d
        amounts.total == new BigDecimal('1280.5')
        amounts.count == 1280

        cleanup:
        Locale.default = defaultLocale
    }

    void "an overflowing number bound to an indexed #kind property records a field error and still binds subsequent properties"() {
        given:
        def target = new IndexedAmounts()

        when:
        def bindingResult = DataBindingUtils.bindObjectToInstance(target, [(indexedProp): badValue, count: '42'])

        then:
        bindingResult == null
        target.count == 42
        target.errors.hasFieldErrors(indexedProp)
        !target.errors.hasGlobalErrors()

        where:
        kind    | indexedProp      | badValue
        'array' | 'arrayValues[0]' | '3000000000'
        'list'  | 'listValues[0]'  | '3000000000'
        'map'   | 'mapValues[a]'   | '3000000000'
    }

    void "test custom ValueConverter are ordered if defined with @Order"() {

        when:
        Map source = ["name": "John Doe", "prop": "test"]
        Person person = new Person()
        person.setProperties(source)

        then:
        person.prop.value == "test2"

    }

    void "test customize data binding for the types which have standard ValueConverters using @Order"() {
        when:
        Map source = ["name": "John Doe", "prop": "test", "dob": "12031990"]
        Person person = new Person()
        person.setProperties(source)

        then:
        person.prop.value == "test2"
        person.dob
        Month.MARCH == getMonth(person.dob)
    }

    private Month getMonth(Date date) {
        date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().getMonth()
    }

    static class IndexedAmounts implements WebDataBinding {
        Errors errors
        Integer count
        Integer[] arrayValues
        List<Integer> listValues
        Map<String, Integer> mapValues
    }

    @Order(value = 1)
    static class MyDateValueConverter implements ValueConverter {

        @Override
        boolean canConvert(Object value) {
            return value instanceof String
        }

        @Override
        Object convert(Object value) {
            if (value) {
                DateFormat formatter = new SimpleDateFormat("ddMMyyyy")
                return formatter.parse((String) value)
            }
            return value
        }

        @Override
        Class<?> getTargetType() {
            Date.class
        }
    }

    @Order(value = 2)
    static class MyValueConverter implements ValueConverter {

        @Override
        boolean canConvert(Object value) {
            return value instanceof String
        }

        @Override
        Object convert(Object value) {
            new MyCustomProp((String) value + "1")
        }

        @Override
        Class<?> getTargetType() {
            MyCustomProp.class
        }
    }

    @Order(value = 1)
    static class MyValueConverter2 implements ValueConverter {

        @Override
        boolean canConvert(Object value) {
            return value instanceof String
        }

        @Override
        Object convert(Object value) {
            new MyCustomProp((String) value + "2")
        }

        @Override
        Class<?> getTargetType() {
            MyCustomProp.class
        }
    }

    static class MyCustomProp {
        String value

        MyCustomProp(String value) {
            this.value = value
        }
    }

    static class Person implements WebDataBinding {
        String name
        Date dob
        MyCustomProp prop

        Person() {}
    }
}
