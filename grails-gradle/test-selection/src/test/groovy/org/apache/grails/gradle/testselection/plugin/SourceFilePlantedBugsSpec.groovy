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
 * Plants bugs in classes whose source file is not named after them, and checks in shadow mode that every test class a
 * bug makes fail is inside the selection made for it. A changed file is matched to the classes compiled from it, as
 * their class files name it, so a class declared in a file of another name is found like any other.
 *
 * <p>The shapes are those of this repository's own sources: a file that declares one class of another name
 * ({@code WriterFilteringMap.groovy} declares {@code WriteFilteringMap}), a file that declares further classes
 * ({@code GormApiResolver.groovy} and its datastore selectors), a Java file with a package-private class
 * ({@code CustomTriggerFactoryBean.java} and {@code StringEditor}), an enum in another class's file
 * ({@code Employee.groovy} and {@code EmployeeStatus}), and a helper declared in a specification's file.</p>
 */
class SourceFilePlantedBugsSpec extends TestSelectionFunctionalSpec {

    static final String MAIN = 'src/main/groovy/com/example/shop'
    static final String JAVA = 'src/main/java/com/example/shop'
    static final String TEST = 'src/test/groovy/com/example/shop'

    void setup() {
        write('settings.gradle', "rootProject.name = 'shop'\n")
        write('build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection-aggregate'
            }
            ''' + fixtureWiring())
        write("${MAIN}/Pricing.groovy", '''\
            package com.example.shop

            class PriceRules {
                static long discount(long net) { net.intdiv(10) }
            }
            ''')
        write("${MAIN}/Tax.groovy", '''\
            package com.example.shop

            class Tax {
                static long of(long net) { (net * 20).intdiv(100) }
            }

            class Rounding {
                static long up(long value) { (value + 9).intdiv(10) * 10 }
            }
            ''')
        write("${JAVA}/Fees.java", '''\
            package com.example.shop;

            public class Fees {
                public static long of(long net) {
                    return Surcharge.add(net);
                }
            }

            class Surcharge {
                static long add(long net) {
                    return net + 5;
                }
            }
            ''')
        write("${MAIN}/Order.groovy", '''\
            package com.example.shop

            class Order {
                static long total(List<Long> lines) { lines.sum() as long }
            }

            enum Status {
                OPEN, PAID

                String label() { name().toLowerCase() }
            }
            ''')
        groovyClass('src/main/groovy', 'com.example.shop.Labels', 'static String label(String name) { name.toUpperCase() }')
        write("${TEST}/PaymentSpec.groovy", '''\
            package com.example.shop

            import spock.lang.Specification

            class PaymentSpec extends Specification {
                void 'it runs'() {
                    expect:
                    Cards.valid('1234567812345678')
                }
            }

            class Cards {
                static boolean valid(String number) { number.length() == 16 }
            }
            ''')
        spockSpec('src/test/groovy', 'com.example.shop.CheckoutSpec', 'assert PriceRules.discount(100) == 10')
        spockSpec('src/test/groovy', 'com.example.shop.TaxSpec', 'assert Tax.of(100) == 20')
        spockSpec('src/test/groovy', 'com.example.shop.InvoiceSpec', 'assert Tax.of(200) == 40')
        spockSpec('src/test/groovy', 'com.example.shop.RoundedTotalSpec', 'assert Rounding.up(41) == 50')
        spockSpec('src/test/groovy', 'com.example.shop.FeesSpec', 'assert Fees.of(100) == 105')
        spockSpec('src/test/groovy', 'com.example.shop.ShippingSpec', 'assert Surcharge.add(10) == 15')
        spockSpec('src/test/groovy', 'com.example.shop.OrderSpec', 'assert Order.total([10L, 20L]) == 30')
        spockSpec('src/test/groovy', 'com.example.shop.ReceiptSpec', "assert Status.PAID.label() == 'paid'")
        spockSpec('src/test/groovy', 'com.example.shop.RefundSpec', "assert Cards.valid('8765432187654321')")
        spockSpec('src/test/groovy', 'com.example.shop.LabelsSpec', "assert Labels.label('book') == 'BOOK'")
        initRepository()
    }

    void 'a bug planted in #planted is inside the selection made for it'() {
        given: 'an index of the shop'
        run('test', '-Pgrails.test.index')

        when: 'the bug is planted and the tests are selected'
        File source = file(path)
        assert source.text.count(from) == 1
        source.text = source.text.replace(from, to)
        run('selectTests', '-Pgrails.test.base=origin/main')
        TestSelection selection = selection()

        and: 'every test runs in shadow mode'
        runAndFail('test', '-Pgrails.test.selection=build/test-selection.json', '-Pgrails.test.selection.shadow')
        ShadowReport report = ShadowReport.load(new File(projectDir, 'build/test-selection-shadow.json'))

        then: 'the tests the bug makes fail are selected, and none escapes'
        report.escapes() == [:]
        report.tasks[':test'].caught() == failing.collect { String test -> "com.example.shop.${test}".toString() } as Set
        selection.selective
        selection.unindexedClasses.isEmpty()

        where:
        planted                                  | path                         | from          | to            || failing
        'a file named after no class it holds'   | "${MAIN}/Pricing.groovy"     | 'intdiv(10)'  | 'intdiv(5)'   || ['CheckoutSpec']
        'the second class of a file'             | "${MAIN}/Tax.groovy"         | '(value + 9)' | '(value + 5)' || ['RoundedTotalSpec']
        'a package-private class of a Java file' | "${JAVA}/Fees.java"          | 'net + 5'     | 'net + 6'     || ['FeesSpec', 'ShippingSpec']
        'an enum in another class\'s file'       | "${MAIN}/Order.groovy"       | 'toLowerCase' | 'toUpperCase' || ['ReceiptSpec']
        'a helper in a specification\'s file'    | "${TEST}/PaymentSpec.groovy" | '== 16'       | '== 15'       || ['PaymentSpec', 'RefundSpec']
    }
}
