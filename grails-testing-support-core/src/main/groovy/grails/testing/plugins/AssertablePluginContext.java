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
package grails.testing.plugins;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.context.ConfigurableApplicationContext;

import grails.core.GrailsApplication;
import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import org.apache.grails.core.plugins.PluginDiscovery;

/**
 * Result handle passed to {@link GrailsPluginTestRunner#run(java.util.function.Consumer)} callbacks for
 * asserting active plugins, topological ordering, capabilities, exclusions, beans, Spring
 * {@link ConditionEvaluationReport} entries, or startup failures.
 *
 * @since 10.0
 */
public final class AssertablePluginContext {

    private final @Nullable ConfigurableApplicationContext applicationContext;
    private final @Nullable GrailsApplication grailsApplication;
    private final @Nullable GrailsPluginManager pluginManager;
    private final @Nullable PluginDiscovery pluginDiscovery;
    private final @Nullable Throwable startupFailure;

    AssertablePluginContext(
            @Nullable ConfigurableApplicationContext applicationContext,
            @Nullable GrailsApplication grailsApplication,
            @Nullable GrailsPluginManager pluginManager,
            @Nullable PluginDiscovery pluginDiscovery,
            @Nullable Throwable startupFailure) {
        this.applicationContext = applicationContext;
        this.grailsApplication = grailsApplication;
        this.pluginManager = pluginManager;
        this.pluginDiscovery = pluginDiscovery;
        this.startupFailure = startupFailure;
    }

    /** @return {@code true} if plugin discovery and context refresh succeeded without throwing */
    public boolean hasStarted() {
        return startupFailure == null;
    }

    /** @return the failure thrown during discovery or context startup, or {@code null} on success */
    public @Nullable Throwable getStartupFailure() {
        return startupFailure;
    }

    /** @return active plugins in exact topological order */
    public List<GrailsPlugin> getPlugins() {
        assertStarted();
        return pluginManager != null ? pluginManager.getPlugins() : List.of();
    }

    /** @return names of active plugins in exact topological order */
    public List<String> getPluginNames() {
        return getPlugins().stream().map(GrailsPlugin::getName).toList();
    }

    /** @return {@code true} if a plugin with the given logical name is active */
    public boolean hasPlugin(String name) {
        assertStarted();
        return pluginManager != null && pluginManager.hasGrailsPlugin(name);
    }

    /** @return the active plugin with the given logical name, if present */
    public Optional<GrailsPlugin> findPlugin(String name) {
        assertStarted();
        return pluginManager != null ? pluginManager.findPlugin(name) : Optional.empty();
    }

    /** @return {@code true} if any active plugin provides the given capability */
    public boolean hasCapability(String capability) {
        assertStarted();
        return pluginManager != null && pluginManager.hasCapability(capability);
    }

    /** @return active plugins providing the given capability, in topological order */
    public List<GrailsPlugin> getPluginsProviding(String capability) {
        assertStarted();
        return pluginManager != null ? pluginManager.getPluginsProviding(capability) : List.of();
    }

    /** @return plugins excluded during discovery with their category and reason */
    public List<PluginDiscovery.ExcludedPlugin> getExcludedPlugins() {
        return pluginDiscovery != null ? pluginDiscovery.getExcludedPlugins() : List.of();
    }

    /** @return auto-configuration class names suppressed due to excluded plugins */
    public Set<String> getExcludedAutoConfigurations() {
        return pluginDiscovery != null ? pluginDiscovery.getExcludedAutoConfigurations() : Set.of();
    }

    /** @return Spring Boot's {@link ConditionEvaluationReport} for the test context */
    public ConditionEvaluationReport getConditionEvaluationReport() {
        assertStarted();
        if (applicationContext == null) {
            throw new IllegalStateException("ApplicationContext is not available");
        }
        return ConditionEvaluationReport.get(applicationContext.getBeanFactory());
    }

    /** @return the active {@link GrailsPluginManager} */
    public GrailsPluginManager getPluginManager() {
        assertStarted();
        if (pluginManager == null) {
            throw new IllegalStateException("GrailsPluginManager is not available");
        }
        return pluginManager;
    }

    /** @return the active {@link GrailsApplication} */
    public GrailsApplication getGrailsApplication() {
        assertStarted();
        if (grailsApplication == null) {
            throw new IllegalStateException("GrailsApplication is not available");
        }
        return grailsApplication;
    }

    /** @return the refreshed Spring {@link ConfigurableApplicationContext} */
    public ConfigurableApplicationContext getApplicationContext() {
        assertStarted();
        if (applicationContext == null) {
            throw new IllegalStateException("ApplicationContext is not available");
        }
        return applicationContext;
    }

    /** @return {@code true} if the Spring context contains a bean with {@code name} */
    public boolean containsBean(String name) {
        return getApplicationContext().containsBean(name);
    }

    /** @return the single bean matching {@code type} from the Spring context */
    public <T> T getBean(Class<T> type) {
        return getApplicationContext().getBean(type);
    }

    /** @return the bean with {@code name} and {@code type} from the Spring context */
    public <T> T getBean(String name, Class<T> type) {
        return getApplicationContext().getBean(name, type);
    }

    /** @return all beans matching {@code type} from the Spring context */
    public <T> Map<String, T> getBeansOfType(Class<T> type) {
        return getApplicationContext().getBeansOfType(type);
    }

    private void assertStarted() {
        if (startupFailure != null) {
            throw new IllegalStateException(
                    "Plugin context failed to start: " + startupFailure.getMessage(), startupFailure);
        }
    }
}
