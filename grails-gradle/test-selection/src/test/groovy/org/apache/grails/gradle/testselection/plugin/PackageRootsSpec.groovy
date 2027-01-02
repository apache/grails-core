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

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    void 'a test task\'s classpath adds the roots of the build\'s own classes, in class directories and jars below the build\'s root'() {
        given: 'a class directory and a jar of the build, and a jar of a dependency outside it'
        File root = at('build-root')
        source('build-root/app/build/classes/groovy/main/com/acme/shop/Greeter.class')
        source('build-root/app/build/classes/groovy/main/com/acme/shop/Greeter$_greet_closure1.class')
        File lib = jar('build-root/lib/build/libs/lib.jar', ['org/other/text/Strings.class', 'org/other/text/deep/Deeper.class',
                                                              'tools/Tool.class', 'Main.class', 'Main$Nested.class', 'module-info.class',
                                                              'META-INF/versions/21/io/later/Later.class', 'org/other/package-info.class',
                                                              'notes.txt'])
        File dependency = jar('cache/dependency.jar', ['io/vendor/Vendor.class'])

        expect:
        PackageRoots.ofClasspath(['com.acme.*'], [at('build-root/app/build/classes/groovy/main'), lib, dependency, at('build-root/missing')], root) ==
                ['Main', 'Main$*', 'com.acme.*', 'org.other.*', 'tools.*']
        PackageRoots.ofClasspath(['com.*'], [at('build-root/app/build/classes/groovy/main')], root) == ['com.*']
    }

    File jar(String path, List<String> entries) {
        File file = at(path)
        file.parentFile.mkdirs()
        file.withOutputStream { OutputStream out ->
            ZipOutputStream zip = new ZipOutputStream(out)
            entries.each { String name ->
                zip.putNextEntry(new ZipEntry(name))
                zip.closeEntry()
            }
            zip.finish()
        }
        file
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
