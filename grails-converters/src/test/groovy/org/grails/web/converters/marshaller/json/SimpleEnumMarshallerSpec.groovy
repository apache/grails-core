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
package org.grails.web.converters.marshaller.json

import spock.lang.Specification

import org.springframework.context.ApplicationContext

import grails.converters.JSON
import grails.core.DefaultGrailsApplication
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.web.converters.configuration.ConvertersConfigurationHolder
import org.grails.web.converters.configuration.ConvertersConfigurationInitializer

class SimpleEnumMarshallerSpec extends Specification {

    void cleanup() {
        ConvertersConfigurationHolder.clear()
    }

    void 'it supports an enum constant of the enum class itself, and no other object'() {
        given:
        def marshaller = new SimpleEnumMarshaller()

        expect:
        marshaller.supports(MarshalledColor.RED)
        !marshaller.supports(MarshalledColor.GREEN)
        !marshaller.supports('RED')
    }

    void 'it writes the name of the constant #constant'() {
        given:
        def json = Mock(JSON)

        when:
        new SimpleEnumMarshaller().marshalObject(constant, json)

        then:
        1 * json.convertAnother(name)
        0 * json._

        where:
        constant              || name
        MarshalledColor.RED   || 'RED'
        MarshalledColor.GREEN || 'GREEN'
    }

    void 'it writes an empty string where writing the name fails'() {
        given:
        def json = Mock(JSON)

        when:
        new SimpleEnumMarshaller().marshalObject(MarshalledColor.RED, json)

        then:
        1 * json.convertAnother('RED') >> { throw new IllegalStateException('cannot write') }
        1 * json.convertAnother('')
    }

    void 'an object that is not an enum is still asked for its name method'() {
        given:
        def json = Mock(JSON)

        when:
        new SimpleEnumMarshaller().marshalObject(value, json)

        then:
        1 * json.convertAnother(written)

        where:
        value               || written
        new NamedByMethod() || 'by method'
        new Object()        || ''
    }

    void 'the legacy JSON converter writes an enum as its name'() {
        given:
        def grailsApplication = new DefaultGrailsApplication()
        grailsApplication.config.setAt('grails.converters.json.legacy', true)
        grailsApplication.initialise()
        def mappingContext = new KeyValueMappingContext('json')
        grailsApplication.setApplicationContext(Stub(ApplicationContext) {
            getBean('grailsDomainClassMappingContext', MappingContext) >> mappingContext
        })
        grailsApplication.setMappingContext(mappingContext)
        new ConvertersConfigurationInitializer(grailsApplication: grailsApplication).initialize()

        expect:
        new JSON([color: MarshalledColor.RED]).toString() == '{"color":"RED"}'
    }

    static class NamedByMethod {

        String name() {
            'by method'
        }
    }
}

enum MarshalledColor {

    RED,

    GREEN {
        @Override
        String toString() {
            'not the name'
        }
    }
}
