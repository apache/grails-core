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

import org.grails.core.AbstractInjectableGrailsClass

/**
 * Pins what {@link DefaultArtefactInfo} keeps of the classes added to it: their order, which class a class of the same
 * name replaces, the classes a plugin provides first, and maps that never change once handed out; and that adding the
 * classes of an application one after the other takes time in proportion to their number.
 */
class DefaultArtefactInfoSpec extends Specification {

    void 'the classes are listed in the order they are added, by name in the maps as well'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()

        when:
            [FirstArtefact, SecondArtefact, ThirdArtefact].each { Class type -> info.addGrailsClass(new DefaultGrailsClass(type)) }
            info.updateComplete()

        then:
            info.grailsClasses*.clazz == [FirstArtefact, SecondArtefact, ThirdArtefact]
            info.classes as List == [FirstArtefact, SecondArtefact, ThirdArtefact]
            info.grailsClassesByName.keySet() as List == [FirstArtefact.name, SecondArtefact.name, ThirdArtefact.name]
            info.classesByName.values() as List == [FirstArtefact, SecondArtefact, ThirdArtefact]
            info.getGrailsClass(SecondArtefact.name).clazz == SecondArtefact
            info.getGrailsClassByLogicalPropertyName(new DefaultGrailsClass(ThirdArtefact).logicalPropertyName).clazz == ThirdArtefact
    }

    void 'a class added under the name of one added before replaces it, moves to the end of the list and keeps its place in the maps'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()
            GrailsClass first = new DefaultGrailsClass(FirstArtefact)
            GrailsClass replacement = new DefaultGrailsClass(FirstArtefact)

        when:
            info.addGrailsClass(first)
            info.addGrailsClass(new DefaultGrailsClass(SecondArtefact))
            info.addGrailsClass(replacement)
            info.updateComplete()

        then:
            info.grailsClasses*.clazz == [SecondArtefact, FirstArtefact]
            info.grailsClasses[1].is(replacement)
            info.grailsClassesByName.keySet() as List == [FirstArtefact.name, SecondArtefact.name]
            info.getGrailsClass(FirstArtefact.name).is(replacement)
            info.classes as List == [FirstArtefact, SecondArtefact]
    }

    void 'the same class added twice is listed once'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()
            GrailsClass first = new DefaultGrailsClass(FirstArtefact)

        when:
            info.addGrailsClass(first)
            info.addGrailsClass(new DefaultGrailsClass(SecondArtefact))
            info.addGrailsClass(first)
            info.updateComplete()

        then:
            info.grailsClasses*.clazz == [SecondArtefact, FirstArtefact]
            info.grailsClassesByName.size() == 2
    }

    void 'a class a plugin provides is listed before those added before it'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()

        when:
            info.addGrailsClass(new DefaultGrailsClass(FirstArtefact))
            info.addOverridableGrailsClass(new DefaultGrailsClass(SecondArtefact))
            info.addOverridableGrailsClass(new DefaultGrailsClass(ThirdArtefact))
            info.updateComplete()

        then:
            info.grailsClasses*.clazz == [ThirdArtefact, SecondArtefact, FirstArtefact]
            info.grailsClassesByName.keySet() as List == [FirstArtefact.name, SecondArtefact.name, ThirdArtefact.name]
    }

    void 'an injectable class that is not available is listed, but not by name'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()

        when:
            info.addGrailsClass(new DefaultGrailsClass(FirstArtefact))
            info.addGrailsClass(new UnavailableClass(SecondArtefact))
            info.updateComplete()

        then:
            classesOf(info.grailsClasses) == [FirstArtefact, SecondArtefact]
            info.grailsClassesByName.keySet() as List == [FirstArtefact.name]
            info.classesByName.keySet() as List == [FirstArtefact.name, SecondArtefact.name]
    }

    void 'a map handed out never changes, whatever is added after it'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()
            info.addGrailsClass(new DefaultGrailsClass(FirstArtefact))
            info.updateComplete()

        when: 'the maps are handed out, and more classes are added, one replacing the first'
            Map<String, GrailsClass> grailsClassesByName = info.grailsClassesByName
            Map<String, Class> classesByName = info.classesByName
            GrailsClass firstBefore = grailsClassesByName[FirstArtefact.name]
            info.addGrailsClass(new DefaultGrailsClass(SecondArtefact))
            info.addGrailsClass(new DefaultGrailsClass(FirstArtefact))
            info.updateComplete()

        then: 'the maps handed out are as they were'
            grailsClassesByName.keySet() as List == [FirstArtefact.name]
            grailsClassesByName[FirstArtefact.name].is(firstBefore)
            classesByName.keySet() as List == [FirstArtefact.name]

        and: 'the maps handed out now have every class'
            info.grailsClassesByName.keySet() as List == [FirstArtefact.name, SecondArtefact.name]
            !info.grailsClassesByName[FirstArtefact.name].is(firstBefore)
            info.classesByName.keySet() as List == [FirstArtefact.name, SecondArtefact.name]
    }

    void 'the maps handed out cannot be changed'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()
            info.addGrailsClass(new DefaultGrailsClass(FirstArtefact))
            info.updateComplete()

        when:
            info.grailsClassesByName.put('other', new DefaultGrailsClass(SecondArtefact))

        then:
            thrown(UnsupportedOperationException)

        when:
            info.classesByName.put('other', SecondArtefact)

        then:
            thrown(UnsupportedOperationException)
    }

    void 'the arrays are those of the last update, the maps are current'() {
        given:
            DefaultArtefactInfo info = new DefaultArtefactInfo()
            info.addGrailsClass(new DefaultGrailsClass(FirstArtefact))
            info.updateComplete()

        when:
            info.addGrailsClass(new DefaultGrailsClass(SecondArtefact))

        then:
            info.grailsClasses*.clazz == [FirstArtefact]
            info.classes as List == [FirstArtefact]
            info.getGrailsClass(SecondArtefact.name).clazz == SecondArtefact

        when:
            info.updateComplete()

        then:
            info.grailsClasses*.clazz == [FirstArtefact, SecondArtefact]
    }

    void 'adding the classes of a large application one after the other takes time in proportion to their number'() {
        given: 'twenty thousand classes of distinct names'
            int count = 20_000
            List<GrailsClass> grailsClasses = hiddenClasses(count).collect { Class type -> (GrailsClass) new DefaultGrailsClass(type) }
            DefaultArtefactInfo info = new DefaultArtefactInfo()

        when: 'they are added one after the other, as an application registers its artefacts'
            long started = System.nanoTime()
            for (GrailsClass grailsClass : grailsClasses) {
                info.addGrailsClass(grailsClass)
            }
            info.updateComplete()
            long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then: 'all are kept, in order'
            info.grailsClasses.length == count
            info.grailsClassesByName.size() == count
            info.grailsClasses[count - 1].is(grailsClasses[count - 1])

        and: 'in far less time than copying the maps of the classes added before each one, which took seconds'
            took < 2_000
    }

    /**
     * The classes of the given Grails classes, read statically: a Groovy subclass of AbstractGrailsClass answers a
     * dynamic call through the metaclass of the class it wraps.
     */
    @CompileStatic
    private static List<Class> classesOf(GrailsClass[] grailsClasses) {
        grailsClasses.collect { GrailsClass grailsClass -> (Class) grailsClass.clazz }
    }

    /** Classes of distinct names, each a hidden class defined from the same class file, none of them initialized. */
    @CompileStatic
    private static List<Class> hiddenClasses(int count) {
        byte[] fixture = DefaultArtefactInfoSpec.getResourceAsStream('DefaultArtefactInfoSpec$HiddenArtefact.class').bytes
        MethodHandles.Lookup lookup = MethodHandles.lookup()
        List<Class> classes = []
        for (int i = 0; i < count; i++) {
            classes << lookup.defineHiddenClass(fixture, false).lookupClass()
        }
        classes
    }

    static class FirstArtefact {
    }

    static class SecondArtefact {
    }

    static class ThirdArtefact {
    }

    static class HiddenArtefact {
    }

    static class UnavailableClass extends AbstractInjectableGrailsClass {

        UnavailableClass(Class<?> clazz) {
            super(clazz, '')
        }

        @Override
        boolean getAvailable() {
            false
        }
    }
}
