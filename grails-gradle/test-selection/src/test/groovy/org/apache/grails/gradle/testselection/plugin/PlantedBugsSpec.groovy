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
 * Plants bugs in a small shop and checks, in shadow mode, that every test class a bug makes fail is inside the
 * selection made for that bug: no escapes, and at least one failure caught.
 *
 * <p>Every test reads the shop's settings first, as every test of an application reads what the application set up
 * when it started. The settings are loaded once per test JVM, by whichever test class runs first, so the index credits
 * {@code Config} to that test class alone, while every test depends on it.</p>
 */
class PlantedBugsSpec extends TestSelectionFunctionalSpec {

    static final String MAIN = 'src/main/groovy/com/example/shop'

    void setup() {
        write('settings.gradle', "rootProject.name = 'shop'\n")
        write('build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection-aggregate'
            }
            ''' + fixtureWiring())
        groovyClass('src/main/groovy', 'com.example.shop.Config', "static Map<String, String> load() { [currency: 'EUR'] }")
        groovyClass('src/main/groovy', 'com.example.shop.App', '''\
            private static Map<String, String> settings

            static synchronized Map<String, String> settings() {
                if (settings == null) {
                    settings = Config.load()
                }
                settings
            }''')
        groovyClass('src/main/groovy', 'com.example.shop.Tax', 'static long of(long net) { net * 20 / 100 }')
        groovyClass('src/main/groovy', 'com.example.shop.Prices', 'static long gross(long net) { net + Tax.of(net) }')
        groovyClass('src/main/groovy', 'com.example.shop.Labels', 'static String label(String name) { name.toUpperCase() }')
        spockSpec('src/test/groovy', 'com.example.shop.PricesSpec', "assert App.settings().currency == 'EUR'\nassert Prices.gross(100) == 120")
        spockSpec('src/test/groovy', 'com.example.shop.InvoiceSpec',
                "assert App.settings().currency == 'EUR'\nassert \"\${Prices.gross(200)} \${App.settings().currency}\" == '240 EUR'")
        spockSpec('src/test/groovy', 'com.example.shop.LabelsSpec', "assert App.settings().currency == 'EUR'\nassert Labels.label('book') == 'BOOK'")
        jupiterTest('src/test/java', 'com.example.shop.TaxTest', '"EUR".equals(App.settings().get("currency")) && Tax.of(100) == 20')
        initRepository()
    }

    void 'every test a planted bug makes fail is inside the selection made for it'() {
        given: 'an index of the shop'
        run('test', '-Pgrails.test.index')

        expect: 'the settings were loaded by one test class, the first of the JVM'
        index().startupTests.size() == 1
        index().classes['com.example.shop.Config'] == index().startupTests

        when:
        Map<String, ShadowReport> reports = [:]
        Map<String, TestSelection> selections = [:]
        PLANTED_BUGS.each { String name, Map<String, String> bug ->
            File source = file("${MAIN}/${bug.file}")
            assert source.text.contains(bug.from)
            source.text = source.text.replace(bug.from, bug.to)
            run('selectTests', '-Pgrails.test.base=origin/main')
            selections[name] = selection()
            runAndFail('test', '-Pgrails.test.selection=build/test-selection.json', '-Pgrails.test.selection.shadow')
            reports[name] = ShadowReport.load(new File(projectDir, 'build/test-selection-shadow.json'))
            git('checkout', '--', '.')
        }

        then: 'no planted bug escapes the selection made for it, and each is caught'
        reports.collectEntries { String name, ShadowReport report -> [(name): report.escapes()] } ==
                PLANTED_BUGS.keySet().collectEntries { String name -> [(name): [:]] }
        reports.every { String name, ShadowReport report -> report.escapeCount() == 0 && report.caughtCount() >= 1 }

        and: 'every planted bug made the tests fail that depend on it'
        reports['tax'].caughtCount() == 3
        reports['label'].caughtCount() == 1
        reports['settings'].caughtCount() == 4

        and: 'the settings bug is caught because only the startup test executed the settings, which selects every test'
        selections['settings'].selectedBy.values().flatten().contains('only startup executes com.example.shop.Config')
        selections['settings'].tasks == [':test': ['com.example.shop.InvoiceSpec', 'com.example.shop.LabelsSpec', 'com.example.shop.PricesSpec',
                                                   'com.example.shop.TaxTest'] as Set]
    }

    /** Each bug changes one production class so that specific tests fail. */
    static final Map<String, Map<String, String>> PLANTED_BUGS = [
            tax: [file: 'Tax.groovy', from: 'net * 20 / 100', to: 'net * 21 / 100'],
            label: [file: 'Labels.groovy', from: 'toUpperCase()', to: 'toLowerCase()'],
            settings: [file: 'Config.groovy', from: "'EUR'", to: "'USD'"],
    ].asImmutable()
}
