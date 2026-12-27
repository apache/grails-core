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
import org.springframework.stereotype.Component

import org.grails.forge.application.ApplicationType
import org.grails.forge.feature.Feature
import org.grails.forge.feature.database.GrailsDataHibernate5
import org.grails.forge.feature.database.GrailsDataHibernate7
import org.grails.forge.feature.database.GrailsDataMongoDB
import org.grails.forge.feature.spring.SpringBootEmbeddedServlet
import org.grails.forge.feature.validation.FeatureValidator
import org.grails.forge.options.Options

/**
 * Refuses a native image for an application whose data access does not start in one: Hibernate generates classes as it
 * starts, which an image cannot do. Also refuses one without a server of its own, which cannot be traced.
 *
 * @since 9.0
 */
@Component
@CompileStatic
class GrailsNativeImageValidator implements FeatureValidator {

    @Override
    void validatePreProcessing(Options options, ApplicationType applicationType, Set<Feature> features) {
    }

    @Override
    void validatePostProcessing(Options options, ApplicationType applicationType, Set<Feature> features) {
        if (!features.any { it instanceof GrailsNativeImage }) {
            return
        }
        // gorm-mongodb given as a feature leaves the default implementation of the options in the application as well
        boolean hibernate = features.any { it instanceof GrailsDataHibernate5 || it instanceof GrailsDataHibernate7 }
        if (hibernate || !features.any { it instanceof GrailsDataMongoDB }) {
            throw new IllegalArgumentException("The ${GrailsNativeImage.NAME} feature requires MongoDB as the " +
                    'Grails Data implementation (--data=mongodb), because Hibernate does not start in a native image yet.')
        }
        if (!features.any { it instanceof SpringBootEmbeddedServlet }) {
            throw new IllegalArgumentException("The ${GrailsNativeImage.NAME} feature requires an embedded server " +
                    '(--servlet=tomcat, jetty or undertow), because traceNativeMetadata makes requests to the application.')
        }
    }
}
