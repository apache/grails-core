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
package org.apache.grails.gradle.testselection.index

import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import org.jacoco.core.data.ExecutionData
import org.jacoco.core.data.ExecutionDataWriter
import org.jacoco.core.data.SessionInfo
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import spock.lang.Specification
import spock.lang.TempDir

class TestIndexBuilderSpec extends Specification {

    @TempDir
    File tempDir

    void 'execution data per test becomes the classes each test executes, inner and closure classes folded into their outer class'() {
        given: 'a unit task and an integration task that both ran FooSpec'
        File unit = new File(tempDir, 'test')
        File integration = new File(tempDir, 'integrationTest')
        writeExec(new File(unit, 'com.example.FooSpec.exec'), [
                'com/example/Foo': hit(),
                'com/example/Foo$_bar_closure1': hit(),
                'com/example/FooSpec': hit(),
                'com/example/support/Helper': hit(),
                'com/example/Unused': missed(),
        ])
        writeExec(new File(unit, 'com.example.BarSpec.exec'), [
                'com/example/Bar': hit(),
                'com/example/Bar$Inner': hit(),
                'com/example/support/Helper': hit(),
        ])
        writeExec(new File(integration, 'com.example.FooSpec.exec'), ['com/example/Foo': hit()])
        // a nested test class records its own file; it folds into its outer class like any other
        writeExec(new File(integration, 'com.example.NestedTest$Inner.exec'), ['com/example/Baz': hit()])
        new File(integration, 'notes.txt').text = 'not execution data'

        when:
        TestIndex index = TestIndexBuilder.build([':app:test': unit, ':app:integrationTest': integration, ':app:missing': new File(tempDir, 'missing')],
                'abc123', Instant.parse('2026-12-02T10:15:30.789Z'))

        then:
        index.commit == 'abc123'
        index.built == '2026-12-02T10:15:30Z'
        index.tests == [
                'com.example.BarSpec': [':app:test'] as Set,
                'com.example.FooSpec': [':app:integrationTest', ':app:test'] as Set,
                'com.example.NestedTest': [':app:integrationTest'] as Set,
        ]

        and: 'a runnable test is not covered by itself, but test support stays and a class without hits is absent'
        index.classes == [
                'com.example.Bar': ['com.example.BarSpec'] as Set,
                'com.example.Baz': ['com.example.NestedTest'] as Set,
                'com.example.Foo': ['com.example.FooSpec'] as Set,
                'com.example.support.Helper': ['com.example.BarSpec', 'com.example.FooSpec'] as Set,
        ]

        and:
        index.testsCovering('com.example.support.Helper') == ['com.example.BarSpec', 'com.example.FooSpec'] as Set
        index.testsCovering('com.example.Unused').isEmpty()
        index.isTest('com.example.FooSpec')
        !index.isTest('com.example.Foo')
        index.tasksOf('com.example.FooSpec') == [':app:integrationTest', ':app:test'] as Set
        index.tasksOf('com.example.Nope').isEmpty()
        index.testsOf(':app:test') == ['com.example.BarSpec', 'com.example.FooSpec'] as Set
        index.tasks() == [':app:integrationTest', ':app:test'] as Set
    }

    void 'the startup markers of the recorder become the startup tests, of every task'() {
        given: 'FooSpec was first in one JVM of each task, BarSpec in another JVM of the unit task'
        File unit = new File(tempDir, 'test')
        File integration = new File(tempDir, 'integrationTest')
        writeExec(new File(unit, 'com.example.FooSpec.exec'), ['com/example/Foo': hit()])
        writeExec(new File(unit, 'com.example.BarSpec.exec'), ['com/example/Bar': hit()])
        writeExec(new File(unit, 'com.example.BazSpec.exec'), ['com/example/Baz': hit()])
        writeExec(new File(integration, 'com.example.FooSpec.exec'), ['com/example/Foo': hit()])
        new File(unit, 'com.example.FooSpec.startup').createNewFile()
        new File(unit, 'com.example.BarSpec.startup').createNewFile()
        new File(integration, 'com.example.FooSpec.startup').createNewFile()
        // a marker without execution data names no test of the index
        new File(integration, 'com.example.GoneSpec.startup').createNewFile()

        when:
        TestIndex index = TestIndexBuilder.build([':app:test': unit, ':app:integrationTest': integration], 'abc123')

        then:
        index.startupTests == ['com.example.BarSpec', 'com.example.FooSpec'] as Set
        index.isStartupTest('com.example.FooSpec')
        !index.isStartupTest('com.example.BazSpec')
        index.tests.keySet() == ['com.example.BarSpec', 'com.example.BazSpec', 'com.example.FooSpec'] as Set

        and: 'the key round-trips, and an index written before it existed has no startup tests'
        TestIndex.fromJson(index.toJson()).startupTests == index.startupTests
        index.toJson().contains('"startupTests"')
        TestIndex.fromJson('{"version": 1, "commit": "abc", "tests": {"a.ASpec": [":test"]}, "classes": {"a.A": ["a.ASpec"]}}').startupTests.isEmpty()
    }

    void 'each executed class is filed under the source file its class file names, found on the classpath of the task that ran it'() {
        given: 'classes compiled into a directory and a jar, some from a file not named after them'
        File classes = new File(tempDir, 'classes')
        writeClass(classes, 'com/example/shop/PriceRules', 'Pricing.groovy')
        writeClass(classes, 'com/example/shop/Tax', 'Tax.groovy')
        writeClass(classes, 'com/example/shop/Rounding', 'Tax.groovy')
        writeClass(classes, 'com/example/shop/Order', 'Order.groovy')
        writeClass(classes, 'com/example/shop/PaymentSpec', 'PaymentSpec.groovy')
        writeClass(classes, 'com/example/shop/Cards', 'PaymentSpec.groovy')
        writeClass(classes, 'Script', 'build.groovy')
        writeClass(classes, 'com/example/shop/Nameless', null)
        File jar = new File(tempDir, 'libs/shop-core.jar')
        writeJar(jar, ['com/example/core/Fees': 'Fees.java', 'com/example/core/Surcharge': 'Fees.java',
                       // a class of the same name earlier on the classpath wins, as in the test JVM
                       'com/example/shop/Order': 'Elsewhere.groovy'])

        and: 'the execution data of two tasks, the second without a classpath file'
        File unit = new File(tempDir, 'test')
        writeExec(new File(unit, 'com.example.shop.CheckoutSpec.exec'), [
                'com/example/shop/PriceRules': hit(),
                'com/example/shop/Rounding': hit(),
                'com/example/shop/Rounding$_up_closure1': hit(),
                'com/example/shop/Order': hit(),
                'com/example/core/Surcharge': hit(),
                'com/example/shop/Nameless': hit(),
                'Script': hit(),
                // generated at run time: no class file on the classpath
                'com/example/shop/Basket_$$_jvst1': hit(),
        ])
        writeExec(new File(unit, 'com.example.shop.PaymentSpec.exec'), [
                'com/example/shop/PaymentSpec': hit(),
                'com/example/shop/Cards': hit(),
                'com/example/shop/Tax': hit(),
        ])
        new File(unit, TestIndexBuilder.CLASSPATH_FILE).text = [new File(tempDir, 'missing'), classes, new File(tempDir, 'notes.txt'), jar]
                .collect { File f -> f.absolutePath }.join('\n') + '\n'
        new File(tempDir, 'notes.txt').text = 'not a jar'
        File integration = new File(tempDir, 'integrationTest')
        writeExec(new File(integration, 'com.example.shop.FeesSpec.exec'), ['com/example/core/Fees': hit()])

        when:
        TestIndex index = TestIndexBuilder.build([':test': unit, ':integrationTest': integration], 'abc123')

        then: 'a file holds every class compiled from it, tests included, whatever their names'
        index.sources == [
                'build.groovy': ['Script'] as Set,
                'com/example/core/Fees.java': ['com.example.core.Surcharge'] as Set,
                'com/example/shop/Order.groovy': ['com.example.shop.Order'] as Set,
                'com/example/shop/PaymentSpec.groovy': ['com.example.shop.Cards', 'com.example.shop.PaymentSpec'] as Set,
                'com/example/shop/Pricing.groovy': ['com.example.shop.PriceRules'] as Set,
                'com/example/shop/Tax.groovy': ['com.example.shop.Rounding', 'com.example.shop.Tax'] as Set,
        ]
        index.classesIn('com/example/shop/Tax.groovy') == ['com.example.shop.Rounding', 'com.example.shop.Tax'] as Set
        index.classesIn('com/example/shop/Basket.groovy').isEmpty()

        and: 'a class with no class file, with no source file, or run by a task without a classpath file is in the index, under no source'
        index.classes.keySet().containsAll(['com.example.shop.Basket_', 'com.example.shop.Nameless', 'com.example.core.Fees'])
        !index.sources.values().flatten().any { Object name -> name in ['com.example.shop.Basket_', 'com.example.shop.Nameless', 'com.example.core.Fees'] }

        and: 'the key round-trips, and an index written before it existed has none'
        TestIndex.fromJson(index.toJson()).sources == index.sources
        TestIndex.fromJson('{"version": 1, "commit": "abc", "tests": {"a.ASpec": [":test"]}, "classes": {"a.A": ["a.ASpec"]}}').sources.isEmpty()
    }

    void 'the outer class of a VM class name'() {
        expect:
        TestIndexBuilder.outerClassName('com/example/Foo$_closure1') == 'com.example.Foo'
        TestIndexBuilder.outerClassName('com/example/Foo$Bar$Baz') == 'com.example.Foo'
        TestIndexBuilder.outerClassName('com/example/Foo') == 'com.example.Foo'
        TestIndexBuilder.outerClassName('com.example.FooSpec') == 'com.example.FooSpec'
    }

    void 'the index round-trips through json'() {
        given:
        File unit = new File(tempDir, 'test')
        writeExec(new File(unit, 'com.example.FooSpec.exec'), ['com/example/Foo': hit(), 'com/example/support/Helper': hit()])
        TestIndex index = TestIndexBuilder.build([':app:test': unit], 'abc123')
        File file = new File(tempDir, 'test-index.json')
        file.text = index.toJson()

        when:
        TestIndex loaded = TestIndex.load(file)

        then:
        loaded.commit == 'abc123'
        loaded.built == index.built
        loaded.tests == index.tests
        loaded.classes == index.classes
        loaded.startupTests.isEmpty()
        TestIndex.fromJson(index.toJson()).toJson() == index.toJson()
        file.text.contains('"tests"')
        file.text.contains('"version": 1')
    }

    void 'an index of another version is refused'() {
        when:
        TestIndex.fromJson('{"version": 2, "tests": {}, "classes": {}}')

        then:
        IllegalArgumentException e = thrown()
        e.message.contains('version 2')
    }

    private static boolean[] hit() {
        [true, false] as boolean[]
    }

    private static boolean[] missed() {
        [false, false] as boolean[]
    }

    /** A class file of the given VM name that names the given source file, or none when it is null. */
    private static byte[] classFile(String vmName, String sourceFile) {
        ClassWriter writer = new ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, vmName, null, 'java/lang/Object', null)
        if (sourceFile) {
            writer.visitSource(sourceFile, null)
        }
        writer.visitEnd()
        writer.toByteArray()
    }

    private static void writeClass(File dir, String vmName, String sourceFile) {
        File file = new File(dir, "${vmName}.class")
        file.parentFile.mkdirs()
        file.bytes = classFile(vmName, sourceFile)
    }

    private static void writeJar(File jar, Map<String, String> classes) {
        jar.parentFile.mkdirs()
        jar.withOutputStream { OutputStream out ->
            ZipOutputStream zip = new ZipOutputStream(out)
            classes.each { String vmName, String sourceFile ->
                zip.putNextEntry(new ZipEntry("${vmName}.class"))
                zip.write(classFile(vmName, sourceFile))
                zip.closeEntry()
            }
            zip.finish()
        }
    }

    private static void writeExec(File file, Map<String, boolean[]> classes) {
        file.parentFile.mkdirs()
        file.withOutputStream { OutputStream out ->
            ExecutionDataWriter writer = new ExecutionDataWriter(out)
            writer.visitSessionInfo(new SessionInfo(file.name, 0L, 0L))
            long id = 1
            classes.each { String vmName, boolean[] probes ->
                writer.visitClassExecution(new ExecutionData(id++, vmName, probes))
            }
            writer.flush()
        }
    }
}
