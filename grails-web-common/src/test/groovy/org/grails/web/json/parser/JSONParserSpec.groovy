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
package org.grails.web.json.parser

import groovy.transform.CompileStatic
import org.grails.web.json.JSONObject
import spock.lang.Specification

import java.nio.charset.StandardCharsets

@CompileStatic
class JSONParserSpec extends Specification {

    void "Test JSONParser.parseJSON() for long array"() {
        given: "JSONParser with input stream containing large array data"
        def largeArray = generateByteArray(15000)
        def inputStream = getJsonObjectInputStream(largeArray)
        JSONParser jsonParser = new JSONParser(inputStream)
        def expectedArray = largeArray

        when: "parsing object with long array"
        JSONObject jsonElement = jsonParser.parseJSON() as JSONObject

        then: "data is parsed as expected"
        jsonElement
        byte[] actualArray = jsonElement.get('array') as byte[]
        expectedArray == actualArray
    }

    void "a number of more than 1000 characters is kept as a string"() {
        given:
        final parser = new JSONParser(new StringReader('{"value": ' + number + '}'))

        when:
        final value = (parser.parseJSON() as JSONObject).get('value')
        final type = value.getClass()

        then:
        type == String
        value == number

        where:
        number << ['1' * 1001, '-' + '1' * 1000, '1.' + '5' * 997 + 'e1', '0.' + '5' * 999]
    }

    void "a number of up to 1000 characters is converted as before"() {
        given:
        final parser = new JSONParser(new StringReader('{"value": ' + number + '}'))

        when:
        final value = (parser.parseJSON() as JSONObject).get('value')

        then:
        value == expected

        where:
        number                     | expected
        '1' * 1000                 | new BigInteger('1' * 1000)
        '-' + '1' * 999            | new BigInteger('-' + '1' * 999)
        '1.' + '5' * 996 + 'e1'    | new BigDecimal('1.' + '5' * 996 + 'e1')
        '0.' + '5' * 998           | Double.valueOf('0.' + '5' * 998)
        '123'                      | 123
        '12345678901'              | 12345678901L
    }

    void "a number of a million digits is kept as a string without being converted"() {
        given: 'a number that would take about 15 seconds to convert to a BigInteger'
        final digits = '7' * 1_000_000
        final parser = new JSONParser(new StringReader('{"value": ' + digits + '}'))

        when:
        final value = (parser.parseJSON() as JSONObject).get('value')

        then:
        value == digits
    }

    private static InputStream getJsonObjectInputStream(byte[] array) {
        String arrayObjectStr = "{\"array\": ${array}}"
        return new ByteArrayInputStream(arrayObjectStr.getBytes(StandardCharsets.UTF_8))
    }

    private static byte[] generateByteArray(int length) {
        byte[] byteArray = new byte[length]
        new Random().nextBytes(byteArray)
        byteArray
    }
}
