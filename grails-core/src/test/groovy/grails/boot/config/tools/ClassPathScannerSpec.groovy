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

import spock.lang.Specification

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
