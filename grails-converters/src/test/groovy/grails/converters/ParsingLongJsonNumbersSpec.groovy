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
package grails.converters

import org.springframework.context.ApplicationContext
import org.springframework.mock.web.MockHttpServletRequest

import spock.lang.Specification

import grails.core.DefaultGrailsApplication
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.web.converters.configuration.ConvertersConfigurationHolder
import org.grails.web.converters.configuration.ConvertersConfigurationInitializer

/** The legacy parser and pretty printer have their own rules for long numbers. */
class ParsingLongJsonNumbersSpec extends Specification {

    void "a number of up to 1000 characters is parsed as a number"() {
        expect:
        JSON.parse("{'value': ${'7' * 1000}}").value == new BigInteger('7' * 1000)
        JSON.parse("[${'7' * 1000}]")[0] == new BigInteger('7' * 1000)
        JSON.parse("{'value': -0.${'5' * 997}}").value == new BigDecimal('-0.' + '5' * 997)
    }

    void "an unquoted value of more than 1000 characters is parsed as a string"() {
        when:
        final object = JSON.parse("{'value': ${'7' * 1001}, 'other': 2.5}")
        final array = JSON.parse("[${'7' * 1001}, 2.5]")

        then:
        object.value == '7' * 1001
        object.value instanceof String
        object.other == 2.5d
        array[0] == '7' * 1001
        array[0] instanceof String
        array[1] == 2.5d
    }

    void "an unquoted value of more than 1000 characters in a request body is parsed as a string"() {
        given: 'a request with a JSON body'
        final request = new MockHttpServletRequest(contentType: 'application/json', characterEncoding: 'UTF-8')
        request.content = "{'value': ${'7' * 1001}, 'other': 2.5}".getBytes('UTF-8')

        when: 'the body is parsed, as request.JSON does'
        final json = JSON.parse(request)

        then:
        json.value == '7' * 1001
        json.value instanceof String
        json.other == 2.5d
    }

    void "pretty printing keeps a number of more than 1000 characters a number"() {
        expect: 'the text that pretty printing gave before the limit'
        new JSON(value).toString(true) == pretty

        where:
        value                                     | pretty
        [value: new BigInteger('7' * 1001)]       | '{"value": ' + '7' * 1001 + '}'
        [value: new BigDecimal('0.' + '5' * 999)] | '{"value": 0.' + '5' * 999 + '}'
        [new BigInteger('7' * 1001), 2]           | '[\n   ' + '7' * 1001 + ',\n   2\n]'
        [value: new BigInteger('7' * 1000)]       | '{"value": ' + '7' * 1000 + '}'
    }

    void "pretty printing keeps a text of more than 1000 digits a text"() {
        expect:
        new JSON([value: '7' * 1001]).toString(true) == '{"value": "' + '7' * 1001 + '"}'
    }

    void cleanup() {
        ConvertersConfigurationHolder.clear()
    }

    void setup() {
        final grailsApplication = new DefaultGrailsApplication()
        grailsApplication.config.setAt('grails.converters.json.legacy', true)
        grailsApplication.initialise()
        final mappingContext = new KeyValueMappingContext('json')
        grailsApplication.setApplicationContext(Stub(ApplicationContext) {
            getBean('grailsDomainClassMappingContext', MappingContext) >> mappingContext
        })
        grailsApplication.setMappingContext(mappingContext)
        final initializer = new ConvertersConfigurationInitializer()
        initializer.grailsApplication = grailsApplication
        initializer.initialize()
    }
}
