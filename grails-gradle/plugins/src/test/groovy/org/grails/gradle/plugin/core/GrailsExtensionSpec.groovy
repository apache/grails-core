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
package org.grails.gradle.plugin.core

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification

/**
 * Unit-level tests for {@link GrailsExtension} using {@link ProjectBuilder}.
 *
 * <p>Focuses on the {@link GrailsExtension#getBom} property - which BOM (if any) the
 * Grails Gradle plugin applies automatically - and the backward-compatible bridge from
 * the deprecated {@code springDependencyManagement} flag onto it.</p>
 *
 * @since 8.0
 */
class GrailsExtensionSpec extends Specification {

    def "bom defaults to grails-bom"() {
        given:
        Project project = ProjectBuilder.builder().build()

        when:
        GrailsExtension extension = new GrailsExtension(project)

        then:
        extension.bom.get() == GrailsExtension.DEFAULT_BOM
        extension.bom.get() == 'grails-bom'
    }

    def "bom can be set to a different curated variant"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.bom = 'grails-micronaut-bom'

        then:
        extension.bom.get() == 'grails-micronaut-bom'
    }

    def "bom = null clears the property so no BOM is applied"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        expect: 'the default is present'
        extension.bom.getOrNull() == 'grails-bom'

        when:
        extension.bom = null

        then:
        extension.bom.getOrNull() == null
    }

    def "bom = blank clears the property so no BOM is applied"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.bom = '   '

        then:
        extension.bom.getOrNull() == null
    }

    def "deprecated springDependencyManagement = false clears bom for backward compatibility"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        expect: 'bom starts at the default'
        extension.bom.getOrNull() == 'grails-bom'

        when: 'a project opts out using the legacy Grails 7 flag'
        extension.springDependencyManagement = false

        then: 'the BOM is no longer auto-applied'
        !extension.springDependencyManagement
        extension.bom.getOrNull() == null
    }

    def "deprecated springDependencyManagement = true leaves bom at its default"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.springDependencyManagement = true

        then:
        extension.springDependencyManagement
        extension.bom.getOrNull() == 'grails-bom'
    }

    def "an explicit bom selection is honored independently of the deprecated flag"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.bom = 'grails-hibernate5-bom'

        then:
        extension.bom.getOrNull() == 'grails-hibernate5-bom'
        extension.springDependencyManagement
    }

    def "compileStatic all, controllers, services and tagLibs default to false"() {
        given:
        Project project = ProjectBuilder.builder().build()

        when:
        GrailsExtension extension = new GrailsExtension(project)

        then:
        !extension.compileStatic.all.get()

        and: 'the artefact types say nothing of their own, so they follow all'
        !extension.compileStatic.controllers.present
        !extension.compileStatic.services.present
        !extension.compileStatic.tagLibs.present
    }

    def "the compileStatic all flag can be enabled as a shortcut for all artefact types"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.compileStatic {
            all = true
        }

        then:
        extension.compileStatic.all.get()
    }

    def "the nested compileStatic block enables controllers, services and tagLibs"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.compileStatic {
            controllers = true
            services = true
            tagLibs = true
        }

        then:
        extension.compileStatic.controllers.get()
        extension.compileStatic.services.get()
        extension.compileStatic.tagLibs.get()
    }

    def "the compileStatic flags can also be set directly on the lazy properties"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.compileStatic.controllers.set(true)

        then:
        extension.compileStatic.controllers.get()
        !extension.compileStatic.services.present
        !extension.compileStatic.tagLibs.present
    }

    def "compileStatic gsp defaults to false and is not turned on by the all shortcut"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        expect:
        !extension.compileStatic.gsp.get()

        when:
        extension.compileStatic {
            all = true
        }

        then: 'pages are a migration rather than a switch, so asking for everything leaves them alone'
        !extension.compileStatic.gsp.get()
    }

    def "compileStatic gsp can be enabled on its own"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.compileStatic {
            gsp = true
        }

        then:
        extension.compileStatic.gsp.get()
    }

    def "indy is unset by default, which leaves the Groovy compiler's own default in place"() {
        given:
        Project project = ProjectBuilder.builder().build()

        when:
        GrailsExtension extension = new GrailsExtension(project)

        then:
        !extension.indy.present
    }

    def "indy can be opted out"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.indy = false

        then:
        !extension.indy.get()
    }

    def "a fixture of the feature pack test that is only named is a web application with the defaults, and is named once"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)

        when:
        extension.forgePackTest {
            fixture('plain')
            fixture('mongo') {
                applicationType = 'rest-api'
                options = [data: 'mongodb', jdk: '21']
                features = ['spring-security']
            }
            fixture('plain')
        }

        then: 'each is the line Forge reads, by name'
        extension.forgePackTest.fixtureLines() == ['mongo rest-api data=mongodb jdk=21 features=spring-security', 'plain web']
    }

    def "the name of a fixture of the feature pack test has at most 60 characters"() {
        given:
        Project project = ProjectBuilder.builder().build()
        GrailsExtension extension = new GrailsExtension(project)
        String longest = 'a' + '-b' * 29 + 'c'
        String longer = longest + 'd'

        expect:
        longest.length() == 60

        when:
        extension.forgePackTest {
            fixture(longest)
        }

        then:
        extension.forgePackTest.fixtureLines() == ["${longest} web".toString()]

        when:
        extension.forgePackTest {
            fixture(longer)
        }
        extension.forgePackTest.fixtureLines()

        then:
        GradleException e = thrown()
        e.message == 'The name of a fixture of forgePackTest is lower case letters, digits and single hyphens, starts with a letter ' +
                "and has at most 60 characters: '${longer}' is not"
    }
}
