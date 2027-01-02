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
package grails.boot.config

import org.springframework.context.support.GenericApplicationContext

import org.grails.scanner.app.Catalog
import org.grails.scanner.app.domain.Book
import org.grails.scanner.app.domain.nested.Chapter
import org.grails.scanner.app.services.Shelf
import spock.lang.Specification

class GrailsAutoConfigurationSpec extends Specification {

    void "an application whose packages are inside each other has the classes of all of them (limitScanningToApplication: #limited)"() {
        given: 'an application class that names its own package and packages inside it, as the compiler does'
        PackagesApplication application = new PackagesApplication(names: packageNames, limited: limited)
        application.applicationContext = new GenericApplicationContext()

        expect:
        application.classes().findAll { Class cls -> cls.name.startsWith('org.grails.scanner.') } as Set == [Catalog, Book, Chapter, Shelf] as Set

        where:
        limited | packageNames
        true    | ['org.grails.scanner.app', 'org.grails.scanner.app.domain', 'org.grails.scanner.app.services']
        false   | ['org.grails.scanner.app', 'org.grails.scanner.app.domain', 'org.grails.scanner.app.services']
        true    | ['org.grails.scanner.app.services', 'org.grails.scanner.app.domain.nested', 'org.grails.scanner.app']
        false   | ['org.grails.scanner.app.services', 'org.grails.scanner.app.domain.nested', 'org.grails.scanner.app']
    }

    static class PackagesApplication extends GrailsAutoConfiguration {

        Collection<String> names
        boolean limited

        @Override
        Collection<String> packageNames() {
            names
        }

        @Override
        protected boolean limitScanningToApplication() {
            limited
        }
    }
}
