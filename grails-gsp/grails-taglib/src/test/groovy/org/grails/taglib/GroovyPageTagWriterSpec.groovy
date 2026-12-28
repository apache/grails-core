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
package org.grails.taglib


import spock.lang.Issue
import spock.lang.Specification

class GroovyPageTagWriterSpec extends Specification {

    void 'a tag body can grow across chunks and stream into another writer'() {
        given:
        def writer = new GroovyPageTagWriter()
        String row = '<p>Résumé 漢字</p>'
        def target = new StringWriter()

        when:
        250.times { writer.print(row) }
        writer.buffer.writeTo(target)

        then:
        target.toString() == row * 250
        writer.toString() == target.toString()
    }

    @Issue("GRAILS-10666")
    def "toString returns string value"() {
        given:
            def groovyPageTagWriter = new GroovyPageTagWriter()
        when:
            groovyPageTagWriter.print("Hello world")
        then:
            groovyPageTagWriter.toString() == 'Hello world'
    }
}
