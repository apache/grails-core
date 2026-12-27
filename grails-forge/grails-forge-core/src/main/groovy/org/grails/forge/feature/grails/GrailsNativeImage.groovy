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
package org.grails.forge.feature.grails

import groovy.transform.CompileStatic
import org.springframework.core.Ordered
import org.springframework.stereotype.Component

import org.grails.forge.application.ApplicationType
import org.grails.forge.application.generator.GeneratorContext
import org.grails.forge.build.dependencies.Dependency
import org.grails.forge.build.gradle.GradlePlugin
import org.grails.forge.feature.Category
import org.grails.forge.feature.Feature
import org.grails.forge.feature.FeatureContext
import org.grails.forge.template.GspView
import org.grails.forge.util.VersionInfo

/**
 * Prepares an application to be built as a GraalVM native image: applies GraalVM's Gradle plugin, which also has
 * Spring Boot process the application ahead of time, and lists the first page for {@code traceNativeMetadata} to ask for.
 *
 * <p>Adds {@link GrailsCompileStatic}, because a call that is compiled statically does not have to be recorded to work in
 * an image. The {@code nativeMetadata} block is written by the {@code build.gradle} template.</p>
 *
 * @since 9.0
 */
@Component
@CompileStatic
class GrailsNativeImage implements Feature {

    public static final String NAME = 'grails-native-image'

    private final GrailsCompileStatic grailsCompileStatic

    GrailsNativeImage(GrailsCompileStatic grailsCompileStatic) {
        this.grailsCompileStatic = grailsCompileStatic
    }

    @Override
    String getName() {
        return NAME
    }

    @Override
    String getTitle() {
        return 'GraalVM Native Image'
    }

    @Override
    String getDescription() {
        return 'Builds the application as a native executable with GraalVM, and compiles it statically by adding the ' +
                'grails-compile-static feature. Requires MongoDB as the Grails Data implementation, and GraalVM 25.2 or later to build the executable.'
    }

    @Override
    String getCategory() {
        return Category.PACKAGING
    }

    /** Only an application is built as an image; a plugin becomes part of the image of the application using it. */
    @Override
    boolean supports(ApplicationType applicationType) {
        return applicationType == ApplicationType.WEB || applicationType == ApplicationType.REST_API
    }

    @Override
    List<String> getDependentFeatures() {
        return List.of(GrailsCompileStatic.NAME)
    }

    @Override
    void processSelectedFeatures(FeatureContext featureContext) {
        if (!featureContext.isPresent(GrailsCompileStatic)) {
            featureContext.addFeature(grailsCompileStatic)
        }
    }

    @Override
    void apply(GeneratorContext generatorContext) {
        // Applied after every other plugin: it resolves configurations the Grails and asset pipeline plugins still have to
        // set up, so the build does not configure when it comes first, as it would from the plugins block
        generatorContext.addBuildscriptDependency(Dependency.builder()
                .lookupArtifactId('native-gradle-plugin')
                .buildSrc())
        generatorContext.addBuildPlugin(GradlePlugin.builder()
                .id('org.graalvm.buildtools.native')
                .useApplyPlugin(true)
                .order(Ordered.LOWEST_PRECEDENCE)
                .build())
        generatorContext.addHelpTemplate(GspView.of('/forge/feature/grails/template/nativeImageHelp.gsp',
                [project: generatorContext.getProject()]))
    }

    @Override
    String getDocumentation() {
        return 'https://grails.apache.org/docs/' + VersionInfo.getDocumentationVersion() + '/guide/deployment.html#deploymentAot'
    }

    @Override
    String getThirdPartyDocumentation() {
        return 'https://graalvm.github.io/native-build-tools/latest/gradle-plugin.html'
    }
}
