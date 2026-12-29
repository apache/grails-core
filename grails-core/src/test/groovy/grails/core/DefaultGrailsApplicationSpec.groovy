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
package grails.core

import org.grails.core.artefact.ServiceArtefactHandler
import spock.lang.Specification

class DefaultGrailsApplicationSpec extends Specification {

    void 'setApplicationClass adopts the class once and rejects reassignment to a different class'() {
        given: 'an application constructed without an application class (as the early phase does)'
            def application = new DefaultGrailsApplication()
            GrailsApplicationClass first = Mock(GrailsApplicationClass)
            GrailsApplicationClass second = Mock(GrailsApplicationClass)

        when: 'the application class is adopted for the first time'
            application.applicationClass = first

        then: 'it is set'
            application.applicationClass.is(first)

        when: 'the same class is set again'
            application.applicationClass = first

        then: 'the set-once guard treats an identical value as idempotent'
            noExceptionThrown()
            application.applicationClass.is(first)

        when: 'a different application class is set'
            application.applicationClass = second

        then: 'reassignment is rejected and the original is retained'
            thrown(IllegalStateException)
            application.applicationClass.is(first)
    }

    void 'the xxxClasses property reads the artefacts of the type, including those added later: #property'() {
        given:
            def application = new DefaultGrailsApplication(PropertyLookupFirstService, PropertyLookupController)
            application.initialise()

        expect: 'the same result on every read'
            application."$property"*.clazz == expected
            application."$property"*.clazz == expected
            application.getProperty(property).is(application.getArtefacts(type))

        where:
            property             | type          || expected
            'serviceClasses'     | 'Service'     || [PropertyLookupFirstService]
            'ServiceClasses'     | 'Service'     || [PropertyLookupFirstService]
            'controllerClasses'  | 'Controller'  || [PropertyLookupController]
            'urlMappingsClasses' | 'UrlMappings' || []
    }

    void 'the xxxClasses property reflects an artefact added after it was first read'() {
        given:
            def application = new DefaultGrailsApplication(PropertyLookupFirstService)
            application.initialise()

        expect:
            application.serviceClasses*.clazz == [PropertyLookupFirstService]

        when:
            application.addArtefact('Service', PropertyLookupSecondService)

        then:
            application.serviceClasses*.clazz == [PropertyLookupFirstService, PropertyLookupSecondService]
    }

    void 'the xxxClasses property needs a handler of the type in the application that is asked'() {
        given: 'an application that has read the property'
            def initialised = new DefaultGrailsApplication(PropertyLookupFirstService)
            initialised.initialise()
            initialised.serviceClasses

        and: 'another one without any handler'
            def application = new DefaultGrailsApplication()

        when:
            application.serviceClasses

        then:
            thrown(MissingPropertyException)

        when: 'the handler is registered'
            application.registerArtefactHandler(new ServiceArtefactHandler())

        then:
            application.serviceClasses.length == 0
    }

    void 'properties that do not name an artefact type are read as ordinary properties'() {
        given:
            def application = new DefaultGrailsApplication(PropertyLookupFirstService)
            application.initialise()

        expect:
            application.getProperty('config').is(application.config)
            application.getProperty('allClasses').is(application.allClasses)
            application.getProperty('initialised')

        when:
            application.getProperty(property)

        then:
            thrown(MissingPropertyException)

        where:
            property << ['unknownClasses', 'Classes', 'service-Classes', 'missing']
    }
}

class PropertyLookupFirstService {
}

class PropertyLookupSecondService {
}

class PropertyLookupController {
}
