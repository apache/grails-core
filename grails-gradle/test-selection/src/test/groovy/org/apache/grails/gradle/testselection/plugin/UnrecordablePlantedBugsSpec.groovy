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
 * Plants bugs in classes whose use coverage cannot record, and checks in shadow mode that every test class a bug makes
 * fail is inside the selection made for it. JaCoCo records a class only when code of it runs: an annotation has no
 * code, and the constants of a Java class are copied into the classes that use them, or read without running any of
 * its code. A modified file of such classes, which no recorded test executed, runs everything.
 *
 * <p>A Groovy class is recorded when Groovy code reads its constants: groovyc copies no constant into the classes that
 * use it, and initializes the class, which runs its static initializer. javac copies the {@code static final}
 * primitive constants of a Groovy class too, so a Groovy interface constant read from Java is not recorded.</p>
 *
 * <p>A modified class with code that no test executes is left as it was: a full run does not run it either, so no
 * test can fail for it, and it counts towards {@code unindexedLimit}.</p>
 */
class UnrecordablePlantedBugsSpec extends TestSelectionFunctionalSpec {

    static final String GROOVY = 'src/main/groovy/com/example/shop'
    static final String JAVA = 'src/main/java/com/example/shop'
    static final String UNRECORDABLE = 'coverage cannot record what depends on these files: their classes have no code, ' +
            'or declare constants that compilers copy into the classes that use them'

    void setup() {
        write('settings.gradle', "rootProject.name = 'shop'\n")
        write('build.gradle', '''\
            plugins {
                id 'groovy'
                id 'org.apache.grails.gradle.test-selection-aggregate'
            }
            ''' + fixtureWiring())
        write("${JAVA}/Limit.java", '''\
            package com.example.shop;

            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;

            @Retention(RetentionPolicy.RUNTIME)
            @Target(ElementType.TYPE)
            public @interface Limit {
                int value() default 3;
            }
            ''')
        write("${GROOVY}/Basket.groovy", '''\
            package com.example.shop

            @Limit
            class Basket {
                static int limit() { Basket.getAnnotation(Limit).value() }
            }
            ''')
        write("${JAVA}/Quantities.java", '''\
            package com.example.shop;

            public final class Quantities {
                public static final int MAX_ITEMS = 3;

                private Quantities() {
                }
            }
            ''')
        write("${JAVA}/Cart.java", '''\
            package com.example.shop;

            public class Cart {
                public static boolean fits(int items) {
                    return items <= Quantities.MAX_ITEMS;
                }
            }
            ''')
        write("${JAVA}/Thresholds.java", '''\
            package com.example.shop;

            public class Thresholds {
                public static final long FREE_SHIPPING = 50L;
            }
            ''')
        write("${GROOVY}/Delivery.groovy", '''\
            package com.example.shop

            class Delivery {
                static boolean free(long total) { total >= Thresholds.FREE_SHIPPING }
            }
            ''')
        write("${JAVA}/Sizes.java", '''\
            package com.example.shop;

            public interface Sizes {
                int SMALL = 1;
            }
            ''')
        write("${JAVA}/Parcel.java", '''\
            package com.example.shop;

            public class Parcel {
                public static String size(int weight) {
                    return weight <= Sizes.SMALL ? "small" : "large";
                }
            }
            ''')
        write("${GROOVY}/Retries.groovy", '''\
            package com.example.shop

            import java.lang.annotation.ElementType
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            import java.lang.annotation.Target

            @Retention(RetentionPolicy.RUNTIME)
            @Target(ElementType.TYPE)
            @interface Retries {
                int value() default 2
            }
            ''')
        write("${GROOVY}/Job.groovy", '''\
            package com.example.shop

            @Retries
            class Job {
                static int retries() { Job.getAnnotation(Retries).value() }
            }
            ''')
        write("${GROOVY}/Weights.groovy", '''\
            package com.example.shop

            interface Weights {
                int HEAVY = 20
            }
            ''')
        // a Java class compiled jointly with the Groovy classes, which reads the constant of a Groovy interface
        write("${GROOVY}/Freight.java", '''\
            package com.example.shop;

            public class Freight {
                public static boolean heavy(int kilos) {
                    return kilos >= Weights.HEAVY;
                }
            }
            ''')
        write("${GROOVY}/Paging.groovy", '''\
            package com.example.shop

            class Paging {
                static final int PAGE_SIZE = 10
            }
            ''')
        write("${GROOVY}/Pager.groovy", '''\
            package com.example.shop

            class Pager {
                static int pages(int items) { (items + Paging.PAGE_SIZE - 1).intdiv(Paging.PAGE_SIZE) }
            }
            ''')
        groovyClass('src/main/groovy', 'com.example.shop.Audit', 'static String line(String text) { "audit: ${text}" }')
        spockSpec('src/test/groovy', 'com.example.shop.BasketSpec', 'assert Basket.limit() == 3')
        spockSpec('src/test/groovy', 'com.example.shop.CartSpec', 'assert Cart.fits(3)')
        spockSpec('src/test/groovy', 'com.example.shop.DeliverySpec', 'assert Delivery.free(50L)')
        spockSpec('src/test/groovy', 'com.example.shop.ParcelSpec', "assert Parcel.size(1) == 'small'")
        spockSpec('src/test/groovy', 'com.example.shop.JobSpec', 'assert Job.retries() == 2')
        spockSpec('src/test/groovy', 'com.example.shop.FreightSpec', 'assert Freight.heavy(20)')
        spockSpec('src/test/groovy', 'com.example.shop.PagerSpec', 'assert Pager.pages(25) == 3')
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
        selection.selective == !everything
        selection.reason == (everything ? "${UNRECORDABLE}: ${path}".toString() : 'selected from the test index')
        selection.unindexedClasses.isEmpty()

        where:
        planted                                         | path                       | from             | to               || failing          | everything
        'an annotation default, read at run time'       | "${JAVA}/Limit.java"       | 'default 3'      | 'default 2'      || ['BasketSpec']   | true
        'a Java constant, copied into a Java class'     | "${JAVA}/Quantities.java"  | 'MAX_ITEMS = 3'  | 'MAX_ITEMS = 2'  || ['CartSpec']     | true
        'a Java constant, read by a Groovy class'       | "${JAVA}/Thresholds.java"  | '50L'            | '60L'            || ['DeliverySpec'] | true
        'a Java interface constant'                     | "${JAVA}/Sizes.java"       | 'SMALL = 1'      | 'SMALL = 0'      || ['ParcelSpec']   | true
        'a Groovy annotation default, read at run time' | "${GROOVY}/Retries.groovy" | 'default 2'      | 'default 1'      || ['JobSpec']      | true
        'a Groovy interface constant, read from Java'   | "${GROOVY}/Weights.groovy" | 'HEAVY = 20'     | 'HEAVY = 30'     || ['FreightSpec']  | true
        'a Groovy constant, read by a Groovy class'     | "${GROOVY}/Paging.groovy"  | 'PAGE_SIZE = 10' | 'PAGE_SIZE = 20' || ['PagerSpec']    | false
    }

    void 'a modified class with code that no test executes still selects nothing, and no test fails outside the selection'() {
        given: 'an index of the shop, in which no test executes Audit'
        run('test', '-Pgrails.test.index')
        assert !index().classes.containsKey('com.example.shop.Audit')

        when:
        File source = file("${GROOVY}/Audit.groovy")
        source.text = source.text.replace('audit: ', 'AUDIT: ')
        run('selectTests', '-Pgrails.test.base=origin/main')
        run('test', '-Pgrails.test.selection=build/test-selection.json', '-Pgrails.test.selection.shadow')
        ShadowReport report = ShadowReport.load(new File(projectDir, 'build/test-selection-shadow.json'))

        then: 'the selection is selective, selects nothing, and lists the class'
        selection().selective
        selection().tasks.isEmpty()
        selection().unindexedClasses == ['com.example.shop.Audit'] as Set

        and: 'a full run fails no test for it'
        report.escapes() == [:]
        report.caughtCount() == 0
        report.executedCount() == 7
    }
}
