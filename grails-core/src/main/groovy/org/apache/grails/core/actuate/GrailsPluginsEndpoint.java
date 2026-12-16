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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;

import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.plugins.metadata.PluginDefinition;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.grails.plugins.DefaultGrailsPlugin;

/**
 * Spring Boot Actuator {@link Endpoint} exposing Grails plugin diagnostics at {@code /actuator/grailsplugins}:
 * active plugins in topological order, capabilities, auto-configurations, artefact counts, and excluded plugins
 * with their reasons.
 *
 * @since 10.0
 */
@Endpoint(id = "grailsplugins")
public class GrailsPluginsEndpoint {

    private final GrailsPluginManager pluginManager;
    private final @Nullable PluginDiscovery pluginDiscovery;

    public GrailsPluginsEndpoint(GrailsPluginManager pluginManager, @Nullable PluginDiscovery pluginDiscovery) {
        this.pluginManager = pluginManager;
        this.pluginDiscovery = pluginDiscovery;
    }

    @ReadOperation
    public PluginsReport plugins() {
        List<ActivePluginDescriptor> active = new ArrayList<>();
        Map<String, List<String>> capabilities = new LinkedHashMap<>();
        int index = 1;
        for (GrailsPlugin plugin : pluginManager.getAllPlugins()) {
            PluginDefinition definition = plugin instanceof DefaultGrailsPlugin defaultPlugin ?
                    defaultPlugin.getDefinition() : null;
            List<String> provides = definition != null ? definition.getProvides() : List.of();
            List<String> requires = definition != null ? definition.getRequires() : List.of();
            Map<String, String> dependsOn = definition != null ? definition.getDependsOn() : Map.of();
            List<String> autoConfigs = definition != null ? definition.getAllAutoConfigurations() : List.of();
            for (String capability : provides) {
                capabilities.computeIfAbsent(capability, ignored -> new ArrayList<>()).add(plugin.getName());
            }
            active.add(new ActivePluginDescriptor(
                    index++,
                    plugin.getName(),
                    plugin.getVersion(),
                    plugin.getPluginClass().getName(),
                    provides,
                    requires,
                    dependsOn,
                    autoConfigs,
                    plugin.getProvidedArtefacts().length));
        }

        List<ExcludedPluginDescriptor> excluded = new ArrayList<>();
        if (pluginDiscovery != null) {
            for (PluginDiscovery.ExcludedPlugin ex : pluginDiscovery.getExcludedPlugins()) {
                excluded.add(new ExcludedPluginDescriptor(
                        ex.name(), ex.version(), ex.pluginClass(), ex.category(), ex.reason()));
            }
        }

        Map<String, List<String>> immutableCaps = new LinkedHashMap<>();
        capabilities.forEach((k, v) -> immutableCaps.put(k, List.copyOf(v)));

        return new PluginsReport(
                List.copyOf(active),
                List.copyOf(excluded),
                Collections.unmodifiableMap(immutableCaps));
    }

    public record PluginsReport(
            List<ActivePluginDescriptor> active,
            List<ExcludedPluginDescriptor> excluded,
            Map<String, List<String>> capabilities) {
    }

    public record ActivePluginDescriptor(
            int order,
            String name,
            @Nullable String version,
            String pluginClass,
            List<String> provides,
            List<String> requires,
            Map<String, String> dependsOn,
            List<String> autoConfigurations,
            int artefactCount) {
    }

    public record ExcludedPluginDescriptor(
            String name,
            @Nullable String version,
            String pluginClass,
            String category,
            String reason) {
    }
}
