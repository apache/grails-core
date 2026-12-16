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

import spock.lang.Issue
import spock.lang.Specification

import tools.jackson.databind.PropertyNamingStrategies
import tools.jackson.databind.json.JsonMapper

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * A unit test that mocks a domain class and declares a {@code JsonMapper} bean, as the application has one, stores a
 * JSON property with that mapper: here one that writes the property {@code unitWidth} as {@code unit_width}.
 */
@Issue('https://github.com/apache/grails-core/issues/14594')
class JsonPropertyApplicationMapperDataTestSpec extends Specification implements DataTest {

    @Configuration
    static class ApplicationJackson {

        @Bean
        JsonMapper jsonMapper() {
            JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build()
        }
    }

    Class<?>[] getDomainClassesToMock() {
        [JsonDataTestMapperItem] as Class<?>[]
    }

    void 'a mocked domain class writes and reads a JSON property with the JsonMapper bean of the test'() {
        given:
        JsonDataTestMapperItem item = new JsonDataTestMapperItem(dimensions: new JsonDataTestMapperSize(unitWidth: 1.5))
        JsonDataTestMapperItem.withNewSession { item.save(flush: true, failOnError: true) }

        expect: 'the value reads back'
        JsonDataTestMapperItem.withNewSession { JsonDataTestMapperItem.get(item.id).dimensions.unitWidth } == 1.5d

        and: 'a path names the member as that mapper writes it'
        JsonDataTestMapperItem.withNewSession { JsonDataTestMapperItem.withCriteria { eq 'dimensions.unit_width', 1.5d }*.id } == [item.id]
        JsonDataTestMapperItem.withNewSession { JsonDataTestMapperItem.where { dimensions.unit_width == 1.5d }.count() } == 1
        JsonDataTestMapperItem.withNewSession { JsonDataTestMapperItem.withCriteria { eq 'dimensions.unitWidth', 1.5d } } == []
    }
}
