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

import spock.lang.Specification

/**
 * A unit test starts no application, so {@code grails.classScan.parallel} starts no thread in one, whatever its
 * configuration says: none is alive while the beans of the test's context are created, or once they are.
 */
class ParallelClassScanUnitTestSpec extends Specification implements GrailsUnitTest {

    static final String SCAN_THREAD = 'grails-class-scan-'

    Closure doWithConfig() {
        { config -> config.'grails.classScan.parallel' = 'true' }
    }

    def beans = {
        bean('scanThreadsWhileBeansCreated', String) { -> scanThreads().join(',') }
    }

    void 'a unit test reads no class files on threads of their own, though its configuration turns it on'() {
        expect: 'the setting is on where the plugin lifecycle of an application reads it'
        applicationContext.environment.getProperty('grails.classScan.parallel', Boolean)

        and:
        applicationContext.getBean('scanThreadsWhileBeansCreated') == ''
        scanThreads().empty
    }

    private static List<String> scanThreads() {
        Thread.allStackTraces.keySet().findAll { Thread thread -> thread.name.startsWith(SCAN_THREAD) }*.name
    }
}
