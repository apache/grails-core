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
package org.grails.orm.hibernate.proxy

import grails.gorm.tests.HibernateGormDatastoreSpec
import grails.gorm.annotation.Entity
import groovy.transform.CompileStatic
import org.codehaus.groovy.runtime.InvokerHelper
import org.hibernate.Hibernate
import org.hibernate.proxy.HibernateProxy

/**
 * Direct coverage tests for {@link ByteBuddyGroovyInterceptor#intercept}.
 * <p>
 * Tests operate against real Hibernate lazy proxies obtained via
 * {@code hibernateSession.getReference()} or GORM {@code load()} and exercise each branch of
 * {@code intercept()} by calling different method types on the proxy in
 * both the uninitialized and initialized states.
 */
class ByteBuddyGroovyInterceptorSpec extends HibernateGormDatastoreSpec {

    void setupSpec() {
        manager.registerDomainClasses(Location)
    }

    private Long savedId

    def setup() {
        Location.withTransaction {
            savedId = new Location(name: "Springfield", code: "SP1").save(flush: true).id
        }
        manager.session.clear()
        manager.hibernateSession.clear()
    }

    void "ident() on uninitialized proxy returns identifier without initialization"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId)

        expect:
        !Hibernate.isInitialized(proxy)
        proxy.ident() == savedId
        !Hibernate.isInitialized(proxy)
    }

    void "toString() on uninitialized proxy initializes it and delegates to the entity by default"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId)

        expect:
        !Hibernate.isInitialized(proxy)

        when:
        String s = proxy.toString()

        then: "matching pre-Grails 8 behavior, toString initializes the proxy"
        Hibernate.isInitialized(proxy)
        s != null
    }

    void "isDirty() on uninitialized proxy returns false without initialization"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId)

        expect:
        !Hibernate.isInitialized(proxy)
        !proxy.isDirty()
        !Hibernate.isInitialized(proxy)
    }

    void "metaClass on uninitialized proxy returns metaclass without initialization"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId)

        when:
        def mc = proxy.metaClass

        then:
        !Hibernate.isInitialized(proxy)
        mc != null
    }

    void "accessing a regular property initializes the proxy and returns the value"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location

        when:
        String name = proxy.name

        then:
        Hibernate.isInitialized(proxy)
        name == "Springfield"
    }

    void "getProperty via Groovy on initialized proxy delegates via reflection"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location
        proxy.name // initialize

        when:
        def result = proxy.getProperty('name')

        then:
        Hibernate.isInitialized(proxy)
        result == "Springfield"
    }

    void "invokeMethod via Groovy on initialized proxy delegates via reflection"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location
        proxy.name // initialize

        when:
        def result = proxy.invokeMethod('namedAndCode', [] as Object[])

        then:
        Hibernate.isInitialized(proxy)
        result == "Springfield - SP1"
    }

    void "id property on uninitialized proxy returns identifier without initialization"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location

        expect:
        !Hibernate.isInitialized(proxy)
        proxy.id == savedId
        !Hibernate.isInitialized(proxy)
    }

    void "a user-defined getIdentifier() invokes the entity implementation"() {
        given:
        def proxy = Location.load(savedId)

        expect:
        !Hibernate.isInitialized(proxy)
        proxy.getIdentifier() == savedId
        Hibernate.isInitialized(proxy)
    }

    void "setProperty on uninitialized proxy initializes the proxy"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location

        when:
        proxy.setProperty('name', 'New Name')

        then:
        Hibernate.isInitialized(proxy)
        proxy.name == 'New Name'
    }

    void "setMetaClass on uninitialized proxy keeps the metaclass on the proxy without initializing it"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location
        def own = new ExpandoMetaClass(Location, false, true)
        own.initialize()

        when:
        proxy.setMetaClass(own)

        then:
        !Hibernate.isInitialized(proxy)
        InvokerHelper.getMetaClass(proxy).is(own)
        !Hibernate.isInitialized(proxy)
    }

    void "Groovy method throwing exception is handled"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId) as Location

        when:
        proxy.invokeMethod('throwError', [] as Object[])

        then:
        thrown(RuntimeException)
    }

    void "an uninitialized proxy serializes to a form that reads back as the same Groovy-aware proxy"() {
        given:
        def proxy = manager.hibernateSession.getReference(Location, savedId)

        when:
        def deserialized = roundTrip(proxy)

        then: 'serialization did not initialize the proxy, and the copy is the same proxy class with the id at hand'
        !Hibernate.isInitialized(proxy)
        deserialized instanceof Location
        deserialized instanceof HibernateProxy
        deserialized.getClass().is(proxy.getClass())
        !Hibernate.isInitialized(deserialized)
        deserialized.id == savedId
        deserialized.metaClass != null
        !Hibernate.isInitialized(deserialized)
    }

    @CompileStatic
    private static Object roundTrip(Object object) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream()
        new ObjectOutputStream(bytes).withCloseable { ObjectOutputStream out -> out.writeObject(object) }
        new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).withCloseable { ObjectInputStream input ->
            input.readObject()
        }
    }
}

@Entity
class Location implements Serializable {
    Long id
    String name
    String code

    Long getIdentifier() {
        return id
    }

    String namedAndCode() {
        "${name} - ${code}"
    }

    void throwError() {
        throw new RuntimeException("error")
    }
}
