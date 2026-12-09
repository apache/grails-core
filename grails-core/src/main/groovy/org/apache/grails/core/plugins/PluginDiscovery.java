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
package org.apache.grails.core.plugins;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.springframework.core.env.Environment;

import org.apache.grails.core.plugins.filters.PluginFilter;

/**
 * Defines a strategy for discovering the Grails plugins that should participate in application bootstrap.
 *
 * <p>A {@code PluginDiscovery} implementation is initialized early in the application lifecycle, typically from
 * {@link grails.boot.config.GrailsEnvironmentPostProcessor}, and later reused by the plugin manager and other
 * bootstrap components. Implementations are expected to discover candidate plugins, apply filtering, resolve
 * ordering, and expose the resulting plugin metadata through the methods in this interface.</p>
 *
 * @since 7.1
 */
public interface PluginDiscovery {

    /**
     * The bean name used when the bootstrap {@code PluginDiscovery} is promoted into the application context.
     */
    String BEAN_NAME = "grailsPluginDiscovery";

    /**
     * Initializes plugin discovery for the supplied environment.
     *
     * <p>This method is typically invoked during
     * {@link grails.boot.config.GrailsEnvironmentPostProcessor} so filtering and ordering are available before
     * the main application context finishes bootstrapping.</p>
     *
     * @param environment the environment used to determine plugin filtering and ordering
     * @throws grails.plugins.exceptions.PluginException if a plugin cannot be loaded, including when a
     *         {@code dependsOn} of a plugin is not met, or when the plugins' order is circular
     */
    void init(Environment environment);

    /**
     * Finds a discovered plugin by name.
     *
     * @param pluginName a plugin name to search for; implementations may normalize the name before lookup
     * @return the plugin information if found, otherwise {@code null}
     */
    PluginInfo findPlugin(String pluginName);

    /**
     * Finds a discovered plugin by name and required version.
     *
     * @param pluginName a plugin name to search for; implementations may normalize the name before lookup
     * @param version the required version of the plugin
     * @return the matching plugin if it satisfies the required version, otherwise {@code null}
     */
    PluginInfo findPlugin(String pluginName, Object version);

    /**
     * Returns the discovered plugins in their one order: a plugin comes after the plugins it depends on and those
     * its {@code after} names, and before those its {@code before} names; plugins left unordered by these come in
     * the order of their names. Configuration, bean registrars, hooks, artefacts, views and messages all follow
     * this order, and where two plugins provide the same thing, the later one wins.
     *
     * @return the plugins in order
     */
    List<PluginInfo> getPluginsInTopologicalOrder();

    /**
     * Determines whether a plugin with the given name has been discovered.
     *
     * @param name the name of the plugin; implementations may normalize the name before lookup
     * @return {@code true} if a plugin with the given name exists, otherwise {@code false}
     */
    boolean hasPlugin(String name);

    /**
     * Determines whether at least one active plugin provides the given capability.
     *
     * @param capability the logical capability identifier
     * @return {@code true} if an active plugin provides the capability
     * @since 10.0
     */
    default boolean hasCapability(String capability) {
        return !findPluginsProviding(capability).isEmpty();
    }

    /**
     * Returns all active plugins providing the given capability, in topological plugin order.
     *
     * @param capability the logical capability identifier
     * @return plugins providing the capability
     * @since 10.0
     */
    default List<PluginInfo> findPluginsProviding(String capability) {
        return List.of();
    }

    /**
     * Finds plugins that observe the supplied plugin.
     *
     * @param plugin the plugin to get the observers for
     * @return the plugins observing the given plugin, or an empty collection if there are none
     */
    Collection<PluginInfo> findPluginObservers(PluginInfo plugin);

    /**
     * Enables or disables discovery of plugins from classpath descriptors.
     *
     * @param loadClasspathPlugins true if plugins should be loaded from the classpath,
     *                             otherwise no classpath plugins will be searched
     */
    void setLoadPluginsFromClasspath(boolean loadClasspathPlugins);

    /**
     * Controls whether at least one classpath plugin is required.
     *
     * @param requireClasspathPlugin if true, classpath plugins will be required to be present
     */
    void setClasspathPluginsRequired(boolean requireClasspathPlugin);

    /**
     * Overrides the plugin filter used during discovery.
     *
     * @param filter an override to filter plugins that are found during the discovery process
     */
    void setPluginFilter(PluginFilter filter);

    /**
     * Registers plugin classes directly, in addition to the plugins found on the class path. Each is a concrete
     * {@code grails.plugins.Plugin} subclass annotated with {@code @GrailsPluginDescriptor}, which supplies its
     * definition.
     *
     * @param pluginClasses the plugin classes
     */
    void setPluginClasses(Class<?>[] pluginClasses);

    /**
     * Returns the generated {@code beans} sibling auto-configuration class names of plugins that were
     * discovered but excluded by {@code @Conditional} annotations, so Spring Boot does not import them.
     *
     * @return excluded plugin auto-configuration class names
     * @since 10.0
     */
    default Set<String> getExcludedAutoConfigurations() {
        return Set.of();
    }

    /**
     * Returns structured records describing every discovered plugin that was not activated
     * (excluded by {@code @Conditional*}, {@code grails.plugin.excludes}/{@code includes},
     * environment rules, or {@code evict}).
     *
     * @return excluded plugin records
     * @since 10.0
     */
    default List<ExcludedPlugin> getExcludedPlugins() {
        return List.of();
    }

    /**
     * Immutable description of a plugin discovered on the classpath or registered directly
     * that was excluded from activation.
     *
     * @since 10.0
     */
    record ExcludedPlugin(String name, String pluginClass, String version, String category, String reason) {
    }

    /**
     * Resets the discovery state so plugins can be discovered again.
     *
     * <p><strong>Warning:</strong> This should only be done in controlled environments, usually during testing.</p>
     */
    void reset();
}
