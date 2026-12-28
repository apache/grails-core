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

import java.lang.reflect.Method
import java.lang.reflect.Modifier

import spock.lang.Specification

import org.springframework.beans.BeanUtils
import org.springframework.context.ApplicationContext

import grails.converters.JSON
import grails.core.DefaultGrailsApplication
import org.apache.grails.common.reflect.ReflectionUtils
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.web.converters.beans.DynamicGroovyPersonFactory
import org.grails.web.converters.beans.GroovyPersonFactory
import org.grails.web.converters.beans.JavaPersonFactory
import org.grails.web.converters.beans.SerializableGroovyBean
import org.grails.web.converters.beans.SerializableJavaBean
import org.grails.web.converters.configuration.ConvertersConfigurationHolder
import org.grails.web.converters.configuration.ConvertersConfigurationInitializer

/**
 * Marshalling objects whose class is not public (anonymous, inner or package-private) and ordinary
 * {@code Serializable} beans.
 *
 * @see <a href="https://github.com/apache/grails-core/issues/16294">GitHub issue 16294</a>
 * @see <a href="https://github.com/apache/grails-core/issues/16295">GitHub issue 16295</a>
 */
class NonPublicClassMarshallingSpec extends Specification {

    void setup() {
        ReflectionUtils.resetWarnedClasses()
        def initializer = new ConvertersConfigurationInitializer()
        def grailsApplication = new DefaultGrailsApplication()
        grailsApplication.initialise()
        def mappingContext = new KeyValueMappingContext('json')
        grailsApplication.setApplicationContext(Stub(ApplicationContext) {
            getBean('grailsDomainClassMappingContext', MappingContext) >> mappingContext
        })
        grailsApplication.setMappingContext(mappingContext)
        initializer.grailsApplication = grailsApplication
        initializer.initialize()
    }

    void 'an anonymous Groovy class implementing a public interface is marshalled'() {
        given: 'an anonymous implementation, as handed out by Spring Security style factories'
        def person = GroovyPersonFactory.anonymousPerson('user', 42)

        expect: 'the class itself is not public, only its read methods are'
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then: 'the overridden read methods are invoked, not just the interface default method'
        json == [active: true, age: 42, name: 'user']
    }

    void 'a public field of an anonymous Groovy class is marshalled'() {
        given:
        def person = GroovyPersonFactory.anonymousPersonWithPublicField('user', 42, 'nick')

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [active: true, age: 42, name: 'user', nickname: 'nick']
    }

    void 'a package-private Groovy class implementing a public interface is marshalled'() {
        given:
        def person = GroovyPersonFactory.packagePrivatePerson('user', 42)

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [active: true, age: 42, name: 'user']
    }

    void 'a package-private Groovy class without any interface is marshalled'() {
        given: 'a read method whose only declaring type is the non-public class itself'
        def person = GroovyPersonFactory.standalonePerson('user')

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [name: 'user']
    }

    void 'an anonymous Java class implementing a public interface is marshalled'() {
        given:
        def person = JavaPersonFactory.anonymousPerson('user', 42)

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [active: true, age: 42, name: 'user']
    }

    void 'a package-private Java class implementing a public interface is marshalled'() {
        given:
        def person = JavaPersonFactory.packagePrivatePerson('user', 42)

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [active: true, age: 42, name: 'user']
    }

    void 'a package-private Java class without any interface is marshalled'() {
        given:
        def person = JavaPersonFactory.standalonePerson('user')

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [name: 'user']
    }

    void 'a Serializable Java bean is marshalled without tripping over its static fields'() {
        given: 'a bean declaring private static final serialVersionUID, as most Java beans do'
        def bean = new SerializableJavaBean('ROLE_ADMIN', 'Administrator')

        when:
        Map json = parse(new JSON(bean).toString())

        then: 'the read method and the public instance field are marshalled'
        json == [authority: 'ROLE_ADMIN', label: 'Administrator']

        and: 'the static fields are not'
        !json.containsKey('serialVersionUID')
        !json.containsKey('KIND')
    }

    void 'a map of non-public beans and Serializable beans is marshalled as a whole'() {
        given: 'the object graph of the reported reproducer'
        def person = GroovyPersonFactory.anonymousPerson('user', 42)
        def authorities = [new SerializableJavaBean('ROLE_ADMIN', 'Administrator')]

        when:
        Map json = parse(new JSON([user: person, authorities: authorities]).toString())

        then:
        json.user == [active: true, age: 42, name: 'user']
        json.authorities == [[authority: 'ROLE_ADMIN', label: 'Administrator']]
    }

    void 'a dynamically compiled anonymous Groovy class is marshalled'() {
        given:
        def person = DynamicGroovyPersonFactory.anonymousPerson('user', 42)

        expect:
        !Modifier.isPublic(person.getClass().modifiers)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [active: true, age: 42, name: 'user']
    }

    private static Map parse(String json) {
        normalise(JSON.parse(json)) as Map
    }

    private static Object normalise(Object value) {
        if (value instanceof Map) {
            return value.collectEntries { key, item -> [(key.toString()): normalise(item)] }
        }
        if (value instanceof List) {
            return value.collect { normalise(it) }
        }
        value
    }

    void 'marshalling does not widen access on the shared property descriptor cache'() {
        given: 'a package-private class with no interface, the only shape that needs widening'
        def person = JavaPersonFactory.standalonePerson('user')

        expect: 'its cached read method is not invokable from another package to begin with'
        !readMethodOf(person).canAccess(person)

        when:
        new JSON(person).toString()

        then: 'marshalling left the flag on the cached instance alone'
        !readMethodOf(person).canAccess(person)
    }

    private static Method readMethodOf(Object bean) {
        BeanUtils.getPropertyDescriptors(bean.getClass()).find { it.name == 'name' }.readMethod
    }

    void 'a public field of an anonymous Java class is marshalled'() {
        given:
        def person = JavaPersonFactory.anonymousPersonWithPublicField('user', 42, 'nick')

        expect: 'the field is public, but unreadable from here until access is widened'
        !Modifier.isPublic(person.getClass().modifiers)
        !person.getClass().getDeclaredField('nickname').canAccess(person)

        when:
        Map json = parse(new JSON(person).toString())

        then:
        json == [active: true, age: 42, name: 'user', nickname: 'nick']
    }

    void 'a Serializable Groovy bean is marshalled without tripping over its static fields'() {
        given:
        def bean = new SerializableGroovyBean('ROLE_ADMIN', 'Administrator')

        when:
        Map json = parse(new JSON(bean).toString())

        then:
        json == [authority: 'ROLE_ADMIN', label: 'Administrator']

        and:
        !json.containsKey('serialVersionUID')
        !json.containsKey('KIND')
    }

    void 'marshalling a Groovy bean does not widen access on the shared property descriptor cache'() {
        given: 'a package-private Groovy class with no interface, the only shape needing widening'
        def person = GroovyPersonFactory.standalonePerson('user')

        expect:
        !readMethodOf(person).canAccess(person)

        when:
        new JSON(person).toString()

        then:
        !readMethodOf(person).canAccess(person)
    }

    void 'the legacy marshaller reports a bean class that is not public once'() {
        given:
        ConvertersConfigurationHolder.clear()
        def app = new DefaultGrailsApplication()
        app.config.setAt('grails.converters.json.legacy', true)
        new ConvertersConfigurationInitializer(grailsApplication: app).initialize()
        def person = GroovyPersonFactory.packagePrivatePerson('user', 42)

        when:
        new JSON(person).toString()

        then: 'marshalling reported the class, so a further report finds it already done'
        !ReflectionUtils.warnOnNonPublicClass(person.getClass())

        when: 'another instance of the same class is marshalled'
        new JSON(GroovyPersonFactory.packagePrivatePerson('other', 43)).toString()

        then: 'it is still reported only the once'
        !ReflectionUtils.warnOnNonPublicClass(person.getClass())
    }

    void 'a covariant read method with no public declaring type is marshalled from the override'() {
        given: 'the class carries both a String override and the compiler\'s Object bridge'
        def bean = JavaPersonFactory.covariantBean('tag')

        expect:
        !Modifier.isPublic(bean.getClass().modifiers)

        when:
        Map json = parse(new JSON(bean).toString())

        then: 'the override was read, once'
        json == [tag: 'tag']
    }

    void cleanup() {
        ConvertersConfigurationHolder.clear()
        ReflectionUtils.resetWarnedClasses()
    }
}
