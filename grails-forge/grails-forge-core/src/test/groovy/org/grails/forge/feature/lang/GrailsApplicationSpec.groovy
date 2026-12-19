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

package org.grails.forge.feature.lang

import org.grails.forge.ApplicationContextSpec
import org.grails.forge.application.ApplicationType
import org.grails.forge.feature.Category
import org.grails.forge.feature.FeatureRegistry
import org.grails.forge.fixture.CommandOutputFixture
import org.grails.forge.options.DevelopmentReloading
import org.grails.forge.options.JdkVersion
import org.grails.forge.options.Language
import org.grails.forge.options.Options
import org.grails.forge.options.TestFramework
import spock.lang.Unroll

class GrailsApplicationSpec extends ApplicationContextSpec implements CommandOutputFixture {

    @Unroll
    void 'Application file is generated for a #applicationType application for language: groovy'() {
        when:
        def output = generate(applicationType,
                new Options(DevelopmentReloading.DEVTOOLS),
                [])

        then:
        output.containsKey("grails-app/init/example/grails/Application.${Language.GROOVY.extension}".toString())
        def applicationGroovyFile = output.get("grails-app/init/example/grails/Application.${Language.GROOVY.extension}".toString())
        applicationGroovyFile.contains("@CompileStatic")
        !applicationGroovyFile.contains("@PluginSource")
        !applicationGroovyFile.contains('ComponentScan')

        where:
        applicationType << [ApplicationType.WEB, ApplicationType.REST_API]
    }

    void 'Application file is generated with annotation @PluginSource for #applicationType application type'() {
        when:
        def output = generate(applicationType,
                new Options(DevelopmentReloading.DEVTOOLS),
                [])

        then:
        output.containsKey("grails-app/init/example/grails/Application.${Language.GROOVY.extension}".toString())
        def applicationGroovyFile = output.get("grails-app/init/example/grails/Application.${Language.GROOVY.extension}".toString())
        applicationGroovyFile.contains("@PluginSource")
        !applicationGroovyFile.contains('ComponentScan')

        where:
        applicationType << [ApplicationType.PLUGIN, ApplicationType.WEB_PLUGIN]
    }

    void 'component-scan is available for #applicationType and adds the Spring annotation when selected'() {
        given:
        def feature = beanContext.getBean(FeatureRegistry).availableFor(applicationType).find { it.name == 'component-scan' }

        when:
        def output = generate(applicationType, ['component-scan'])
        String source = output['grails-app/init/example/grails/Application.groovy']

        then:
        feature.title == 'Spring Component Scanning'
        feature.category == Category.SPRING
        feature.description.contains('@ComponentScan')
        source.readLines().count('import org.springframework.context.annotation.ComponentScan') == 1
        source.readLines().count('@ComponentScan') == 1
        source.contains('@CompileStatic')
        source.contains('@PluginSource') == (applicationType in [ApplicationType.PLUGIN, ApplicationType.WEB_PLUGIN])

        where:
        applicationType << ApplicationType.values()
    }

    void 'component-scan preserves the Spring Security configuration'() {
        when:
        def output = generate(['component-scan', 'spring-boot-starter-security'])
        String source = output['grails-app/init/example/grails/Application.groovy']

        then:
        source.contains('@ComponentScan')
        source.contains('@EnableWebSecurity')
        source.contains("bean('filterChain', SecurityFilterChain)")
    }

    void "REST-API application should have ApplicationController"() {
        when:
        def output = generate(ApplicationType.REST_API)

        then:
        output.containsKey("grails-app/controllers/example/grails/ApplicationController.groovy")
    }

    void "PluginDescriptor is generated for #applicationType application type"() {
        when:
        def output = generate(applicationType)

        then:
        output.containsKey('src/main/groovy/example/grails/FooGrailsPlugin.groovy')
        def pluginGroovy = output.get("src/main/groovy/example/grails/FooGrailsPlugin.groovy")

        where:
        applicationType << [ApplicationType.PLUGIN, ApplicationType.WEB_PLUGIN]
    }

    void "PluginDescriptor is NOT generated for #applicationType application type"() {
        when:
        def output = generate(applicationType)

        then:
        !output.containsKey('src/main/groovy/example/grails/FooGrailsPlugin.groovy')

        where:
        applicationType << [ApplicationType.WEB, ApplicationType.REST_API]
    }
  
    void "ApplicationController is not present for #applicationType application type"() {
        when:
        def output = generate(applicationType)

        then:
        !output.containsKey("grails-app/controllers/example/grails/ApplicationController.groovy")

        where:
        applicationType << [ApplicationType.WEB, ApplicationType.PLUGIN, ApplicationType.WEB_PLUGIN]
    }

    void "test build plugins"() {
        given:
        final def output = generate(ApplicationType.WEB, new Options(DevelopmentReloading.DEVTOOLS))
        def buildGradle = output['build.gradle']

        expect:
        buildGradle.contains("war")
    }

    @Unroll
    void "test BootStrap.groovy is present for application type #applicationType"() {

        when:
        def output = generate(applicationType)

        then:
        output.containsKey("grails-app/init/example/grails/BootStrap.groovy")

        where:
        applicationType << ApplicationType.values().toList()

    }
}
