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
package grails.init

import java.util.jar.JarFile

import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper
import spock.lang.Specification

/**
 * What the wrapper is published as: one jar that runs on its own, with the libraries it bundles listed in its SBOM.
 */
class GrailsWrapperArtifactSpec extends Specification {

    void "the SBOM of the wrapper jar lists grails-version, which the jar bundles, as a dependency of the wrapper"() {
        when:
        Map sbom = new JarFile(System.getProperty('grailsWrapperJar')).withCloseable { JarFile jar ->
            jar.getInputStream(jar.getEntry('META-INF/sbom.json')).withCloseable { InputStream input ->
                new JsonSlurper().parse(input) as Map
            }
        }
        String wrapper = sbom.metadata.component['bom-ref']
        Map version = (sbom.components as List<Map>).find { Map component ->
            component.group == 'org.apache.grails' && component.name == 'grails-version'
        }

        then: 'the component of the bundled library'
        version != null
        version.version == sbom.metadata.component.version

        and: 'the edge from the wrapper to it'
        (sbom.dependencies as List<Map>).find { Map dependency -> dependency.ref == wrapper }.dependsOn.contains(version['bom-ref'])
    }

    void "the bundled classes are in the wrapper jar, relocated"() {
        when:
        List<String> entries = new JarFile(System.getProperty('grailsWrapperJar')).withCloseable { JarFile jar ->
            jar.entries().toList()*.name
        }

        then:
        entries.contains('org/apache/grails/wrapper/internal/version/GrailsVersion.class')
        !entries.any { String entry -> entry.startsWith('org/apache/grails/version/') }
    }

    void "the published wrapper has no runtime dependencies"() {
        when:
        def pom = new XmlSlurper().parse(new File(System.getProperty('grailsWrapperPom')))
        Map module = new JsonSlurper().parse(new File(System.getProperty('grailsWrapperModule'))) as Map
        List<Map> variants = module.variants as List<Map>

        then: 'the POM declares no dependency'
        pom.dependencies.dependency.size() == 0

        and: 'no variant of the Gradle module metadata declares one'
        variants*.name.containsAll(['apiElements', 'runtimeElements'])
        variants.every { Map variant -> !variant.dependencies && !variant.dependencyConstraints }

        and: 'the jar is published once, as the jar of the API and runtime variants'
        variants.findAll { Map variant -> variant.name in ['apiElements', 'runtimeElements'] }
                .every { Map variant -> (variant.files as List<Map>)*.name == ["grails-wrapper-${module.component.version}.jar"] }
    }
}
