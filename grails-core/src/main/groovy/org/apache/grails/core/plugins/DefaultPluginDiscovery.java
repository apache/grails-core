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

import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.aot.AotDetector;
import org.springframework.core.env.Environment;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.UrlResource;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;

import grails.plugins.GrailsPluginSorter;
import grails.plugins.GrailsVersionUtils;
import grails.plugins.exceptions.PluginException;
import grails.plugins.metadata.PluginDefinition;
import grails.util.Metadata;
import org.apache.grails.core.aot.AotPluginRegistry;
import org.apache.grails.core.plugins.filters.PluginFilter;
import org.apache.grails.core.plugins.filters.PluginFilterRetriever;

/**
 * Default {@link PluginDiscovery} implementation used during Grails bootstrap.
 *
 * <p>This class discovers plugins from two sources:</p>
 * <ul>
 *     <li>classpath plugin descriptors discovered via {@link ClasspathPluginFinder}</li>
 *     <li>plugin classes registered directly through {@link #setPluginClasses(Class[])}</li>
 * </ul>
 *
 * <p>When {@link #init(Environment)} is invoked, the discovery process loads candidate plugins, applies the
 * configured {@link PluginFilter}, leaves out the plugins that do not support the current Grails environment,
 * checks every plugin's dependencies, applies evictions, and puts the plugins in their one order with
 * {@link GrailsPluginSorter}. Configuration, bean registrars, hooks, artefacts, views and messages all follow
 * that order.</p>
 *
 * <p>Every {@code dependsOn} of every plugin must be met. A plugin whose dependency is missing, has a version
 * outside the required range, has no version while a range is required, was left out by the plugin filter or by its
 * environments, or cannot load itself,
 * stops discovery with one {@link PluginException} that names every unmet dependency of every such plugin.
 * Dependencies are checked before evictions are applied: a plugin depending on a plugin another plugin evicts
 * still loads, the evicting plugin standing in for the evicted one.</p>
 */
public class DefaultPluginDiscovery implements PluginDiscovery {

    private static final Logger LOG = LoggerFactory.getLogger(DefaultPluginDiscovery.class);

    /** The required version of a dependency declared by name alone, which accepts every version. */
    private static final String ANY_VERSION = "*";

    protected Metadata applicationMeta = Metadata.getCurrent();
    protected Class<?>[] pluginClasses = new Class[0];
    protected LinkedHashMap<String, PluginInfo> plugins;
    protected List<PluginInfo> orderedPlugins;
    protected Map<String, PluginInfo> failedPlugins;
    protected Map<String, List<String>> unmetDependencies;
    protected Map<String, PluginInfo> filteredOutPlugins;
    protected Map<String, PluginInfo> environmentExcludedPlugins;
    protected Map<String, PluginInfo> evictedPlugins;
    protected Map<String, Set<String>> evictedBy;
    protected Map<String, String> conditionExcludedReasons;
    protected List<ExcludedPlugin> excludedPlugins;
    protected Set<String> excludedAutoConfigurations;
    protected PluginFilter pluginFilter;
    protected boolean loadClasspathPlugins = true;
    protected boolean requireClasspathPlugin = true;
    protected final PluginFilterRetriever filterRetriever;
    protected boolean initialized = false;

    public DefaultPluginDiscovery() {
        this(new PluginFilterRetriever());
    }

    public DefaultPluginDiscovery(PluginFilterRetriever filterRetriever) {
        this.filterRetriever = filterRetriever;
    }

    public DefaultPluginDiscovery(Class<?>[] pluginClasses) {
        this();
        setPluginClasses(pluginClasses);
    }

    @Override
    public void setPluginClasses(Class<?>[] pluginClasses) {
        this.pluginClasses = pluginClasses;
    }

    @Override
    public boolean hasPlugin(String name) {
        return plugins.containsKey(PluginUtils.normalizePluginName(name));
    }

    @Override
    public boolean hasCapability(String capability) {
        if (capability == null || capability.isBlank()) {
            return false;
        }
        String target = capability.trim();
        for (PluginInfo plugin : plugins.values()) {
            if (plugin.getDefinition().getProvides().contains(target)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<PluginInfo> findPluginsProviding(String capability) {
        validateInitialized();
        if (capability == null || capability.isBlank()) {
            return List.of();
        }
        String target = capability.trim();
        return orderedPlugins.stream()
                .filter(plugin -> plugin.getDefinition().getProvides().contains(target))
                .toList();
    }

    @Override
    public PluginInfo findPlugin(String pluginName) {
        validateInitialized();
        return plugins.get(PluginUtils.normalizePluginName(pluginName));
    }

    @Override
    public PluginInfo findPlugin(String pluginName, Object version) {
        validateInitialized();
        var plugin = plugins.get(PluginUtils.normalizePluginName(pluginName));
        if (plugin != null && GrailsVersionUtils.isValidVersion(plugin.getPluginVersion(), version.toString())) {
            return plugin;
        }
        return null;
    }

    /**
     * The plugins that observe the given one, by name or with {@code *}, in plugin order. A plugin never observes
     * itself.
     */
    @Override
    public Collection<PluginInfo> findPluginObservers(PluginInfo plugin) {
        Objects.requireNonNull(plugin, "Argument [plugin] cannot be null");
        validateInitialized();
        var observers = new ArrayList<PluginInfo>();
        for (var candidate : orderedPlugins) {
            if (!candidate.equals(plugin)) {
                var observed = Arrays.asList(candidate.getObservedPluginNames());
                if (observed.contains(plugin.getName()) || observed.contains(PluginUtils.WILDCARD_OBSERVER_PATTERN)) {
                    observers.add(candidate);
                }
            }
        }
        return Collections.unmodifiableList(observers);
    }

    @Override
    public List<PluginInfo> getPluginsInTopologicalOrder() {
        validateInitialized();
        return Collections.unmodifiableList(orderedPlugins);
    }

    @Override
    public void setLoadPluginsFromClasspath(boolean loadClasspathPlugins) {
        this.loadClasspathPlugins = loadClasspathPlugins;
    }

    @Override
    public void setClasspathPluginsRequired(boolean requireClasspathPlugin) {
        this.requireClasspathPlugin = requireClasspathPlugin;
    }

    @Override
    public void setPluginFilter(PluginFilter filter) {
        this.pluginFilter = filter;
    }

    @Override
    public void init(Environment environment) {
        if (!initialized) {
            if (environment == null) {
                throw new IllegalArgumentException("Environment must be provided to determine plugin order");
            }
            populatePlugins(environment);
        }
    }

    @Override
    public Set<String> getExcludedAutoConfigurations() {
        return excludedAutoConfigurations != null ?
                Collections.unmodifiableSet(excludedAutoConfigurations) : Set.of();
    }

    @Override
    public List<ExcludedPlugin> getExcludedPlugins() {
        return excludedPlugins != null ?
                Collections.unmodifiableList(excludedPlugins) : List.of();
    }

    /**
     * Resets all derived discovery state so plugin discovery can be performed again.
     *
     * <p>This is primarily intended for controlled scenarios such as tests.</p>
     */
    @Override
    public void reset() {
        initialized = false;
        plugins = new LinkedHashMap<>();
        orderedPlugins = new ArrayList<>();
        failedPlugins = new LinkedHashMap<>();
        unmetDependencies = new LinkedHashMap<>();
        filteredOutPlugins = new HashMap<>();
        environmentExcludedPlugins = new HashMap<>();
        evictedPlugins = new LinkedHashMap<>();
        evictedBy = new LinkedHashMap<>();
        conditionExcludedReasons = new LinkedHashMap<>();
        excludedPlugins = new ArrayList<>();
        excludedAutoConfigurations = new LinkedHashSet<>();
    }

    /**
     * Applies the configured plugin filter to the discovered plugins.
     *
     * <p>If no explicit filter has been set, the filter is resolved from the supplied environment through
     * {@link PluginFilterRetriever}.</p>
     *
     * @param plugins the discovered plugins to filter
     * @param environment the environment used to resolve a filter when necessary
     * @return the filtered plugins in their original encounter order
     */
    List<PluginInfo> filterPlugins(List<PluginInfo> plugins, Environment environment) {
        if (pluginFilter == null) {
            pluginFilter = filterRetriever.getPluginFilter(environment);
        }

        var filtered = new HashSet<>(pluginFilter.filterPluginList(plugins));
        return plugins.stream()
                .filter(filtered::contains)
                .toList();
    }

    /**
     * Discovers, filters, checks and orders plugins for the current environment.
     *
     * <p>This method discovers classpath plugins, adds the plugin classes registered directly, applies the
     * configured filter, resets previous discovery state, leaves out the plugins that do not support the current
     * Grails environment, checks the dependencies of the others, applies their evictions and sorts them.</p>
     *
     * @param environment the environment used to determine plugin filtering and load order
     * @throws PluginException if a {@code dependsOn} of any plugin is not met, or the plugins' order is circular
     */
    void populatePlugins(Environment environment) {
        var classLoader = resolveClassLoader();
        if (tryPopulateFromAotRegistry(classLoader, environment)) {
            return;
        }
        Map<String, ClasspathPluginFinder.ConditionExclusion> conditionExcluded = new LinkedHashMap<>();
        List<PluginInfo> classpathPlugins;
        if (loadClasspathPlugins) {
            classpathPlugins = new ClasspathPluginFinder()
                    .findClasspathPlugins(classLoader, applicationMeta.getGrailsVersion(), environment, conditionExcluded);
        } else {
            classpathPlugins = Collections.emptyList();
        }

        if (loadClasspathPlugins && requireClasspathPlugin && classpathPlugins.isEmpty() && conditionExcluded.isEmpty()) {
            LOG.debug("No Grails plugins found via META-INF/grails/plugins.imports descriptors");
            throw new IllegalStateException(
                    "Grails was unable to load plugins dynamically. This is normally a " +
                            "problem with the container class loader configuration, see " +
                            "troubleshooting and FAQ for more info.");
        }

        var allPlugins = new ArrayList<>(classpathPlugins);
        allPlugins.addAll(registeredPlugins(environment, classLoader, conditionExcluded));

        var filteredPlugins = filterPlugins(allPlugins, environment);

        reset();
        initialized = true;

        conditionExcluded.forEach((name, exclusion) -> {
            conditionExcludedReasons.putIfAbsent(name, exclusion.reason());
            excludedPlugins.add(new ExcludedPlugin(
                    name,
                    exclusion.definition().getPluginClass(),
                    exclusion.definition().getPluginVersion(),
                    "conditional",
                    exclusion.reason()));
            excludeAutoConfiguration(exclusion.definition());
        });

        for (var plugin : allPlugins) {
            if (!filteredPlugins.contains(plugin)) {
                filteredOutPlugins.putIfAbsent(plugin.getName(), plugin);
                excludedPlugins.add(new ExcludedPlugin(
                        plugin.getName(),
                        plugin.getPluginClass().getName(),
                        plugin.getPluginVersion(),
                        "filtered",
                        "excluded by plugin filter (grails.plugin.excludes / grails.plugin.includes)"));
                excludeAutoConfiguration(plugin.getDefinition());
            }
        }
        var candidates = supportedInCurrentEnvironment(filteredPlugins);

        if (candidates.isEmpty()) {
            LOG.debug("All plugins were excluded by plugin filtering or by their environments");
            return;
        }

        for (var candidate : candidates) {
            registerPlugin(candidate);
        }
        resolvePresenceConditionsAndEvictions(environment, classLoader);
        verifyGrailsVersionCompatibility(environment);
        removePluginsWithUnmetDependencies();
        if (!unmetDependencies.isEmpty()) {
            initialized = false;
            throw new PluginException(unmetDependenciesMessage());
        }

        Map<String, List<String>> capabilityProviders = buildCapabilityProviders();
        Map<String, Set<String>> evictionReplacements = resolveActiveEvictionReplacements();
        try {
            orderedPlugins = GrailsPluginSorter.sort(plugins.values(), PluginInfo::getName,
                    plugin -> expandAfter(plugin.getDefinition(), capabilityProviders, evictionReplacements),
                    plugin -> expandBefore(plugin.getDefinition(), capabilityProviders));
        }
        catch (PluginException e) {
            initialized = false;
            throw e;
        }
    }

    /**
     * Fast path for Spring AOT / native-image startup: when generated AOT artifacts are active and
     * {@value AotPluginRegistry#AOT_PLUGIN_REGISTRY_PATH} is on the classpath, loads the pre-validated,
     * pre-sorted plugin graph directly without classpath scanning, ASM bytecode condition evaluation,
     * or topological sorting.
     */
    private boolean tryPopulateFromAotRegistry(ClassLoader classLoader, Environment environment) {
        if (!AotDetector.useGeneratedArtifacts() || !loadClasspathPlugins) {
            return false;
        }
        if (pluginClasses != null && pluginClasses.length > 0) {
            return false;
        }
        if ("false".equalsIgnoreCase(environment.getProperty("grails.plugin.aot.enabled"))) {
            return false;
        }
        AotPluginRegistry.AotSnapshot snapshot = AotPluginRegistry.load(classLoader);
        if (snapshot == null) {
            return false;
        }
        String currentEnv = grails.util.Environment.getCurrent().getName();
        if (snapshot.environment() != null && !snapshot.environment().equals(currentEnv)) {
            LOG.warn("AOT plugin registry {} was generated for environment [{}] but runtime environment is [{}]; " +
                    "falling back to full plugin discovery",
                    AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH, snapshot.environment(), currentEnv);
            return false;
        }
        reset();
        for (PluginDefinition definition : snapshot.plugins()) {
            Class<?> pluginClass;
            try {
                pluginClass = Class.forName(definition.getPluginClass(), false, classLoader);
            }
            catch (ClassNotFoundException | LinkageError e) {
                throw new PluginException("Failed to load AOT plugin class [" + definition.getPluginClass() +
                        "] for plugin [" + definition.getPluginName() + "]: " + e.getMessage(), e);
            }
            URL descriptorUrl = classLoader.getResource(
                    PluginUtils.getPluginDescriptorPath(definition.getPluginName()));
            Resource descriptorResource = descriptorUrl != null ? new UrlResource(descriptorUrl) : null;
            Resource configResource = PluginUtils.readPluginConfiguration(definition.getPluginName(), classLoader);
            PluginInfo info = new PluginInfo(definition, pluginClass, descriptorResource, configResource);
            plugins.put(info.getName(), info);
            orderedPlugins.add(info);
        }
        excludedAutoConfigurations.addAll(snapshot.excludedAutoConfigurations());
        excludedPlugins.addAll(snapshot.excludedPlugins());
        initialized = true;
        if (LOG.isDebugEnabled()) {
            LOG.debug("Loaded {} Grails plugins from AOT static registry {}", orderedPlugins.size(),
                    AotPluginRegistry.AOT_PLUGIN_REGISTRY_PATH);
        }
        return true;
    }

    /**
     * The plugins that support the current Grails environment. The others are recorded, so a plugin that depends on
     * one of them is reported as depending on a plugin its environments leave out.
     */
    private List<PluginInfo> supportedInCurrentEnvironment(List<PluginInfo> filteredPlugins) {
        var current = grails.util.Environment.getCurrent();
        var supported = new ArrayList<PluginInfo>();
        for (var plugin : filteredPlugins) {
            if (plugin.supportsEnvironment(current)) {
                supported.add(plugin);
            } else {
                environmentExcludedPlugins.putIfAbsent(plugin.getName(), plugin);
                excludedPlugins.add(new ExcludedPlugin(
                        plugin.getName(),
                        plugin.getPluginClass().getName(),
                        plugin.getPluginVersion(),
                        "environment",
                        "does not support the [" + current.getName() + "] environment"));
                excludeAutoConfiguration(plugin.getDefinition());
                LOG.info("Grails plugin {} does not support the [{}] environment and was not loaded", plugin, current.getName());
            }
        }
        return supported;
    }

    private void validateInitialized() {
        if (!initialized) {
            throw new IllegalStateException("init() must be called prior to fetching the plugin order.");
        }
    }

    /**
     * Removes every plugin a dependency of which is not met, recording why. A plugin depending on one removed
     * this way cannot load either, so removing repeats until every remaining plugin has its dependencies. Each
     * round checks every plugin against the same plugins, so what is reported does not depend on the order the
     * plugins were found in.
     */
    private void removePluginsWithUnmetDependencies() {
        boolean removed = true;
        while (removed) {
            var unmetThisRound = new LinkedHashMap<PluginInfo, List<String>>();
            for (var plugin : plugins.values()) {
                var unmet = unresolvedDependencies(plugin);
                if (!unmet.isEmpty()) {
                    unmetThisRound.put(plugin, unmet);
                }
            }
            unmetThisRound.forEach((plugin, unmet) -> {
                plugins.remove(plugin.getName());
                failedPlugins.put(plugin.getName(), plugin);
                unmetDependencies.put(plugin.getName(), unmet);
            });
            removed = !unmetThisRound.isEmpty();
        }
    }

    /**
     * Applies the evictions of the currently active plugins. Evicted plugins are recorded in
     * {@link #evictedPlugins} so a {@code dependsOn} targeting an evicted plugin still resolves
     * (the evicting plugin standing in for it), while {@code requires} capabilities and
     * {@code @ConditionalOnPlugin} / {@code @ConditionalOnMissingPlugin} see only active plugins.
     *
     * @return {@code true} if at least one plugin was evicted in this pass
     */
    private boolean applyEvictions(Set<String> appliedEvictors) {
        var evictions = new LinkedHashMap<PluginInfo, String[]>();
        for (var plugin : plugins.values()) {
            if (plugin.getEvictions().length > 0) {
                evictions.put(plugin, plugin.getEvictions());
            }
        }
        boolean evictedAny = false;
        for (Map.Entry<PluginInfo, String[]> entry : evictions.entrySet()) {
            PluginInfo evictor = entry.getKey();
            for (var name : entry.getValue()) {
                String normalized = PluginUtils.normalizePluginName(name);
                var evicted = plugins.remove(normalized);
                if (evicted != null) {
                    evictedAny = true;
                    appliedEvictors.add(evictor.getName());
                    evictedPlugins.putIfAbsent(evicted.getName(), evicted);
                    evictedBy.computeIfAbsent(evicted.getName(), ignored -> new LinkedHashSet<>())
                            .add(evictor.getName());
                    excludedPlugins.add(new ExcludedPlugin(
                            evicted.getName(),
                            evicted.getPluginClass().getName(),
                            evicted.getPluginVersion(),
                            "evicted",
                            "evicted by plugin [" + evictor.getName() + "]"));
                    excludeAutoConfiguration(evicted.getDefinition());
                    if (LOG.isInfoEnabled()) {
                        LOG.info("Grails plug-in {} was evicted by {}", evicted, evictor);
                    }
                }
                else if (evictedPlugins.containsKey(normalized)) {
                    appliedEvictors.add(evictor.getName());
                    evictedBy.computeIfAbsent(normalized, ignored -> new LinkedHashSet<>())
                            .add(evictor.getName());
                }
            }
        }
        return evictedAny;
    }

    private void excludeAutoConfiguration(PluginDefinition definition) {
        if (definition == null) {
            return;
        }
        excludedAutoConfigurations.addAll(definition.getAllAutoConfigurations());
    }

    /**
     * The message of the exception that stops discovery: one line for every plugin that cannot be loaded, naming
     * each of its unmet dependencies.
     */
    private String unmetDependenciesMessage() {
        var message = new StringBuilder("Grails plug-ins cannot be loaded because their dependencies are not met:");
        unmetDependencies.forEach((name, unmet) -> {
            var plugin = failedPlugins.get(name);
            message.append(System.lineSeparator())
                    .append("- Grails plug-in [").append(name).append(']');
            if (plugin.getPluginVersion() != null) {
                message.append(" with version [").append(plugin.getPluginVersion()).append(']');
            }
            message.append(" cannot be loaded: ").append(String.join("; ", unmet));
        });
        return message.toString();
    }

    /**
     * Evaluates {@code @ConditionalOnPlugin} / {@code @ConditionalOnMissingPlugin} conditions and plugin
     * evictions to a deterministic, classpath-order-independent fixed point.
     *
     * <p>Each round evaluates every non-evicted candidate simultaneously against the active set from the
     * previous round (never mutating the set mid-round), repeating until the active set stabilizes.
     * Evictions declared by active plugins are then applied; if any plugin is evicted, presence conditions
     * are re-converged against the remaining candidates so {@code @ConditionalOnMissingPlugin} and
     * {@code @ConditionalOnPlugin} reflect the evicted state. An oscillating cycle (for example two plugins
     * each declaring {@code @ConditionalOnMissingPlugin} on the other) or an evicting plugin that becomes
     * inactive after its own evictions are applied fails fast with a {@link PluginException}.</p>
     */
    private void resolvePresenceConditionsAndEvictions(Environment environment, ClassLoader classLoader) {
        if (plugins.isEmpty()) {
            return;
        }
        // Sort candidates by plugin name so evaluation and diagnostics never depend on classpath order.
        List<PluginInfo> sortedCandidates = new ArrayList<>(plugins.values());
        sortedCandidates.sort(Comparator.comparing(PluginInfo::getName));
        Map<String, PluginInfo> allCandidates = new LinkedHashMap<>();
        for (PluginInfo candidate : sortedCandidates) {
            allCandidates.put(candidate.getName(), candidate);
        }

        ResourceLoader resourceLoader = new DefaultResourceLoader(classLoader);
        MetadataReaderFactory metadataReaderFactory = new CachingMetadataReaderFactory(resourceLoader);
        Map<String, String> finalExclusionReasons = new LinkedHashMap<>();
        Set<String> appliedEvictors = new LinkedHashSet<>();

        boolean evictedAny;
        do {
            finalExclusionReasons = convergePluginPresenceConditions(
                    allCandidates, environment, classLoader, resourceLoader, metadataReaderFactory);
            evictedAny = applyEvictions(appliedEvictors);
        } while (evictedAny);

        List<String> inactiveEvictors = new ArrayList<>();
        for (String evictorName : appliedEvictors) {
            if (!plugins.containsKey(evictorName)) {
                inactiveEvictors.add(evictorName);
            }
        }
        if (!inactiveEvictors.isEmpty()) {
            initialized = false;
            throw new PluginException("Circular @ConditionalOnPlugin/@ConditionalOnMissingPlugin and eviction " +
                    "dependency among Grails plug-ins: " + inactiveEvictors + " evicted another plugin but ended up " +
                    "inactive after re-evaluating plugin presence conditions. Break the cycle so evicting plugins " +
                    "remain active.");
        }

        for (Map.Entry<String, PluginInfo> entry : allCandidates.entrySet()) {
            String name = entry.getKey();
            PluginInfo plugin = entry.getValue();
            if (!plugins.containsKey(name) && !evictedPlugins.containsKey(name)) {
                String reason = finalExclusionReasons.getOrDefault(name, "plugin condition did not match");
                LOG.info("Grails plugin [{}] was not loaded because its @ConditionalOnPlugin/@ConditionalOnMissingPlugin annotations did not match: {}",
                        name, reason);
                conditionExcludedReasons.putIfAbsent(name, reason);
                excludedPlugins.add(new ExcludedPlugin(
                        name,
                        plugin.getPluginClass().getName(),
                        plugin.getPluginVersion(),
                        "conditional",
                        reason));
                excludeAutoConfiguration(plugin.getDefinition());
            }
        }
    }

    private Map<String, String> convergePluginPresenceConditions(
            Map<String, PluginInfo> allCandidates,
            Environment environment,
            ClassLoader classLoader,
            ResourceLoader resourceLoader,
            MetadataReaderFactory metadataReaderFactory) {
        Set<Set<String>> seenStates = new HashSet<>();
        seenStates.add(Set.copyOf(plugins.keySet()));
        while (true) {
            LinkedHashMap<String, PluginInfo> nextActive = new LinkedHashMap<>();
            Map<String, String> exclusionReasons = new LinkedHashMap<>();
            for (PluginInfo candidate : allCandidates.values()) {
                if (evictedPlugins.containsKey(candidate.getName())) {
                    continue;
                }
                PluginConditionEvaluator.Evaluation evaluation = PluginConditionEvaluator.evaluatePluginPresence(
                        candidate, this, metadataReaderFactory, environment, resourceLoader, classLoader);
                if (evaluation.matched()) {
                    nextActive.put(candidate.getName(), candidate);
                } else {
                    String reason = evaluation.reason() != null ? evaluation.reason() : "plugin condition did not match";
                    exclusionReasons.put(candidate.getName(), reason);
                }
            }
            if (nextActive.keySet().equals(plugins.keySet())) {
                plugins = nextActive;
                return exclusionReasons;
            }
            Set<String> nextKeys = Set.copyOf(nextActive.keySet());
            if (!seenStates.add(nextKeys)) {
                List<String> oscillating = new ArrayList<>();
                for (String name : allCandidates.keySet()) {
                    if (plugins.containsKey(name) != nextActive.containsKey(name)) {
                        oscillating.add(name);
                    }
                }
                initialized = false;
                throw new PluginException("Circular @ConditionalOnPlugin/@ConditionalOnMissingPlugin dependency " +
                        "among Grails plug-ins: " + oscillating + ". Break the cycle so plugin activation converges " +
                        "to a single deterministic state.");
            }
            plugins = nextActive;
        }
    }

    private Map<String, List<String>> buildCapabilityProviders() {
        Map<String, List<String>> providers = new LinkedHashMap<>();
        for (PluginInfo plugin : plugins.values()) {
            for (String capability : plugin.getDefinition().getProvides()) {
                providers.computeIfAbsent(capability, ignored -> new ArrayList<>()).add(plugin.getName());
            }
        }
        return providers;
    }

    private Map<String, Set<String>> resolveActiveEvictionReplacements() {
        if (evictedBy == null || evictedBy.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> resolved = new LinkedHashMap<>();
        for (String evictedName : evictedBy.keySet()) {
            Set<String> active = new LinkedHashSet<>();
            collectActiveReplacements(evictedName, active, new HashSet<>());
            if (!active.isEmpty()) {
                resolved.put(evictedName, Collections.unmodifiableSet(active));
            }
        }
        return resolved;
    }

    private void collectActiveReplacements(String evictedName, Set<String> active, Set<String> visited) {
        if (!visited.add(evictedName)) {
            return;
        }
        Set<String> evictors = evictedBy.get(evictedName);
        if (evictors == null) {
            return;
        }
        for (String evictor : evictors) {
            if (plugins.containsKey(evictor)) {
                active.add(evictor);
            }
            else if (evictedBy.containsKey(evictor)) {
                collectActiveReplacements(evictor, active, visited);
            }
        }
    }

    private static List<String> expandAfter(
            PluginDefinition definition,
            Map<String, List<String>> capabilityProviders,
            Map<String, Set<String>> evictionReplacements) {
        Set<String> expanded = new LinkedHashSet<>();
        for (String dep : definition.getDependsOn().keySet()) {
            Set<String> replacements = evictionReplacements.get(dep);
            if (replacements != null) {
                for (String replacement : replacements) {
                    if (!replacement.equals(definition.getPluginName())) {
                        expanded.add(replacement);
                    }
                }
            }
            else {
                expanded.add(dep);
            }
        }
        for (String ref : definition.getAfter()) {
            addOrderRef(expanded, ref, definition.getPluginName(), capabilityProviders);
        }
        for (String requiredCap : definition.getRequires()) {
            for (String provider : capabilityProviders.getOrDefault(requiredCap, List.of())) {
                if (!provider.equals(definition.getPluginName())) {
                    expanded.add(provider);
                }
            }
        }
        return List.copyOf(expanded);
    }

    private static List<String> expandBefore(PluginDefinition definition, Map<String, List<String>> capabilityProviders) {
        Set<String> expanded = new LinkedHashSet<>();
        for (String ref : definition.getBefore()) {
            addOrderRef(expanded, ref, definition.getPluginName(), capabilityProviders);
        }
        return List.copyOf(expanded);
    }

    private static void addOrderRef(Set<String> target, String ref, String selfName,
            Map<String, List<String>> capabilityProviders) {
        if (ref.startsWith(PluginDefinition.CAPABILITY_PREFIX)) {
            String cap = ref.substring(PluginDefinition.CAPABILITY_PREFIX.length());
            for (String provider : capabilityProviders.getOrDefault(cap, List.of())) {
                if (!provider.equals(selfName)) {
                    target.add(provider);
                }
            }
        } else {
            target.add(ref);
        }
    }

    private void verifyGrailsVersionCompatibility(Environment environment) {
        String targetGrailsVersion = applicationMeta != null ? applicationMeta.getGrailsVersion() : null;
        if (targetGrailsVersion == null || targetGrailsVersion.isBlank()) {
            targetGrailsVersion = grails.util.Environment.getGrailsVersion();
        }
        if (targetGrailsVersion == null || targetGrailsVersion.isBlank()) {
            return;
        }
        boolean ignoreMismatch = Boolean.parseBoolean(
                environment.getProperty("grails.plugin.ignoreVersionMismatch", "false"));
        List<String> incompatible = new ArrayList<>();
        for (var plugin : plugins.values()) {
            if (!plugin.isGrailsVersionCompatible(targetGrailsVersion)) {
                StringBuilder entry = new StringBuilder("- Grails plug-in [").append(plugin.getName()).append(']');
                if (plugin.getPluginVersion() != null) {
                    entry.append(" with version [").append(plugin.getPluginVersion()).append(']');
                }
                entry.append(" requires Grails version [").append(plugin.getGrailsVersionRange())
                        .append("] but application runs Grails [").append(targetGrailsVersion).append(']');
                incompatible.add(entry.toString());
            }
        }
        if (!incompatible.isEmpty() && !ignoreMismatch) {
            initialized = false;
            throw new PluginException(
                    "Grails plug-ins are incompatible with Grails version [" + targetGrailsVersion + "]:" +
                            System.lineSeparator() + String.join(System.lineSeparator(), incompatible));
        }
    }

    private List<String> unresolvedDependencies(PluginInfo plugin) {
        var unresolvedDependencies = new ArrayList<String>();
        for (var name : plugin.getDependsOnNames()) {
            var requiredVersion = plugin.getDependentVersion(name);
            var normalizedName = PluginUtils.normalizePluginName(name);
            var dependency = plugins.get(normalizedName);
            if (dependency == null) {
                dependency = evictedPlugins.get(normalizedName);
            }
            if (dependency != null) {
                if (dependency.getPluginVersion() == null && !ANY_VERSION.equals(requiredVersion.trim())) {
                    unresolvedDependencies.add(
                            "dependency [" + name + "] has no version, so the required version [" + requiredVersion +
                                    "] cannot be checked: build [" + name + "] with a version, as the Grails Gradle " +
                                    "plugin does, or depend on it by name alone"
                    );
                }
                else if (!GrailsVersionUtils.isValidVersion(dependency.getPluginVersion(), requiredVersion)) {
                    unresolvedDependencies.add(
                            "dependency [" + name + "] has version [" + dependency.getPluginVersion() +
                                    "] but requires [" + requiredVersion + "]"
                    );
                }
            } else if (unmetDependencies.containsKey(normalizedName)) {
                unresolvedDependencies.add(
                        "dependency [" + name + "] with required version [" + requiredVersion + "] failed to load"
                );
            } else if (environmentExcludedPlugins.containsKey(normalizedName)) {
                unresolvedDependencies.add(
                        "dependency [" + name + "] does not support the [" + grails.util.Environment.getCurrent().getName() +
                                "] environment; leave [" + plugin.getName() + "] out of that environment too, with " +
                                "@ConditionalOnGrailsEnv"
                );
            } else if (filteredOutPlugins.containsKey(normalizedName)) {
                unresolvedDependencies.add(
                        "dependency [" + name + "] is left out by the plugin filter (grails.plugin.excludes or " +
                                "grails.plugin.includes); leave out [" + plugin.getName() + "] too"
                );
            } else if (conditionExcludedReasons.containsKey(normalizedName)) {
                unresolvedDependencies.add(
                        "dependency [" + name + "] was disabled by its @Conditional annotations (" +
                                conditionExcludedReasons.get(normalizedName) + ")"
                );
            } else {
                unresolvedDependencies.add(
                        "dependency [" + name + "] with required version [" + requiredVersion + "] is missing: " +
                                "add a dependency that provides it, or, if [" + plugin.getName() + "] only has to " +
                                "come after [" + name + "] when it is present, name it in after instead of dependsOn"
                );
            }
        }
        for (var capability : plugin.getDefinition().getRequires()) {
            if (!hasCapability(capability)) {
                unresolvedDependencies.add(
                        "required capability [" + capability + "] is not provided by any active plugin: " +
                                "add a plugin that declares provides = ['" + capability + "']"
                );
            }
        }
        return unresolvedDependencies;
    }

    /**
     * Registers a candidate plugin, skipping one already registered under the same name (a plugin may be
     * declared by more than one descriptor on the classpath): the first one found wins.
     *
     * @param plugin the plugin to register
     */
    private void registerPlugin(PluginInfo plugin) {
        var registeredPlugin = plugins.get(plugin.getName());
        if (registeredPlugin != null) {
            LOG.warn(
                    "Grails plug-in [{}] with version [{}] is already registered; " +
                            "skipping duplicate declaration with version [{}]",
                    plugin.getName(),
                    registeredPlugin.getPluginVersion(),
                    plugin.getPluginVersion()
            );
            return;
        }

        if (LOG.isDebugEnabled()) {
            LOG.debug(
                    "Grails plug-in [{}] with version [{}] loaded successfully",
                    plugin.getName(),
                    plugin.getPluginVersion()
            );
        }
        plugins.put(plugin.getName(), plugin);
    }

    /**
     * The plugins whose classes were registered directly, each described by its {@code @GrailsPluginDescriptor},
     * filtered by any Spring {@code @Conditional} annotations declared on the plugin class.
     */
    private List<PluginInfo> registeredPlugins(
            Environment environment,
            ClassLoader classLoader,
            Map<String, ClasspathPluginFinder.ConditionExclusion> conditionExcluded) {
        if (pluginClasses.length == 0) {
            return Collections.emptyList();
        }
        ResourceLoader resourceLoader = new DefaultResourceLoader(classLoader);
        MetadataReaderFactory metadataReaderFactory = new CachingMetadataReaderFactory(resourceLoader);
        var registered = new ArrayList<PluginInfo>();
        for (var pluginClass : pluginClasses) {
            var pluginInfo = PluginUtils.createPluginInfo(pluginClass);
            ClassLoader pluginClassLoader = pluginClass.getClassLoader();
            ClassLoader effectiveLoader = (pluginClassLoader != null && isAncestorClassLoader(classLoader, pluginClassLoader)) ?
                    pluginClassLoader : classLoader;
            ResourceLoader pluginResourceLoader = effectiveLoader == classLoader ?
                    resourceLoader : new DefaultResourceLoader(effectiveLoader);
            MetadataReaderFactory pluginMetadataReaderFactory = effectiveLoader == classLoader ?
                    metadataReaderFactory : new CachingMetadataReaderFactory(pluginResourceLoader);
            PluginConditionEvaluator.Evaluation evaluation = PluginConditionEvaluator.evaluate(
                    pluginInfo.getName(), pluginClass, pluginMetadataReaderFactory, environment,
                    pluginResourceLoader, effectiveLoader);
            if (!evaluation.matched()) {
                String reason = evaluation.reason() != null ? evaluation.reason() : "condition did not match";
                LOG.info("Grails plugin [{}] was not loaded because its @Conditional annotations did not match: {}",
                        pluginInfo.getName(), reason);
                conditionExcluded.putIfAbsent(pluginInfo.getName(),
                        new ClasspathPluginFinder.ConditionExclusion(pluginInfo.getDefinition(), reason));
                continue;
            }
            registered.add(pluginInfo);
        }
        return registered;
    }

    /**
     * Resolves the base class loader for plugin discovery.
     *
     * @return the thread context class loader, or this class's loader if the thread context loader is not set
     */
    private static boolean isAncestorClassLoader(ClassLoader candidateAncestor, ClassLoader descendant) {
        ClassLoader current = descendant;
        while (current != null) {
            if (current == candidateAncestor) {
                return true;
            }
            current = current.getParent();
        }
        return false;
    }

    private ClassLoader resolveClassLoader() {
        var classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = DefaultPluginDiscovery.class.getClassLoader();
        }
        return classLoader;
    }
}
