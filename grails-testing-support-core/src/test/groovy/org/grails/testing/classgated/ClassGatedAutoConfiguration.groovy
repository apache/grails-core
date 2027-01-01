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
package org.grails.testing.classgated

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

import grails.plugins.ConditionalOnGrailsPlugin

/**
 * An auto-configuration conditional on the {@code includedBeans} plugin on its class, as the auto-configurations of
 * the GORM plugins are, and read before {@link AnOrderedFallbackAutoConfiguration}, whose bean of the same name gives
 * way to its own, though the imports list the fallback first.
 */
@AutoConfiguration(beforeName = 'org.grails.testing.classgated.AnOrderedFallbackAutoConfiguration')
@ConditionalOnGrailsPlugin('includedBeans')
class ClassGatedAutoConfiguration {

    @Bean('classGatedGreeting')
    @ConditionalOnMissingBean(name = 'classGatedGreeting')
    ClassGatedGreeting classGatedGreeting() {
        new ClassGatedGreeting(text: 'gated')
    }
}
