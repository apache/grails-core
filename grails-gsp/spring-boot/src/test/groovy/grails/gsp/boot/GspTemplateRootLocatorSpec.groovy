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
package grails.gsp.boot

import java.nio.file.Files
import java.nio.file.Path

import spock.lang.Specification
import spock.lang.TempDir

import org.springframework.core.io.DefaultResourceLoader

import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator

class GspTemplateRootLocatorSpec extends Specification {

    @TempDir
    Path tempDir

    GrailsConventionGroovyPageLocator locator

    def setup() {
        Path templateRoot = tempDir.resolve('templates')
        Files.createDirectories(templateRoot.resolve('grails-app/shared'))
        Files.writeString(templateRoot.resolve('grails-app/shared/_main.gsp'), 'main')
        // Above the template root, which /.. reaches.
        Files.writeString(tempDir.resolve('outside.gsp'), 'outside')

        GspAutoConfiguration.GspTemplateEngineAutoConfiguration config = new GspAutoConfiguration.GspTemplateEngineAutoConfiguration()
        config.templateRoots = [templateRoot.toUri().toString()] as String[]
        locator = config.groovyPageLocator()
        locator.resourceLoader = new DefaultResourceLoader()
    }

    void 'a template URI is looked up under the template root with grails-app/views, which .. may step out of'() {
        expect: 'the URI keeps grails-app/views under the template root, so .. stays below the root'
        locator.findPage('/grails-app/views/../shared/_main.gsp') != null
    }

    void 'a template URI that reaches above the template root names no page'() {
        expect:
        locator.findPage('/../outside.gsp') == null
        locator.findPage('/grails-app/views/../../../outside.gsp') == null
    }
}
