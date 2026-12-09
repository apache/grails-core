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
package org.apache.grails.core.actuate;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import grails.plugins.GrailsPluginManager;
import org.apache.grails.core.plugins.PluginDiscovery;

/**
 * Spring Boot auto-configuration that exposes {@link GrailsPluginsEndpoint} at
 * {@code /actuator/grailsplugins} when Spring Boot Actuator and {@link GrailsPluginManager} are present.
 *
 * @since 10.0
 */
@AutoConfiguration
@ConditionalOnClass({Endpoint.class, ConditionalOnAvailableEndpoint.class})
@ConditionalOnBean(GrailsPluginManager.class)
@ConditionalOnAvailableEndpoint(endpoint = GrailsPluginsEndpoint.class)
public class GrailsPluginsEndpointAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public GrailsPluginsEndpoint grailsPluginsEndpoint(
            GrailsPluginManager pluginManager,
            ObjectProvider<PluginDiscovery> pluginDiscovery) {
        return new GrailsPluginsEndpoint(pluginManager, pluginDiscovery.getIfAvailable());
    }
}
