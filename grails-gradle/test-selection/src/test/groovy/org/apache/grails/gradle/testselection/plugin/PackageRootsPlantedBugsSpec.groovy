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
package org.apache.grails.gradle.testselection.plugin

import org.apache.grails.gradle.testselection.selection.TestSelection
import org.apache.grails.gradle.testselection.shadow.ShadowReport

/**
 * Plants a bug in a library whose packages share no root with the application that uses it, and checks in shadow mode,
 * with the plugin's default {@code includes}, that the application's test the bug makes fail is inside the selection.
 * A test records the classes of every project of the build it runs, not only those under its own project's package
 * roots.
 */
class PackageRootsPlantedBugsSpec extends TestSelectionFunctionalSpec {

    void setup() {
        write('settings.gradle', '''\
            rootProject.name = 'roots'
            include 'app'
            include 'lib'
            ''')
        write('build.gradle', '''\
            plugins {
                id 'org.apache.grails.gradle.test-selection-aggregate'
            }
            ''')
        write('lib/build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection'
            }
            ''' + fixtureWiring())
        write('app/build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection'
            }
            dependencies {
                implementation project(':lib')
            }
            ''' + fixtureWiring())
        groovyClass('lib/src/main/groovy', 'org.other.text.Strings', 'static String shout(String text) { text.toUpperCase() }')
        groovyClass('app/src/main/groovy', 'com.acme.shop.Greeter', 'static String greet(String name) { org.other.text.Strings.shout(name) }')
        spockSpec('app/src/test/groovy', 'com.acme.shop.GreeterSpec', "assert Greeter.greet('ann') == 'ANN'")
    }

    void 'a bug planted in a library with another package root is inside the selection, #libraryTests'() {
        given: 'an index of the build'
        if (libraryTest) {
            spockSpec('lib/src/test/groovy', 'org.other.text.StringsSpec', "assert Strings.shout('a') == 'A'")
        }
        initRepository()
        run('test', '-Pgrails.test.index')

        when: 'the bug is planted and the tests are selected'
        File source = file('lib/src/main/groovy/org/other/text/Strings.groovy')
        source.text = source.text.replace('toUpperCase()', 'toLowerCase()')
        run('selectTests', '-Pgrails.test.base=origin/main')
        TestSelection selection = selection()

        and: 'every test runs in shadow mode'
        runAndFail('test', '-Pgrails.test.selection=build/test-selection.json', '-Pgrails.test.selection.shadow', '--continue')
        ShadowReport report = ShadowReport.load(new File(projectDir, 'build/test-selection-shadow.json'))

        then: 'the application\'s test records the library\'s class, and is selected'
        index().classes['org.other.text.Strings'] == covering as Set
        selection.selective
        selection.tasks == selected
        report.escapes() == [:]
        report.caughtCount() == failing

        where:
        libraryTests                   | libraryTest || covering                                                   | selected                                                                                                    | failing
        'without tests of its own'     | false       || ['com.acme.shop.GreeterSpec']                              | [':app:test': ['com.acme.shop.GreeterSpec'] as Set]                                                         | 1
        'with a test of its own'       | true        || ['com.acme.shop.GreeterSpec', 'org.other.text.StringsSpec'] | [':app:test': ['com.acme.shop.GreeterSpec'] as Set, ':lib:test': ['org.other.text.StringsSpec'] as Set]     | 2
    }
}
