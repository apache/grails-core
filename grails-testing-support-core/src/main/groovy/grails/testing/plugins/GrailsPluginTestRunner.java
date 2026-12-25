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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.BeanRegistrar;
import org.springframework.beans.factory.support.BeanRegistryAdapter;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.mock.env.MockEnvironment;

import grails.core.DefaultGrailsApplication;
import grails.core.GrailsApplication;
import grails.plugins.DefaultGrailsPluginManager;
import grails.plugins.GrailsPlugin;
import grails.plugins.GrailsPluginManager;
import grails.plugins.metadata.PluginDefinition;
import grails.util.Environment;
import org.apache.grails.core.plugins.DefaultPluginDiscovery;
import org.apache.grails.core.plugins.PluginConditionEvaluationReporter;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.grails.plugins.DefaultGrailsPlugin;

/**
 * Lightweight, immutable fluent test runner for Grails plugins modeled after Spring Boot's
 * {@code ApplicationContextRunner}.
 *
 * <p>Exercises plugin discovery, {@code @Conditional*} / {@code @ConditionalOnPlugin} /
 * {@code @ConditionalOnGrailsEnv} evaluation, capability resolution, eviction, topological ordering,
 * {@link BeanRegistrar} bean registration, declared {@code autoConfigurations}, and lifecycle hooks
 * in milliseconds without booting a full web server.</p>
 *
 * <p>Every {@code with*} method returns a new immutable runner instance, so a base runner can be
 * shared safely across multiple test methods.</p>
 *
 * @since 10.0
 */
public final class GrailsPluginTestRunner {

    private final List<Class<?>> pluginClasses;
    private final List<Class<?>> configurationClasses;
    private final List<String> propertyPairs;
    private final List<String> profiles;
    private final Map<String, Object> singletonBeans;
    private final boolean loadClasspathPlugins;
    private final @Nullable Environment grailsEnvironment;
    private final @Nullable ClassLoader customClassLoader;
    private final List<Class<?>> hiddenClasses;

    public GrailsPluginTestRunner() {
        this(List.of(), List.of(), List.of(), List.of(), Map.of(), false, null, null, List.of());
    }

    private GrailsPluginTestRunner(
            List<Class<?>> pluginClasses,
            List<Class<?>> configurationClasses,
            List<String> propertyPairs,
            List<String> profiles,
            Map<String, Object> singletonBeans,
            boolean loadClasspathPlugins,
            @Nullable Environment grailsEnvironment,
            @Nullable ClassLoader customClassLoader,
            List<Class<?>> hiddenClasses) {
        this.pluginClasses = List.copyOf(pluginClasses);
        this.configurationClasses = List.copyOf(configurationClasses);
        this.propertyPairs = List.copyOf(propertyPairs);
        this.profiles = List.copyOf(profiles);
        this.singletonBeans = Collections.unmodifiableMap(new LinkedHashMap<>(singletonBeans));
        this.loadClasspathPlugins = loadClasspathPlugins;
        this.grailsEnvironment = grailsEnvironment;
        this.customClassLoader = customClassLoader;
        this.hiddenClasses = List.copyOf(hiddenClasses);
    }

    /** Registers plugin classes to be discovered and loaded in this test run. */
    public GrailsPluginTestRunner withPlugins(Class<?>... classes) {
        List<Class<?>> merged = new ArrayList<>(this.pluginClasses);
        merged.addAll(Arrays.asList(classes));
        return new GrailsPluginTestRunner(
                merged, configurationClasses, propertyPairs, profiles, singletonBeans,
                loadClasspathPlugins, grailsEnvironment, customClassLoader, hiddenClasses);
    }

    /** Enables or disables scanning classpath plugins from {@code META-INF/grails/plugins.imports}. */
    public GrailsPluginTestRunner withClasspathPlugins(boolean enabled) {
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, propertyPairs, profiles, singletonBeans,
                enabled, grailsEnvironment, customClassLoader, hiddenClasses);
    }

    /** Adds Spring environment properties in {@code "key=value"} or {@code "key:value"} form. */
    public GrailsPluginTestRunner withPropertyValues(String... pairs) {
        List<String> merged = new ArrayList<>(this.propertyPairs);
        merged.addAll(Arrays.asList(pairs));
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, merged, profiles, singletonBeans,
                loadClasspathPlugins, grailsEnvironment, customClassLoader, hiddenClasses);
    }

    /** Activates one or more Spring profiles for this test run. */
    public GrailsPluginTestRunner withProfiles(String... activeProfiles) {
        List<String> merged = new ArrayList<>(this.profiles);
        merged.addAll(Arrays.asList(activeProfiles));
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, propertyPairs, merged, singletonBeans,
                loadClasspathPlugins, grailsEnvironment, customClassLoader, hiddenClasses);
    }

    /** Runs discovery and plugin lifecycle under the given Grails {@link Environment}. */
    public GrailsPluginTestRunner withEnvironment(Environment environment) {
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, propertyPairs, profiles, singletonBeans,
                loadClasspathPlugins, environment, customClassLoader, hiddenClasses);
    }

    /** Registers additional Spring {@code @Configuration} or {@code @AutoConfiguration} classes. */
    public GrailsPluginTestRunner withConfiguration(Class<?>... classes) {
        List<Class<?>> merged = new ArrayList<>(this.configurationClasses);
        merged.addAll(Arrays.asList(classes));
        return new GrailsPluginTestRunner(
                pluginClasses, merged, propertyPairs, profiles, singletonBeans,
                loadClasspathPlugins, grailsEnvironment, customClassLoader, hiddenClasses);
    }

    /** Alias for {@link #withConfiguration(Class[])} matching Spring Boot's runner API. */
    public GrailsPluginTestRunner withUserConfiguration(Class<?>... classes) {
        return withConfiguration(classes);
    }

    /** Pre-registers a named singleton bean in the test context before refresh. */
    public GrailsPluginTestRunner withBean(String name, Object bean) {
        Map<String, Object> merged = new LinkedHashMap<>(this.singletonBeans);
        merged.put(name, bean);
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, propertyPairs, profiles, merged,
                loadClasspathPlugins, grailsEnvironment, customClassLoader, hiddenClasses);
    }

    /** Sets a custom {@link ClassLoader} for plugin discovery and context refresh. */
    public GrailsPluginTestRunner withClassLoader(ClassLoader classLoader) {
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, propertyPairs, profiles, singletonBeans,
                loadClasspathPlugins, grailsEnvironment, classLoader, hiddenClasses);
    }

    /** Hides the specified classes via {@link FilteredClassLoader} to test {@code @ConditionalOnClass} guards. */
    public GrailsPluginTestRunner withFilteredClasses(Class<?>... classes) {
        List<Class<?>> merged = new ArrayList<>(this.hiddenClasses);
        merged.addAll(Arrays.asList(classes));
        return new GrailsPluginTestRunner(
                pluginClasses, configurationClasses, propertyPairs, profiles, singletonBeans,
                loadClasspathPlugins, grailsEnvironment, customClassLoader, merged);
    }

    /**
     * Runs plugin discovery, registers plugin beans and declared auto-configurations, refreshes the
     * Spring context, invokes {@code consumer} with the {@link AssertablePluginContext}, and cleans up
     * all resources afterward.
     */
    @SuppressWarnings("PMD.AvoidCatchingGenericException")
    public void run(Consumer<AssertablePluginContext> consumer) {
        String previousEnvProp = System.getProperty(Environment.KEY);
        ClassLoader previousTccl = Thread.currentThread().getContextClassLoader();
        DefaultGrailsPluginManager pluginManager = null;

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            DefaultPluginDiscovery discovery = null;
            DefaultGrailsApplication grailsApplication = null;
            AssertablePluginContext result;
            try {
                if (grailsEnvironment != null) {
                    System.setProperty(Environment.KEY, grailsEnvironment.getName());
                }
                ClassLoader effectiveLoader = resolveClassLoader(previousTccl);
                if (effectiveLoader != null) {
                    Thread.currentThread().setContextClassLoader(effectiveLoader);
                    context.setClassLoader(effectiveLoader);
                }

                MockEnvironment springEnv = buildEnvironment();
                discovery = new DefaultPluginDiscovery(pluginClasses.toArray(new Class<?>[0]));
                discovery.setLoadPluginsFromClasspath(loadClasspathPlugins);
                if (!loadClasspathPlugins) {
                    discovery.setClasspathPluginsRequired(false);
                }
                discovery.init(springEnv);

                context.setEnvironment(springEnv);

                grailsApplication = new DefaultGrailsApplication();
                grailsApplication.setApplicationContext(context);
                grailsApplication.setMainContext(context);

                pluginManager = new DefaultGrailsPluginManager(grailsApplication, discovery);
                pluginManager.setApplicationContext(context);
                pluginManager.loadPlugins();

                PluginConditionEvaluationReporter.record(context.getBeanFactory(), discovery);

                context.getBeanFactory().registerSingleton(PluginDiscovery.BEAN_NAME, discovery);
                context.getBeanFactory().registerSingleton(GrailsApplication.APPLICATION_ID, grailsApplication);
                context.getBeanFactory().registerSingleton(GrailsPluginManager.BEAN_NAME, pluginManager);
                for (Map.Entry<String, Object> entry : singletonBeans.entrySet()) {
                    context.getBeanFactory().registerSingleton(entry.getKey(), entry.getValue());
                }

                applyPluginRegistrars(pluginManager, context, springEnv);
                registerAutoConfigurations(pluginManager, discovery, context, effectiveLoader);
                for (Class<?> configClass : configurationClasses) {
                    context.register(configClass);
                }

                context.refresh();
                pluginManager.doPostProcessing(context);
                pluginManager.onStartup(Map.of());

                result = new AssertablePluginContext(context, grailsApplication, pluginManager, discovery, null);
            }
            catch (RuntimeException failure) {
                result = new AssertablePluginContext(context, grailsApplication, pluginManager, discovery, failure);
            }
            consumer.accept(result);
        }
        finally {
            shutdownQuietly(pluginManager);
            Thread.currentThread().setContextClassLoader(previousTccl);
            restoreEnvironment(previousEnvProp);
        }
    }

    @SuppressWarnings("PMD.AvoidCatchingGenericException")
    private static void shutdownQuietly(@Nullable DefaultGrailsPluginManager pluginManager) {
        if (pluginManager != null && pluginManager.isInitialised() && !pluginManager.isShutdown()) {
            try {
                pluginManager.shutdown();
            }
            catch (RuntimeException ignored) {
                // Best-effort cleanup in test runner teardown
            }
        }
    }

    private void restoreEnvironment(@Nullable String previousEnvProp) {
        if (grailsEnvironment != null) {
            if (previousEnvProp == null) {
                System.clearProperty(Environment.KEY);
            }
            else {
                System.setProperty(Environment.KEY, previousEnvProp);
            }
        }
    }

    private @Nullable ClassLoader resolveClassLoader(@Nullable ClassLoader fallback) {
        ClassLoader base = customClassLoader != null ? customClassLoader : fallback;
        if (hiddenClasses.isEmpty()) {
            return base;
        }
        ClassLoader parent = base != null ? base : ClassLoader.getSystemClassLoader();
        return new FilteredClassLoader(parent, hiddenClasses.toArray(new Class<?>[0]));
    }

    private MockEnvironment buildEnvironment() {
        MockEnvironment env = new MockEnvironment();
        if (!profiles.isEmpty()) {
            env.setActiveProfiles(profiles.toArray(new String[0]));
        }
        for (String pair : propertyPairs) {
            int eq = pair.indexOf('=');
            int colon = pair.indexOf(':');
            int sep;
            if (eq >= 0 && (colon < 0 || eq < colon)) {
                sep = eq;
            }
            else {
                sep = colon;
            }
            if (sep > 0) {
                env.setProperty(pair.substring(0, sep).trim(), pair.substring(sep + 1).trim());
            }
            else {
                env.setProperty(pair.trim(), "true");
            }
        }
        return env;
    }

    private static void applyPluginRegistrars(
            GrailsPluginManager pluginManager,
            AnnotationConfigApplicationContext context,
            ConfigurableEnvironment environment) {
        for (GrailsPlugin plugin : pluginManager.getPlugins()) {
            BeanRegistrar registrar = plugin.getBeanRegistrar();
            if (registrar != null) {
                BeanRegistryAdapter adapter = new BeanRegistryAdapter(
                        context.getDefaultListableBeanFactory(), environment, registrar.getClass());
                registrar.register(adapter, environment);
            }
        }
    }

    private static void registerAutoConfigurations(
            GrailsPluginManager pluginManager,
            PluginDiscovery discovery,
            AnnotationConfigApplicationContext context,
            @Nullable ClassLoader classLoader) {
        Set<String> excluded = discovery.getExcludedAutoConfigurations();
        Set<String> registered = new LinkedHashSet<>();
        ClassLoader loader = classLoader != null ? classLoader : Thread.currentThread().getContextClassLoader();
        for (GrailsPlugin plugin : pluginManager.getPlugins()) {
            if (!(plugin instanceof DefaultGrailsPlugin defaultPlugin)) {
                continue;
            }
            PluginDefinition definition = defaultPlugin.getDefinition();
            if (definition == null) {
                continue;
            }
            for (String autoConfigName : definition.getAllAutoConfigurations()) {
                if (excluded.contains(autoConfigName) || !registered.add(autoConfigName)) {
                    continue;
                }
                try {
                    context.register(Class.forName(autoConfigName, false, loader));
                }
                catch (ClassNotFoundException e) {
                    throw new IllegalStateException(
                            "Could not load plugin auto-configuration [" + autoConfigName + "]", e);
                }
            }
        }
    }
}
