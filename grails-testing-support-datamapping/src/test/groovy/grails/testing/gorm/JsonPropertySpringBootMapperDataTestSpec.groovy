/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package grails.testing.gorm

import java.time.LocalDate

import spock.lang.Issue
import spock.lang.Specification

import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration

/**
 * A unit test that mocks a domain class in an application context with Spring Boot's {@code JsonMapper}, as a Grails
 * application has, stores a JSON property as Spring Boot's mapper writes JSON. In a map, a date and an enum therefore
 * come back as the text that mapper writes for them.
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class JsonPropertySpringBootMapperDataTestSpec extends Specification implements DataTest {

    private static final Date AT = new Date(1_700_000_000_000L)

    @Override
    Set<Class<?>> getConfigurationClasses() {
        [JacksonAutoConfiguration] as Set<Class<?>>
    }

    Class<?>[] getDomainClassesToMock() {
        [JsonDataTestMapperItem] as Class<?>[]
    }

    void 'in a map, #description comes back as #expected'() {
        given:
        JsonDataTestMapperItem item = new JsonDataTestMapperItem(attributes: [value: value])
        JsonDataTestMapperItem.withNewSession { item.save(flush: true, failOnError: true) }

        when:
        Map<String, Object> attributes = JsonDataTestMapperItem.withNewSession { JsonDataTestMapperItem.get(item.id).attributes }

        then:
        attributes.value == expected
        attributes.value.getClass() == type

        where:
        description                     | value                        || expected                   | type
        'a Date'                        | AT                           || '2023-11-14T22:13:20.000Z' | String
        'a LocalDate'                   | LocalDate.of(2020, 1, 2)     || '2020-01-02'               | String
        'an enum'                       | JsonDataTestMapperKind.LARGE || 'large!'                   | String
        'a BigDecimal'                  | 9.75G                        || 9.75d                      | Double
        'a Set'                         | ['x'] as Set                 || ['x']                      | ArrayList
        'a whole number'                | 3                            || 3                          | Integer
        'a number too large for an int' | 3_000_000_000L               || 3_000_000_000L             | Long
    }

    void 'the keys of a map keep their order, and the properties of a class keep their types'() {
        given:
        JsonDataTestMapperItem item = new JsonDataTestMapperItem(attributes: [zeta: 1, alpha: 2, mid: 3],
                dimensions: new JsonDataTestMapperSize(unitWidth: 1.5, measuredAt: AT))
        JsonDataTestMapperItem.withNewSession { item.save(flush: true, failOnError: true) }

        when:
        JsonDataTestMapperItem loaded = JsonDataTestMapperItem.withNewSession { JsonDataTestMapperItem.get(item.id) }

        then:
        loaded.attributes.keySet() as List == ['zeta', 'alpha', 'mid']
        loaded.dimensions.unitWidth == 1.5d
        loaded.dimensions.measuredAt == AT
    }
}
