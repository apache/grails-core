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
package org.grails.forge.feature.reloading

import spock.lang.Unroll

import org.grails.forge.ApplicationContextSpec
import org.grails.forge.application.ApplicationType
import org.grails.forge.build.dependencies.CoordinateResolver
import org.grails.forge.fixture.CommandOutputFixture
import org.grails.forge.options.DevelopmentReloading
import org.grails.forge.options.Options

class TriumphReloadSpec extends ApplicationContextSpec implements CommandOutputFixture {

    void 'test triumph-reload feature configures build.gradle and settings.gradle'() {
        given:
        CoordinateResolver coordinateResolver = beanContext.getBean(CoordinateResolver)
        String triumphVersion = coordinateResolver.resolve(TriumphReload.PLUGIN_ARTIFACT_ID).get().version
        String foojayVersion = coordinateResolver.resolve(TriumphReload.FOOJAY_PLUGIN_ARTIFACT_ID).get().version

        when:
        Map<String, String> output = generate(ApplicationType.WEB, new Options(DevelopmentReloading.TRIUMPH_RELOAD), [])
        String buildGradle = output['build.gradle']
        String settingsGradle = output['settings.gradle']

        then:
        triumphVersion
        foojayVersion
        buildGradle.contains("id \"com.triumphinteractive.reload\" version \"${triumphVersion}\"")
        !buildGradle.contains('spring-boot-devtools')
        !buildGradle.contains('org.zeroturnaround.gradle.jrebel')
        !output.containsKey('grails-app/conf/application-development.yml')

        settingsGradle != null
        settingsGradle.contains('pluginManagement {')
        settingsGradle.contains('mavenCentral()')
        settingsGradle.contains('gradlePluginPortal()')
        settingsGradle.contains("id \"org.gradle.toolchains.foojay-resolver-convention\" version \"${foojayVersion}\"")
        settingsGradle.contains('rootProject.name = "foo"')
        settingsGradle.indexOf('pluginManagement {') < settingsGradle.indexOf('plugins {')
        settingsGradle.indexOf('plugins {') < settingsGradle.indexOf('rootProject.name = "foo"')
    }

    @Unroll
    void 'test triumph-reload plugin and settings are present for #applicationType application type'(ApplicationType applicationType) {
        given:
        CoordinateResolver coordinateResolver = beanContext.getBean(CoordinateResolver)
        String triumphVersion = coordinateResolver.resolve(TriumphReload.PLUGIN_ARTIFACT_ID).get().version
        String foojayVersion = coordinateResolver.resolve(TriumphReload.FOOJAY_PLUGIN_ARTIFACT_ID).get().version

        when:
        Map<String, String> output = generate(applicationType, new Options(DevelopmentReloading.TRIUMPH_RELOAD), [])

        then:
        output['build.gradle'].contains("id \"com.triumphinteractive.reload\" version \"${triumphVersion}\"")
        output['settings.gradle'].contains("id \"org.gradle.toolchains.foojay-resolver-convention\" version \"${foojayVersion}\"")

        where:
        applicationType << ApplicationType.values()
    }

    void 'test triumph-reload works when gradle-settings-file is also explicitly selected'() {
        when:
        Map<String, String> output = generate(
                ApplicationType.WEB,
                new Options(DevelopmentReloading.TRIUMPH_RELOAD),
                ['gradle-settings-file']
        )
        String settingsGradle = output['settings.gradle']

        then:
        settingsGradle.count('org.gradle.toolchains.foojay-resolver-convention') == 1
        settingsGradle.count('rootProject.name = "foo"') == 1
    }

    void 'test triumph-reload feature metadata and enum ordering'() {
        given:
        TriumphReload feature = beanContext.getBean(TriumphReload)

        expect:
        feature.name == 'triumph-reload'
        feature.title == 'Triumph Reload'
        feature.reloading == DevelopmentReloading.TRIUMPH_RELOAD
        feature.documentation == 'https://www.triumphreload.com/docs/getting-started.html'
        feature.dependentFeatures == ['gradle-settings-file']
        !feature.visible

        DevelopmentReloading.values() as List == [
                DevelopmentReloading.DEVTOOLS,
                DevelopmentReloading.JREBEL,
                DevelopmentReloading.TRIUMPH_RELOAD,
                DevelopmentReloading.NONE
        ]
        DevelopmentReloading.TRIUMPH_RELOAD.label == 'Triumph Reload'
        DevelopmentReloading.TRIUMPH_RELOAD.name == 'triumph_reload'
        DevelopmentReloading.TRIUMPH_RELOAD.toDevelopmentReloading() == DevelopmentReloading.TRIUMPH_RELOAD
    }
}
