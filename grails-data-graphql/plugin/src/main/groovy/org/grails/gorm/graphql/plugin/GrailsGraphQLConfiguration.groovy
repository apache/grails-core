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

package org.grails.gorm.graphql.plugin

import groovy.transform.CompileStatic
import org.grails.plugins.databinding.DataBindingConfigurationProperties
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.ConfigurationProperties

import jakarta.annotation.PostConstruct

@CompileStatic
@ConfigurationProperties(prefix = 'grails.gorm.graphql')
class GrailsGraphQLConfiguration {

    @Autowired
    private DataBindingConfigurationProperties dataBindingConfigurationProperties

    Boolean enabled = true

    List<String> dateFormats

    Boolean dateFormatLenient

    Map<String, Class> listArguments

    Boolean browser

    /**
     * @since 10.0
     */
    DocumentCache documentCache = new DocumentCache()

    @PostConstruct
    void init() {
        if (dateFormats == null) {
            dateFormats = dataBindingConfigurationProperties.dateFormats
        }
        if (dateFormatLenient == null) {
            dateFormatLenient = dataBindingConfigurationProperties.dateParsingLenient
        }
        if (browser == null) {
            browser = false
        }
    }

    /**
     * How the documents of GraphQL requests are kept, so that one sent again is not parsed and validated again
     *
     * @since 10.0
     */
    static class DocumentCache {

        /**
         * Whether to cache documents. When unset, they are cached unless the schema has custom field visibility or the
         * application has an instrumentation of its own, and except for those with a literal coerced by a scalar of the
         * application or a configurable date/time scalar.
         */
        Boolean enabled

        /**
         * The number of documents to keep; none is kept with zero or less
         */
        int maxSize = DefaultGraphQLPreparsedDocumentProvider.DEFAULT_MAX_SIZE
    }
}
