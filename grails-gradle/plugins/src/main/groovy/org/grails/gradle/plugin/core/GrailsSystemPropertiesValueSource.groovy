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

import groovy.transform.CompileStatic

import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters

/**
 * The {@code grails.} system properties of the build, with their values as text.
 *
 * <p>Obtained while a forked task is configured, it makes the configuration cache depend on these properties, so an
 * entry is not reused when one of them is added, changed or removed. Unlike
 * {@code ProviderFactory.systemPropertiesPrefixedBy}, it keeps a property whose value is not text, such as a number
 * that the build puts into {@code System.properties}. Left out of the entry, such a property was found added when
 * the next build checked the entry, so every build calculated the configuration again.</p>
 *
 * @since 8.0.1
 */
@CompileStatic
abstract class GrailsSystemPropertiesValueSource implements ValueSource<Map<String, String>, ValueSourceParameters.None> {

    @Override
    Map<String, String> obtain() {
        Map<String, String> properties = [:]
        System.properties.each { key, value ->
            if (key.toString().startsWith('grails.')) {
                properties[key.toString()] = value.toString()
            }
        }
        properties
    }
}
