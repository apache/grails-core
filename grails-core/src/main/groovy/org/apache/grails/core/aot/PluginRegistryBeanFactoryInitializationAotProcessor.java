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
package org.apache.grails.core.aot;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.TypeReference;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.plugins.metadata.PluginDefinition;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.grails.plugins.DefaultGrailsPlugin;

/**
 * Ahead-of-time processor that emits a single static plugin registry manifest at
 * {@value AotPluginRegistry#AOT_PLUGIN_REGISTRY_PATH} containing every active plugin's
 * {@link PluginDefinition} in exact topological order along with excluded auto-configurations and
 * exclusion diagnostics.
 *
 * <p>When running on AOT-generated artifacts (such as GraalVM native images), Grails loads plugins
 * directly from this manifest without classpath resource scanning, ASM bytecode condition parsing, or
 * topological graph sorting at startup.</p>
 *
 * @since 10.0
 */
public class PluginRegistryBeanFactoryInitializationAotProcessor implements BeanFactoryInitializationAotProcessor {

    @Override
    @Nullable
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beanFactory) {
        if (!(beanFactory.getSingleton(GrailsPluginManager.BEAN_NAME) instanceof GrailsPluginManager pluginManager)) {
            return null;
        }
        List<PluginDefinition> definitions = new ArrayList<>();
        for (GrailsPlugin plugin : pluginManager.getAllPlugins()) {
            if (plugin instanceof DefaultGrailsPlugin defaultPlugin && defaultPlugin.getDefinition() != null) {
                definitions.add(defaultPlugin.getDefinition());
            }
        }
        if (definitions.isEmpty()) {
            return null;
        }

        Set<String> excludedAutoConfigs = new LinkedHashSet<>();
        List<PluginDiscovery.ExcludedPlugin> excludedPlugins = new ArrayList<>();
        if (beanFactory.getSingleton(PluginDiscovery.BEAN_NAME) instanceof PluginDiscovery discovery) {
            excludedAutoConfigs.addAll(discovery.getExcludedAutoConfigurations());
            excludedPlugins.addAll(discovery.getExcludedPlugins());
        }

        String buildEnvironment = grails.util.Environment.getCurrent().getName();
        String manifestJson = AotPluginRegistry.serialize(
                buildEnvironment, definitions, excludedAutoConfigs, excludedPlugins);
        return (generationContext, beanFactoryInitializationCode) -> {
            generationContext.getGeneratedFiles().addResourceFile(
                    AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH, manifestJson);
            generationContext.getRuntimeHints().resources()
                    .registerPattern(AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH);
            for (PluginDefinition definition : definitions) {
                generationContext.getRuntimeHints().reflection().registerType(
                        TypeReference.of(definition.getPluginClass()),
                        MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
            }
        };
    }
}
