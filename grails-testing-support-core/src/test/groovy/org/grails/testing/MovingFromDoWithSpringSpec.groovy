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
package org.grails.testing

import java.time.ZoneId

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.EnvironmentAware
import org.springframework.core.env.Environment

import spock.lang.Specification

/**
 * The {@code beans} block forms the unit testing guide gives for what a test's {@code doWithSpring}
 * used to declare.
 */
class MovingFromDoWithSpringSpec extends Specification implements GrailsUnitTest {

    static class Clerk {
    }

    static class Ledger {
        final String owner
        final int pages

        Ledger(String owner, int pages) {
            this.owner = owner
            this.pages = pages
        }
    }

    static class Office {
        Clerk clerk
    }

    interface FileStorage {
        String store(String name)
    }

    static class StubFileStorage implements FileStorage {

        @Autowired
        Clerk clerk

        String store(String name) {
            name
        }
    }

    static class ModeReader implements EnvironmentAware {
        String mode

        void setEnvironment(Environment environment) {
            mode = environment.getProperty('office.mode')
        }
    }

    Closure doWithConfig() {
        { config -> config.'office.mode' = 'audit' }
    }

    def beans = {
        bean(Clerk)
        bean('frontDesk', Office)
        bean('ledger') { new Ledger('accounts', 12) }
        bean('office', Office) { Clerk clerk -> new Office(clerk: clerk) }
        bean('backOffice', Office).autowireByName()
        bean('officeZone', ZoneId) { ZoneId.of('UTC') }
        bean('stubbedStorage', FileStorage) { [store: { String name -> 'stub' }] as FileStorage }
        bean('fileStorage', FileStorage) { new StubFileStorage() }
        bean(ModeReader)
    }

    void "a plain bean, and a bean whose name differs from its type"() {
        expect:
        applicationContext.getBean('clerk') instanceof Clerk
        applicationContext.getBean('frontDesk') instanceof Office
    }

    void "constructor arguments go in the body, which gives the bean its type"() {
        when:
        Ledger ledger = applicationContext.getBean('ledger', Ledger)

        then:
        ledger.owner == 'accounts'
        ledger.pages == 12
    }

    void "a reference to another bean is a typed closure parameter, or a property filled by name"() {
        expect:
        applicationContext.getBean('office', Office).clerk.is(applicationContext.getBean('clerk'))
        applicationContext.getBean('backOffice', Office).clerk.is(applicationContext.getBean('clerk'))
    }

    void "a factory method is called in the body"() {
        expect:
        applicationContext.getBean('officeZone') == ZoneId.of('UTC')
    }

    void "a stub is returned by the body, and is post-processed like any other bean"() {
        expect:
        applicationContext.getBean('stubbedStorage', FileStorage).store('report') == 'stub'
        ((StubFileStorage) applicationContext.getBean('fileStorage')).clerk.is(applicationContext.getBean('clerk'))
    }

    void "a value set in doWithConfig reaches a bean through the Spring environment"() {
        expect:
        applicationContext.getBean(ModeReader).mode == 'audit'
    }
}
