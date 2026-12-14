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

package org.grails.forge.util

import org.grails.forge.template.URLTemplate
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

class IOFeatureUtilSpec extends Specification {

    @TempDir
    Path tempDir

    ClassLoader originalClassLoader

    void setup() {
        originalClassLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = new URLClassLoader([tempDir.toUri().toURL()] as URL[], (ClassLoader) null)
    }

    void cleanup() {
        Thread.currentThread().contextClassLoader = originalClassLoader
    }

    void "walk adds a template for every regular file and none for a directory"() {
        given:
        Path templates = Files.createDirectories(tempDir.resolve('templates'))
        Files.createDirectories(templates.resolve('empty'))
        Files.createDirectories(templates.resolve('nested'))
        Files.writeString(templates.resolve('first.txt'), 'first')
        Files.writeString(templates.resolve('nested').resolve('second.txt'), 'second')
        Map<String, URLTemplate> added = [:]

        when:
        IOFeatureUtil.walk(templates) { String relativePath, URLTemplate template ->
            added[relativePath] = template
            null
        }

        then:
        added.keySet() == ['templates/first.txt', 'templates/nested/second.txt'] as Set
        added.every { String relativePath, URLTemplate template -> template.path == relativePath }

        and:
        ByteArrayOutputStream written = new ByteArrayOutputStream()
        added['templates/nested/second.txt'].write(written)
        written.toString() == 'second'
    }

    void "walk adds nothing for a path that does not exist"() {
        given:
        List<String> added = []

        when:
        IOFeatureUtil.walk(tempDir.resolve('missing')) { String relativePath, URLTemplate template ->
            added << relativePath
            null
        }

        then:
        added.empty
    }
}
