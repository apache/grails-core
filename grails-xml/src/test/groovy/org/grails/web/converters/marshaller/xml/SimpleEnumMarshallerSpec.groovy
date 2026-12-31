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
package org.grails.web.converters.marshaller.xml

import spock.lang.Specification

import org.springframework.context.ApplicationContext

import grails.converters.XML
import grails.core.DefaultGrailsApplication
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.web.converters.configuration.ConvertersConfigurationHolder
import org.grails.web.converters.configuration.XmlConvertersConfigurationInitializer

class SimpleEnumMarshallerSpec extends Specification {

    void cleanup() {
        ConvertersConfigurationHolder.clear()
    }

    void 'it supports an enum constant of the enum class itself, and no other object'() {
        given:
        def marshaller = new SimpleEnumMarshaller()

        expect:
        marshaller.supports(MarshalledShape.CIRCLE)
        !marshaller.supports(MarshalledShape.SQUARE)
        !marshaller.supports('CIRCLE')
    }

    void 'it writes the name of the constant #constant'() {
        given:
        def xml = Mock(XML)

        when:
        new SimpleEnumMarshaller().marshalObject(constant, xml)

        then:
        1 * xml.chars(name)
        0 * xml._

        where:
        constant               || name
        MarshalledShape.CIRCLE || 'CIRCLE'
        MarshalledShape.SQUARE || 'SQUARE'
    }

    void 'a failure to write the name is ignored'() {
        given:
        def xml = Mock(XML)

        when:
        new SimpleEnumMarshaller().marshalObject(MarshalledShape.CIRCLE, xml)

        then:
        1 * xml.chars('CIRCLE') >> { throw new IllegalStateException('cannot write') }
        noExceptionThrown()
    }

    void 'an object that is not an enum is still asked for its name method'() {
        given:
        def xml = Mock(XML)

        when:
        new SimpleEnumMarshaller().marshalObject(new NamedByMethod(), xml)

        then:
        1 * xml.chars('by method')

        when:
        new SimpleEnumMarshaller().marshalObject(new Object(), xml)

        then:
        0 * xml._
    }

    void 'the XML converter writes an enum as its name'() {
        given:
        def grailsApplication = new DefaultGrailsApplication()
        grailsApplication.initialise()
        def mappingContext = new KeyValueMappingContext('xml')
        grailsApplication.setApplicationContext(Stub(ApplicationContext) {
            getBean('grailsDomainClassMappingContext', MappingContext) >> mappingContext
        })
        grailsApplication.setMappingContext(mappingContext)
        new XmlConvertersConfigurationInitializer(grailsApplication: grailsApplication).initialize()

        expect:
        new XML([shape: MarshalledShape.CIRCLE]).toString().contains('<entry key="shape">CIRCLE</entry>')
    }

    static class NamedByMethod {

        String name() {
            'by method'
        }
    }
}

enum MarshalledShape {

    CIRCLE,

    SQUARE {
        @Override
        String toString() {
            'not the name'
        }
    }
}
