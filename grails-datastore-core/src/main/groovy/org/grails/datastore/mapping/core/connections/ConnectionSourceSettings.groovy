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

package org.grails.datastore.mapping.core.connections

import groovy.transform.AutoClone
import groovy.transform.CompileStatic
import groovy.transform.builder.Builder
import groovy.transform.builder.SimpleStrategy

import jakarta.persistence.FlushModeType

import org.apache.grails.datastore.core.querytail.QueryTailSettings
import org.grails.datastore.mapping.config.Settings
import org.grails.datastore.mapping.engine.types.CustomTypeMarshaller
import org.grails.datastore.mapping.multitenancy.MultiTenancySettings

/**
 * Default settings shared across all implementations
 *
 * @author Graeme Rocher
 * @since 6.0
 */
@Builder(builderStrategy = SimpleStrategy, prefix = '')
@AutoClone
@CompileStatic
class ConnectionSourceSettings implements Settings {

    /**
     * The class used to create
     */
    Class<ConnectionSources> connectionSourcesClass

    /**
     * The flush mode type, if any
     */
    FlushModeType flushMode = FlushModeType.AUTO

    /**
     * Whether to auto flush
     *
     * @deprecated Enabling this is generally the wrong thing to do as it will degrade performance. Hence deprecated
     */
    @Deprecated
    boolean autoFlush = false

    /**
     * Whether to autowire entities via Spring if used
     */
    boolean autowire = false

    /**
     * Whether to fail on a validation error
     */
    boolean failOnError = false

    /**
     * Whether to mark instances dirty on explicit save()
     */
    Boolean markDirty

    /**
     * Whether to cache auto-timestamp annotation metadata (defaults to true for production, false for development)
     */
    Boolean cacheAutoTimestampAnnotations

    /**
     * The identity type to use when a portable, precompiled domain declares
     * {@code Serializable id}. Accepted values are {@code long} and {@code native}.
     */
    String defaultIdType = 'long'

    /**
     * Package names that should fail on error
     */
    List<String> failOnErrorPackages = Collections.emptyList()

    /**
     * Custom settings
     */
    CustomSettings custom = new CustomSettings()

    /**
     * @return Any defaults
     */
    DefaultSettings defaults = new DefaultSettings()

    /**
     * The settings for Multi Tenancy
     */
    MultiTenancySettings multiTenancy = new MultiTenancySettings()

    /**
     * The query-tail capture settings, read from {@code grails.gorm.queryTail}: bound with the other
     * settings, so that every connection source of every store, including one added at runtime, takes
     * them from the settings it falls back to
     *
     * @since 9.0
     */
    QueryTailSettings queryTail = new QueryTailSettings()

    /**
     * The settings of the criteria, read from {@code grails.gorm.criteria}
     *
     * @since 10.0
     */
    CriteriaSettings criteria = new CriteriaSettings()

    /**
     * @return Any defaults
     */
    DefaultSettings getDefault() {
        return this.defaults
    }

    void setDefault(DefaultSettings defaults) {
        this.defaults = defaults
    }

    /**
     * Represents the default settings
     */
    @Builder(builderStrategy = SimpleStrategy, prefix = '')
    static class DefaultSettings {
        /**
         * The default mapping
         */
        Closure mapping

        /**
         * The default constraints
         */
        Closure constraints

        /**
         * Whether an unconstrained persistent property is nullable by default (Grails 8 default: true).
         * Set {@code grails.gorm.default.nullable = false} to restore the legacy required-by-default behaviour.
         */
        boolean nullable = true
    }

    /**
     * Any custom settings
     */
    @Builder(builderStrategy = SimpleStrategy, prefix = '')
    static class CustomSettings {
        /**
         * custom types
         */
        List<CustomTypeMarshaller> types = []
    }

    /**
     * The settings of how criteria answer. A setting left unset keeps the answer of the store, which differs
     * between stores where the documentation does not say, so that a store changes its answer only through a
     * setting that is opted into first, then opted out of, then removed.
     *
     * @since 10.0
     */
    @Builder(builderStrategy = SimpleStrategy, prefix = '')
    static class CriteriaSettings {

        /** The setting of {@link #notEqualMatchesNull}: {@code grails.gorm.criteria.notEqualMatchesNull}. */
        public static final String SETTING_NOT_EQUAL_MATCHES_NULL = Settings.PREFIX + '.criteria.notEqualMatchesNull'

        /**
         * Whether {@code ne} also matches the rows whose value is null. SQL, and Hibernate 5, leave them out, as the
         * comparison with a null is unknown; Hibernate 7 returns them. Left unset, each store keeps its own answer:
         * Hibernate 5 {@code false}, Hibernate 7 {@code true}.
         */
        Boolean notEqualMatchesNull
    }
}
