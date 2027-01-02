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

import java.lang.invoke.MethodHandles
import java.util.concurrent.TimeUnit

import groovy.transform.CompileStatic

import spock.lang.Specification

import org.grails.core.artefact.ServiceArtefactHandler

class DefaultGrailsApplicationSpec extends Specification {

    void 'the classes of the application are the classes added as artefacts, in the order they were first added'() {
        given:
            DefaultGrailsApplication application = new DefaultGrailsApplication()
            application.initialise()

        expect:
            application.allClasses.length == 0

        when:
            application.addArtefact(AllClassesFirstService)

        then: 'a class is listed as soon as it is added'
            application.allClasses as List == [AllClassesFirstService]
            application.getClassForName(AllClassesFirstService.name) == AllClassesFirstService

        when:
            application.addArtefact(AllClassesSecondService)
            application.addArtefact(ServiceArtefactHandler.TYPE, AllClassesThirdService)

        then:
            application.allClasses as List == [AllClassesFirstService, AllClassesSecondService, AllClassesThirdService]
            application.getClassForName(AllClassesThirdService.name) == AllClassesThirdService
            application.getClassForName('not.a.Service') == null

        when: 'a class added before is added again'
            application.addArtefact(AllClassesFirstService)

        then: 'it keeps its place'
            application.allClasses as List == [AllClassesFirstService, AllClassesSecondService, AllClassesThirdService]
    }

    void 'the classes handed out do not change when more are added, and are handed out again while none is'() {
        given:
            DefaultGrailsApplication application = new DefaultGrailsApplication()
            application.initialise()
            application.addArtefact(AllClassesFirstService)

        when:
            Class[] first = application.allClasses
            Class[] again = application.allClasses
            application.addArtefact(AllClassesSecondService)
            Class[] second = application.allClasses

        then:
            again.is(first)
            first as List == [AllClassesFirstService]
            second as List == [AllClassesFirstService, AllClassesSecondService]
            !second.is(first)
    }

    void 'the classes an application is created with are its classes until a class is added'() {
        given:
            Class[] given = [AllClassesSecondService, AllClassesFirstService] as Class[]
            DefaultGrailsApplication application = new DefaultGrailsApplication(given, new GroovyClassLoader())

        expect:
            application.allClasses.is(given)
            application.getClassForName(AllClassesFirstService.name) == AllClassesFirstService

        when:
            application.initialise()
            application.addArtefact(AllClassesThirdService)

        then:
            application.allClasses as List == [AllClassesSecondService, AllClassesFirstService, AllClassesThirdService]
    }

    void 'refreshing hands out the classes of the class loader, as registered, whatever was added before'() {
        given: 'a class loader with a class that is not an artefact'
            GroovyClassLoader classLoader = new GroovyClassLoader()
            Class helper = classLoader.parseClass('class AllClassesRefreshHelper {}')
            DefaultGrailsApplication application = new DefaultGrailsApplication(classLoader)
            application.initialise()
            application.addArtefact(AllClassesFirstService)

        when:
            application.refresh()

        then: 'the classes of the class loader, as none of them is an artefact'
            application.allClasses as List == [helper]

        when: 'the class loader loads an artefact, and the application is refreshed again'
            Class service = classLoader.parseClass('class AllClassesRefreshedService {}')
            application.refresh()

        then: 'the artefact is added to the classes added before'
            application.allClasses as List == [AllClassesFirstService, service]
            application.getArtefact(ServiceArtefactHandler.TYPE, service.name) != null
    }

    void 'adding the artefacts of a large application one after the other takes time in proportion to their number'() {
        given: 'forty thousand classes of distinct names, of a hundred artefact types'
            int count = 40_000
            int perType = 400
            List<Class> classes = hiddenClasses(count)
            DefaultGrailsApplication application = new DefaultGrailsApplication()
            for (int type = 0; type < count.intdiv(perType); type++) {
                application.registerArtefactHandler(listedArtefactHandler("Listed${type}", classes.subList(type * perType, (type + 1) * perType)))
            }
            application.initialise()

        when: 'they are added one after the other, as an application registers its artefacts'
            long started = System.nanoTime()
            for (int i = 0; i < count; i++) {
                application.addArtefact("Listed${i.intdiv(perType)}".toString(), classes[i])
            }
            Class[] all = application.allClasses
            long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then: 'all are listed, in order'
            all as List == classes

        and: 'in far less time than copying the classes added before each one, which took seconds'
            took < 2_000
    }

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

    /** Classes of distinct names, each a hidden class defined from the same class file, none of them initialized. */
    @CompileStatic
    private static List<Class> hiddenClasses(int count) {
        byte[] fixture = DefaultGrailsApplicationSpec.getResourceAsStream('DefaultGrailsApplicationSpec$HiddenArtefact.class').bytes
        MethodHandles.Lookup lookup = MethodHandles.lookup()
        List<Class> classes = []
        for (int i = 0; i < count; i++) {
            classes << lookup.defineHiddenClass(fixture, false).lookupClass()
        }
        classes
    }

    /**
     * An artefact type of the classes it is given, as a plugin may define one. It is made here rather than declared as a
     * class: the Grails compiler lists each artefact handler class of the test sources in their factories, which every
     * application the other specs start reads.
     */
    private static ArtefactHandler listedArtefactHandler(String type, Collection<Class> listed) {
        Set<Class> classes = new HashSet<Class>(listed)
        [getType              : { -> type },
         getPluginName        : { -> type },
         isArtefact           : { Object candidate -> candidate instanceof Class && classes.contains(candidate) },
         newArtefactClass     : { Class artefactClass -> new DefaultGrailsClass(artefactClass) },
         initialize           : { ArtefactInfo artefacts -> },
         getArtefactForFeature: { Object feature -> null },
         isArtefactGrailsClass: { GrailsClass grailsClass -> classes.contains(grailsClass.clazz) },
         getOrder             : { -> 0 }] as ArtefactHandler
    }

    static class HiddenArtefact {
    }
}

class AllClassesFirstService {
}

class AllClassesSecondService {
}

class AllClassesThirdService {
}
