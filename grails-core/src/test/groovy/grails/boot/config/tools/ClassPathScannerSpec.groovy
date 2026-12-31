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

package grails.boot.config.tools

import java.nio.file.Files
import java.nio.file.Path

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory
import spock.lang.Specification
import spock.lang.TempDir

import grails.persistence.Entity
import org.grails.core.InvisibleMarker
import org.grails.core.MarkedType
import org.grails.core.ScanMarker

/**
 * Created by graemerocher on 06/10/2016.
 */
class ClassPathScannerSpec extends Specification {

    void 'only visible type annotations match, independently of annotation values and member annotations'() {
        given:
        def scanner = new ClassPathScanner()

        expect:
        scanner.scan(MarkedType, ScanMarker) == [MarkedType] as Set
        scanner.scan(MarkedType, InvisibleMarker).empty
        scanner.scan(Application, Entity) == [Foo] as Set
        scanner.scan(MarkedType) { String name -> name == ScanMarker.name } == [MarkedType] as Set
        scanner.scan(MarkedType) { String name -> name == ScanMarker.name ? 'groovy truth' : null } == [MarkedType] as Set
    }

    void 'a runtime marker supplied only at compile time does not make a controller discoverable'(@TempDir Path classes) {
        given:
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes.toFile()))
        unit.addSource('Marker.groovy', '''
            package grails.optional
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy

            @Retention(RetentionPolicy.RUNTIME)
            @interface Marker {}
        ''')
        unit.addSource('BookController.groovy', '''
            package bookstore
            @grails.optional.Marker
            class BookController {}
        ''')
        unit.compile()
        def scanner = new ClassPathScanner()
        def urls = [classes.toUri().toURL()] as URL[]

        and: 'the controller is discovered when the marker is available'
        new URLClassLoader(urls, getClass().classLoader).withCloseable { loader ->
            def controller = loader.loadClass('bookstore.BookController')
            assert scanner.scan(controller) == [controller] as Set
        }

        when: 'a fresh application class loader can load the controller but lacks the marker'
        Files.delete(classes.resolve('grails/optional/Marker.class'))
        def discovered = new URLClassLoader(urls, getClass().classLoader).withCloseable { loader ->
            scanner.scan(loader.loadClass('bookstore.BookController'))
        }

        then:
        discovered.empty
    }

    void 'the annotation filter is only given annotations it can load'(@TempDir Path classes) {
        given:
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes.toFile()))
        unit.addSource('Marker.groovy', '''
            package grails.optional
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy

            @Retention(RetentionPolicy.RUNTIME)
            @interface Marker {}
        ''')
        unit.addSource('Target.groovy', '''
            package filtered
            @grails.optional.Marker
            class Target {}
        ''')
        unit.compile()
        if (!markerAvailable) {
            Files.delete(classes.resolve('grails/optional/Marker.class'))
        }
        def loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        def target = loader.loadClass('filtered.Target')
        def seen = []

        when:
        def discovered = new ClassPathScanner().scan(target) { String name ->
            seen << name
            loader.loadClass(name).isAnnotation()
        }

        then:
        discovered == (markerAvailable ? [target] as Set : [] as Set)
        seen.contains('grails.optional.Marker') == markerAvailable

        cleanup:
        loader?.close()

        where:
        markerAvailable << [false, true]
    }

    void 'a class annotated only with @Deprecated is skipped by the type and the closure scan'(@TempDir Path classes) {
        given:
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes.toFile()))
        unit.addSource('Outdated.groovy', '''
            package outdated
            @Deprecated
            class Outdated {}
        ''')
        unit.compile()
        def loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        def target = loader.loadClass('outdated.Outdated')
        def scanner = new ClassPathScanner()
        def seen = []

        expect:
        target.isAnnotationPresent(Deprecated)
        scanner.scan(target, Deprecated).empty
        scanner.scan(target) { String name -> seen << name }.empty
        !seen.contains(Deprecated.name)

        cleanup:
        loader?.close()
    }

    void 'an annotation value of #annotation without #missing is answered like Spring answers it'(@TempDir Path classes) {
        given:
        def unit = new CompilationUnit(new CompilerConfiguration(targetDirectory: classes.toFile()))
        unit.addSource('Values.groovy', '''
            package values
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy

            enum Kind { YES }
            class Referenced {}

            @Retention(RetentionPolicy.RUNTIME)
            @interface Nested {}

            @Retention(RetentionPolicy.RUNTIME)
            @interface Marker {
                Kind kind() default Kind.YES
                Kind[] kinds() default []
                Class type() default Object
                Nested[] nested() default []
            }
        ''')
        unit.addSource('Target.groovy', """
            package values
            @Marker($annotation)
            class Target {}
        """)
        unit.compile()
        if (missing) {
            Files.delete(classes.resolve("values/${missing}.class"))
        }
        def loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        def scanner = new ClassPathScanner()
        def resolver = new PathMatchingResourcePatternResolver(loader)

        when:
        def expected = outcome {
            def reader = new SimpleMetadataReaderFactory(loader).getMetadataReader('values.Target')
            reader.annotationMetadata.annotationTypes.contains('values.Marker')
        }
        def actual = outcome {
            scanner.scan(loader, resolver, ['values']) { String name -> name == 'values.Marker' }*.name.contains('values.Target')
        }

        then:
        actual == expected
        actual == (typeName ? [TypeNotPresentException, typeName] : true)

        cleanup:
        loader?.close()

        where:
        annotation            | missing      || typeName
        'kind = Kind.YES'     | null         || null
        'kind = Kind.YES'     | 'Kind'       || 'values.Kind'
        'kinds = [Kind.YES]'  | 'Kind'       || 'values.Kind'
        'nested = [@Nested]'  | null         || null
        'nested = [@Nested]'  | 'Nested'     || 'values.Nested'
        'type = Referenced'   | 'Referenced' || null
    }

    private static Object outcome(Closure<Boolean> scan) {
        try {
            scan.call()
        } catch (TypeNotPresentException e) {
            [e.class, e.typeName()]
        }
    }

    void 'the same immutable package list can be reused across startup phases'() {
        given:
        def packages = List.of(Application.packageName, Application.packageName)

        expect:
        new ClassPathScanner().scan(Application, packages, Entity) == [Foo] as Set
        packages.size() == 2
    }

    void "Test classpath scanner with package names"() {
        when:"the classpath is scanned"
        ClassPathScanner scanner = new ClassPathScanner()
        def results = scanner.scan(Application, ["grails.boot.config.tools"])

        then:"the results are correct"
        results.size() == 1
        results.contains(Foo)
        Foo.classLoader == Application.classLoader
    }

    void "Test classpath scanner with application"() {
        when:"the classpath is scanned"
        ClassPathScanner scanner = new ClassPathScanner()
        def results = scanner.scan(Application)

        then:"the results are correct"
        results.size() == 1
        results.contains(Foo)
    }
}

class Application {

}

@Entity
class Foo {}
