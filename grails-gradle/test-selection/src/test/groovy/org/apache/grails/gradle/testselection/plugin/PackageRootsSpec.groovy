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

import spock.lang.Specification
import spock.lang.TempDir

class PackageRootsSpec extends Specification {

    @TempDir
    File dir

    File source(String path) {
        File file = new File(dir, path)
        file.parentFile.mkdirs()
        file.text = ''
        file
    }

    File at(String path) {
        new File(dir, path)
    }

    void 'packages are cut to their first two segments'() {
        given:
        source('main/com/acme/store/Book.groovy')
        source('main/com/acme/store/web/BookController.groovy')
        source('test/com/acme/common/HelperSpec.java')
        source('kotlin/org/example/thing/Thing.kt')

        expect:
        PackageRoots.derive([at('main'), at('test'), at('kotlin')]) == ['com.acme.*', 'org.example.*']
    }

    void 'a one-segment package gives itself, and a class in the default package its own name and nested classes'() {
        given:
        source('grails-app/controllers/app1/HomeController.groovy')
        source('src/Application.groovy')

        expect:
        PackageRoots.derive([at('grails-app/controllers'), at('src')]) == ['Application', 'Application$*', 'app1.*']
    }

    void 'a source at the first level covers the roots below it'() {
        given:
        source('main/com/Top.java')
        source('main/com/acme/Deeper.java')

        expect:
        PackageRoots.derive([at('main')]) == ['com.*']
    }

    void 'directories that cannot be packages, other files and missing directories are ignored'() {
        given:
        source('main/META-INF/services/x.txt')
        source('main/.idea/x.groovy')
        source('main/notes.md')
        source('main/com/acme/x.properties')

        expect: 'com/acme is a package directory even without a source of its own'
        PackageRoots.derive([at('main'), at('missing')]) == ['com.acme.*']
        PackageRoots.derive([at('missing')]) == []
    }
}
