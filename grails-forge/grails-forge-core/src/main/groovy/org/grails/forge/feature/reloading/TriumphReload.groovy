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

import groovy.transform.CompileStatic
import org.springframework.stereotype.Component

import org.grails.forge.application.ApplicationType
import org.grails.forge.application.generator.GeneratorContext
import org.grails.forge.build.dependencies.CoordinateResolver
import org.grails.forge.build.dependencies.LookupFailedException
import org.grails.forge.build.gradle.GradlePlugin
import org.grails.forge.feature.Feature
import org.grails.forge.feature.FeatureContext
import org.grails.forge.feature.build.gradle.GradleSettingsFile
import org.grails.forge.feature.build.gradle.GradleSettingsFileFeature
import org.grails.forge.options.DevelopmentReloading
import org.grails.forge.options.Options
import org.grails.forge.template.GspView

@Component
@CompileStatic
class TriumphReload implements ReloadingFeature {

    public static final String FEATURE_NAME = 'triumph-reload'
    public static final String PLUGIN_ID = 'com.triumphinteractive.reload'
    public static final String PLUGIN_ARTIFACT_ID = 'com.triumphinteractive.reload.gradle.plugin'
    public static final String FOOJAY_PLUGIN_ARTIFACT_ID = 'org.gradle.toolchains.foojay-resolver-convention.gradle.plugin'

    private final GradleSettingsFile gradleSettingsFile
    private final CoordinateResolver coordinateResolver

    TriumphReload(GradleSettingsFile gradleSettingsFile, CoordinateResolver coordinateResolver) {
        this.gradleSettingsFile = gradleSettingsFile
        this.coordinateResolver = coordinateResolver
    }

    @Override
    String getName() {
        return FEATURE_NAME
    }

    @Override
    String getTitle() {
        return 'Triumph Reload'
    }

    @Override
    String getDescription() {
        return 'Adds support for fast development-time code reloading with Triumph Reload on JetBrains Runtime'
    }

    @Override
    DevelopmentReloading getReloading() {
        return DevelopmentReloading.TRIUMPH_RELOAD
    }

    @Override
    List<String> getDependentFeatures() {
        return [gradleSettingsFile.getName()]
    }

    @Override
    void processSelectedFeatures(FeatureContext featureContext) {
        if (!featureContext.isPresent(GradleSettingsFileFeature) && gradleSettingsFile != null) {
            featureContext.addFeature(gradleSettingsFile)
        }
    }

    @Override
    void apply(GeneratorContext generatorContext) {
        String foojayVersion = coordinateResolver.resolve(FOOJAY_PLUGIN_ARTIFACT_ID)
                .orElseThrow(() -> new LookupFailedException(FOOJAY_PLUGIN_ARTIFACT_ID))
                .getVersion()
        generatorContext.addBuildPlugin(GradlePlugin.builder()
                .id(PLUGIN_ID)
                .lookupArtifactId(PLUGIN_ARTIFACT_ID)
                .settingsExtension(GspView.of('/forge/feature/reloading/templates/triumphReloadSettings.gsp', [foojayVersion: foojayVersion]))
                .build())
        generatorContext.addHelpLink('Triumph Reload', 'https://www.triumphreload.com/')
    }

    @Override
    String getDocumentation() {
        return 'https://www.triumphreload.com/docs/getting-started.html'
    }

    @Override
    boolean shouldApply(ApplicationType applicationType, Options options, Set<Feature> selectedFeatures) {
        return options.getDevelopmentReloading() == DevelopmentReloading.TRIUMPH_RELOAD
    }
}
