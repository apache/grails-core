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
package org.grails.forge.options

import groovy.transform.CompileStatic
import jakarta.annotation.Nonnull
import jakarta.annotation.Nullable

@CompileStatic
enum DevelopmentReloading {

    DEVTOOLS('Spring Boot DevTools', 'spring-boot-devtools'),
    JREBEL('JRebel', 'jrebel'),
    NONE('None', null)

    public static final DevelopmentReloading DEFAULT_OPTION = DEVTOOLS
    private final String label

    private final String featureName

    DevelopmentReloading(String label, String featureName) {
        this.label = label
        this.featureName = featureName
    }

    /**
     * @return the name of the feature that reloads this way, or {@code null} for no reloading
     * @since 10.0
     */
    @Nullable
    String getFeatureName() {
        return featureName
    }

    /**
     * @param featureName the name of a feature
     * @return the way of reloading that feature is, or {@code null} when it is no feature that reloads
     * @since 10.0
     */
    @Nullable
    static DevelopmentReloading ofFeature(String featureName) {
        return values().find { DevelopmentReloading each -> each.featureName != null && each.featureName == featureName }
    }

    @Override
    String toString() {
        return this.name().toLowerCase(Locale.ROOT)
    }

    @Nonnull
    String getName() {
        return name().toLowerCase(Locale.ENGLISH)
    }

    @Nonnull
    String getLabel() {
        return label
    }

    DevelopmentReloading toDevelopmentReloading() {
        return switch (this) {
            case DEVTOOLS -> DevelopmentReloading.DEVTOOLS
            case JREBEL -> DevelopmentReloading.JREBEL
            default -> DevelopmentReloading.NONE
        }
    }
}
