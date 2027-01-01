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
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package grails.boot.config;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.ClassMetadata;
import org.springframework.core.type.MethodMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import grails.plugins.GrailsPluginSorter;
import grails.plugins.metadata.PluginDefinition;
import org.apache.grails.core.plugins.PluginDiscovery;
import org.apache.grails.core.plugins.PluginInfo;
import org.apache.grails.core.plugins.PluginUtils;

/**
 * Orders the Spring Boot auto-configurations generated for Grails plugins' {@code beans} blocks
 * according to the resolved Grails plugin graph at startup and during Spring AOT processing.
 *
 * <p>Rather than baking cross-plugin {@code @AutoConfiguration(afterName / beforeName)} edges into
 * bytecode at compile time (which cannot see optional {@code after}/{@code before} plugins absent
 * from a plugin's compile classpath and goes stale across incremental/module upgrades), this
 * processor decorates Spring Boot's shared {@link MetadataReaderFactory} so
 * {@code AutoConfigurationSorter} observes the live plugin ordering edges computed from the
 * discovered {@link PluginDefinition}s.</p>
 *
 * @since 10.0
 */
public final class GrailsPluginAutoConfigurationOrder {

    static final String SHARED_METADATA_READER_FACTORY_BEAN_NAME =
            "org.springframework.boot.autoconfigure.internalCachingMetadataReaderFactory";

    private static final String AUTO_CONFIGURATION = AutoConfiguration.class.getName();
    private static final String AUTO_CONFIGURE_AFTER = AutoConfigureAfter.class.getName();
    private static final String AUTO_CONFIGURE_BEFORE = AutoConfigureBefore.class.getName();
    private static final String AUTO_CONFIGURE_ORDER = AutoConfigureOrder.class.getName();
    private static final String AUTO_CONFIGURE_EXCLUDE_PROPERTY = "spring.autoconfigure.exclude";

    private GrailsPluginAutoConfigurationOrder() {
    }

    /**
     * Registers the runtime/AOT plugin auto-configuration ordering hook on the given context.
     */
    public static void register(ConfigurableApplicationContext applicationContext) {
        PluginOrderMetadataReaderPostProcessor processor = new PluginOrderMetadataReaderPostProcessor(applicationContext);
        applicationContext.addBeanFactoryPostProcessor(processor);
    }

    /**
     * Computes the {@code after} and {@code before} auto-configuration targets for every plugin that
     * declares a generated or explicit auto-configuration, following {@code dependsOn}, {@code requires},
     * {@code after}, and {@code before} transitively through plugins that have no auto-configuration of
     * their own. The returned map preserves the Grails plugin topological order (including its plugin-name
     * tie-break), which {@link #wrap} uses to emit non-conflicting tie-break {@code @AutoConfigureAfter}
     * edges without altering {@code @AutoConfigureOrder}.
     */
    public static Map<String, SiblingOrder> computeOrder(Collection<PluginDefinition> definitions) {
        if (definitions.isEmpty()) {
            return Map.of();
        }
        Map<String, PluginDefinition> byName = new LinkedHashMap<>();
        Map<String, List<String>> capabilityProviders = new LinkedHashMap<>();
        for (PluginDefinition definition : definitions) {
            byName.put(definition.getPluginName(), definition);
            for (String capability : definition.getProvides()) {
                capabilityProviders.computeIfAbsent(capability, ignored -> new ArrayList<>()).add(definition.getPluginName());
            }
        }
        List<PluginDefinition> ordered = GrailsPluginSorter.sort(
                byName.values(),
                PluginDefinition::getPluginName,
                def -> expandAfterRefs(def, capabilityProviders),
                def -> expandBeforeRefs(def, capabilityProviders));
        return computeOrderInSequence(ordered);
    }

    private static Map<String, SiblingOrder> computeOrderInSequence(List<PluginDefinition> orderedDefinitions) {
        if (orderedDefinitions.isEmpty()) {
            return Map.of();
        }
        Map<String, PluginDefinition> byName = new LinkedHashMap<>();
        Map<String, List<String>> capabilityProviders = new LinkedHashMap<>();
        for (PluginDefinition definition : orderedDefinitions) {
            byName.put(definition.getPluginName(), definition);
            for (String capability : definition.getProvides()) {
                capabilityProviders.computeIfAbsent(capability, ignored -> new ArrayList<>()).add(definition.getPluginName());
            }
        }
        Map<String, Set<String>> predecessors = new LinkedHashMap<>();
        Map<String, Set<String>> successors = new LinkedHashMap<>();
        for (String name : byName.keySet()) {
            predecessors.put(name, new LinkedHashSet<>());
            successors.put(name, new LinkedHashSet<>());
        }
        for (PluginDefinition definition : orderedDefinitions) {
            String name = definition.getPluginName();
            for (String earlier : expandAfterRefs(definition, capabilityProviders)) {
                if (byName.containsKey(earlier)) {
                    predecessors.get(name).add(earlier);
                    successors.get(earlier).add(name);
                }
            }
            for (String later : expandBeforeRefs(definition, capabilityProviders)) {
                if (byName.containsKey(later)) {
                    successors.get(name).add(later);
                    predecessors.get(later).add(name);
                }
            }
        }
        Map<String, SiblingOrder> result = new LinkedHashMap<>();
        for (PluginDefinition definition : orderedDefinitions) {
            List<String> autoConfigs = definition.getAllAutoConfigurations();
            if (autoConfigs.isEmpty()) {
                continue;
            }
            Set<String> after = collectSiblings(predecessors.get(definition.getPluginName()), byName, predecessors,
                    new LinkedHashSet<>(List.of(definition.getPluginName())));
            Set<String> before = collectSiblings(successors.get(definition.getPluginName()), byName, successors,
                    new LinkedHashSet<>(List.of(definition.getPluginName())));
            for (String sibling : autoConfigs) {
                Set<String> siblingAfter = new LinkedHashSet<>(after);
                Set<String> siblingBefore = new LinkedHashSet<>(before);
                siblingAfter.removeAll(autoConfigs);
                siblingBefore.removeAll(autoConfigs);
                result.putIfAbsent(sibling, new SiblingOrder(
                        Collections.unmodifiableSet(siblingAfter),
                        Collections.unmodifiableSet(siblingBefore)));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static List<String> expandAfterRefs(PluginDefinition definition, Map<String, List<String>> capabilityProviders) {
        Set<String> names = new LinkedHashSet<>();
        for (String ref : definition.getOrderedAfter()) {
            resolveOrderRef(names, ref, definition.getPluginName(), capabilityProviders);
        }
        for (String cap : definition.getRequires()) {
            for (String provider : capabilityProviders.getOrDefault(cap, List.of())) {
                if (!provider.equals(definition.getPluginName())) {
                    names.add(provider);
                }
            }
        }
        return List.copyOf(names);
    }

    private static List<String> expandBeforeRefs(PluginDefinition definition, Map<String, List<String>> capabilityProviders) {
        Set<String> names = new LinkedHashSet<>();
        for (String ref : definition.getBefore()) {
            resolveOrderRef(names, ref, definition.getPluginName(), capabilityProviders);
        }
        return List.copyOf(names);
    }

    private static void resolveOrderRef(Set<String> target, String ref, String selfName,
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

    private static Set<String> collectSiblings(
            Set<String> names,
            Map<String, PluginDefinition> byName,
            Map<String, Set<String>> edges,
            Set<String> visited) {
        Set<String> found = new LinkedHashSet<>();
        for (String name : names) {
            if (!visited.add(name)) {
                continue;
            }
            PluginDefinition other = byName.get(name);
            if (other == null) {
                continue;
            }
            List<String> siblings = other.getAllAutoConfigurations();
            if (!siblings.isEmpty()) {
                found.addAll(siblings);
            }
            else {
                found.addAll(collectSiblings(edges.get(name), byName, edges, visited));
            }
        }
        return found;
    }

    /**
     * Additional {@code @AutoConfigureAfter} / {@code @AutoConfigureBefore} target class names derived
     * from Grails plugin ordering for one plugin's auto-configuration class.
     */
    public record SiblingOrder(Set<String> after, Set<String> before) {
    }

    /**
     * Wraps a {@link MetadataReaderFactory} so Spring Boot's {@code AutoConfigurationSorter} observes
     * the computed plugin ordering edges for every plugin sibling auto-configuration.
     */
    public static MetadataReaderFactory wrap(MetadataReaderFactory delegate, Map<String, SiblingOrder> orderingBySibling) {
        if (orderingBySibling.isEmpty()) {
            return delegate;
        }
        return new PluginOrderMetadataReaderFactory(delegate, () -> orderingBySibling, Set::of);
    }

    private static final class PluginOrderMetadataReaderPostProcessor
            implements BeanDefinitionRegistryPostProcessor, BeanPostProcessor {

        private final ConfigurableApplicationContext applicationContext;
        private volatile @Nullable Map<String, SiblingOrder> cachedOrder;

        PluginOrderMetadataReaderPostProcessor(ConfigurableApplicationContext applicationContext) {
            this.applicationContext = applicationContext;
        }

        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
            applicationContext.getBeanFactory().addBeanPostProcessor(this);
            if (!registry.containsBeanDefinition(SHARED_METADATA_READER_FACTORY_BEAN_NAME)) {
                RootBeanDefinition definition = new RootBeanDefinition(CachingMetadataReaderFactory.class,
                        () -> new CachingMetadataReaderFactory(applicationContext));
                registry.registerBeanDefinition(SHARED_METADATA_READER_FACTORY_BEAN_NAME, definition);
            }
        }

        @Override
        public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
            // no-op
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
            if (SHARED_METADATA_READER_FACTORY_BEAN_NAME.equals(beanName) && bean instanceof MetadataReaderFactory factory &&
                    !(bean instanceof PluginOrderMetadataReaderFactory)) {
                return new PluginOrderMetadataReaderFactory(factory, this::resolveOrder, this::resolveExcludedAutoConfigurations);
            }
            return bean;
        }

        private Set<String> resolveExcludedAutoConfigurations() {
            Environment environment = applicationContext.getEnvironment();
            return Binder.get(environment)
                    .bind(AUTO_CONFIGURE_EXCLUDE_PROPERTY, Bindable.setOf(String.class))
                    .orElseGet(Set::of);
        }

        private Map<String, SiblingOrder> resolveOrder() {
            Map<String, SiblingOrder> current = cachedOrder;
            if (current != null) {
                return current;
            }
            Map<String, SiblingOrder> computed = computeResolvedOrder();
            cachedOrder = computed;
            return computed;
        }

        private Map<String, SiblingOrder> computeResolvedOrder() {
            Object discovery = applicationContext.getBeanFactory().getSingleton(PluginDiscovery.BEAN_NAME);
            if (discovery instanceof PluginDiscovery pluginDiscovery) {
                List<PluginDefinition> ordered = new ArrayList<>();
                Set<String> seen = new LinkedHashSet<>();
                for (PluginInfo info : pluginDiscovery.getPluginsInTopologicalOrder()) {
                    PluginDefinition definition = info.getDefinition();
                    if (definition != null && seen.add(definition.getPluginName())) {
                        ordered.add(definition);
                    }
                }
                return ordered.isEmpty() ? Map.of() : computeOrderInSequence(ordered);
            }
            ClassLoader classLoader = applicationContext.getClassLoader();
            if (classLoader == null) {
                classLoader = GrailsPluginAutoConfigurationOrder.class.getClassLoader();
            }
            Collection<PluginDefinition> definitions = PluginUtils.scanPluginDescriptorResources(classLoader).values();
            return definitions.isEmpty() ? Map.of() : computeOrder(definitions);
        }
    }

    @FunctionalInterface
    private interface OrderSupplier {
        Map<String, SiblingOrder> get();
    }

    private static final class PluginOrderMetadataReaderFactory implements MetadataReaderFactory {

        private final MetadataReaderFactory delegate;
        private final OrderSupplier orderSupplier;
        private final Supplier<Set<String>> excludedSupplier;
        private volatile @Nullable Map<String, SiblingOrder> cachedEffectiveOrder;

        PluginOrderMetadataReaderFactory(
                MetadataReaderFactory delegate,
                OrderSupplier orderSupplier,
                Supplier<Set<String>> excludedSupplier) {
            this.delegate = delegate;
            this.orderSupplier = orderSupplier;
            this.excludedSupplier = excludedSupplier;
        }

        @Override
        public ResourceLoader getResourceLoader() {
            return delegate.getResourceLoader();
        }

        @Override
        public MetadataReader getMetadataReader(String className) throws IOException {
            return decorate(delegate.getMetadataReader(className));
        }

        @Override
        public MetadataReader getMetadataReader(Resource resource) throws IOException {
            return decorate(delegate.getMetadataReader(resource));
        }

        private MetadataReader decorate(MetadataReader reader) {
            SiblingOrder order = effectiveOrder().get(reader.getClassMetadata().getClassName());
            if (order == null) {
                return reader;
            }
            return new PluginOrderMetadataReader(reader, order);
        }

        private Map<String, SiblingOrder> effectiveOrder() {
            Map<String, SiblingOrder> current = cachedEffectiveOrder;
            if (current != null) {
                return current;
            }
            Map<String, SiblingOrder> resolved = applySafeTieBreakEdges(
                    delegate, orderSupplier.get(), excludedSupplier.get());
            cachedEffectiveOrder = resolved;
            return resolved;
        }

        /**
         * Preserves the Grails plugin-name tie-break between plugin auto-configurations that have no
         * explicit Grails ordering edge between them by adding minimal {@code @AutoConfigureAfter}
         * edges (never touching {@code @AutoConfigureOrder}, so unrelated Spring Boot auto-configurations
         * keep their relative priority). Skips any tie-break edge that would conflict with declared
         * Spring Boot {@code @AutoConfigureBefore}/{@code @AutoConfigureAfter}/{@code @AutoConfigureOrder}
         * metadata on the participating classes.
         */
        private static Map<String, SiblingOrder> applySafeTieBreakEdges(
                MetadataReaderFactory delegate,
                Map<String, SiblingOrder> baseOrder,
                Set<String> excludedAutoConfigurations) {
            if (baseOrder.size() <= 1) {
                return baseOrder;
            }
            List<String> siblings = new ArrayList<>(baseOrder.keySet());
            Map<String, Set<String>> forwardEdges = new HashMap<>();
            Map<String, Integer> declaredOrders = new HashMap<>();

            for (Map.Entry<String, SiblingOrder> entry : baseOrder.entrySet()) {
                String sibling = entry.getKey();
                for (String beforeSibling : entry.getValue().after()) {
                    addEdge(forwardEdges, beforeSibling, sibling);
                }
                for (String afterSibling : entry.getValue().before()) {
                    addEdge(forwardEdges, sibling, afterSibling);
                }
            }

            Deque<String> queue = new ArrayDeque<>(siblings);
            Set<String> inspected = new HashSet<>(siblings);
            ResourceLoader resourceLoader = delegate.getResourceLoader();
            ClassLoader classLoader = resourceLoader != null ? resourceLoader.getClassLoader() : null;
            if (classLoader != null) {
                for (String candidate : ImportCandidates.load(AutoConfiguration.class, classLoader)) {
                    if (!excludedAutoConfigurations.contains(candidate) && inspected.add(candidate)) {
                        queue.add(candidate);
                    }
                }
            }
            while (!queue.isEmpty()) {
                String className = queue.poll();
                if (!baseOrder.containsKey(className) && excludedAutoConfigurations.contains(className)) {
                    continue;
                }
                MetadataReader reader;
                try {
                    reader = delegate.getMetadataReader(className);
                }
                catch (IOException ignored) {
                    continue;
                }
                AnnotationMetadata metadata = reader.getAnnotationMetadata();
                if (baseOrder.containsKey(className)) {
                    declaredOrders.put(className, readAutoConfigureOrder(metadata));
                }
                for (String target : readAfterTargets(metadata)) {
                    if (!excludedAutoConfigurations.contains(target)) {
                        addEdge(forwardEdges, target, className);
                        if (inspected.add(target)) {
                            queue.add(target);
                        }
                    }
                }
                for (String target : readBeforeTargets(metadata)) {
                    if (!excludedAutoConfigurations.contains(target)) {
                        addEdge(forwardEdges, className, target);
                        if (inspected.add(target)) {
                            queue.add(target);
                        }
                    }
                }
            }

            Map<String, Set<String>> effectiveAfter = new LinkedHashMap<>();
            for (String sibling : siblings) {
                effectiveAfter.put(sibling, new LinkedHashSet<>(baseOrder.get(sibling).after()));
            }

            for (int i = 1; i < siblings.size(); i++) {
                String later = siblings.get(i);
                int laterOrder = declaredOrders.getOrDefault(later, AutoConfigureOrder.DEFAULT_ORDER);
                for (int j = i - 1; j >= 0; j--) {
                    String earlier = siblings.get(j);
                    if (canReach(forwardEdges, earlier, later)) {
                        continue;
                    }
                    int earlierOrder = declaredOrders.getOrDefault(earlier, AutoConfigureOrder.DEFAULT_ORDER);
                    if (earlierOrder > laterOrder) {
                        continue;
                    }
                    if (canReach(forwardEdges, later, earlier)) {
                        continue;
                    }
                    effectiveAfter.get(later).add(earlier);
                    addEdge(forwardEdges, earlier, later);
                }
            }

            Map<String, SiblingOrder> result = new LinkedHashMap<>();
            for (String sibling : siblings) {
                result.put(sibling, new SiblingOrder(
                        Collections.unmodifiableSet(effectiveAfter.get(sibling)),
                        baseOrder.get(sibling).before()));
            }
            return Collections.unmodifiableMap(result);
        }

        private static void addEdge(Map<String, Set<String>> graph, String from, String to) {
            if (!from.equals(to)) {
                graph.computeIfAbsent(from, ignored -> new HashSet<>()).add(to);
            }
        }

        private static boolean canReach(Map<String, Set<String>> graph, String source, String target) {
            if (source.equals(target)) {
                return true;
            }
            Set<String> visited = new HashSet<>();
            Deque<String> queue = new ArrayDeque<>();
            visited.add(source);
            queue.add(source);
            while (!queue.isEmpty()) {
                String current = queue.poll();
                for (String next : graph.getOrDefault(current, Set.of())) {
                    if (target.equals(next)) {
                        return true;
                    }
                    if (visited.add(next)) {
                        queue.add(next);
                    }
                }
            }
            return false;
        }

        private static int readAutoConfigureOrder(AnnotationMetadata metadata) {
            Map<String, Object> attrs = metadata.getAnnotationAttributes(AUTO_CONFIGURE_ORDER, false);
            if (attrs != null && attrs.get("value") instanceof Integer value) {
                return value;
            }
            return AutoConfigureOrder.DEFAULT_ORDER;
        }

        private static Set<String> readAfterTargets(AnnotationMetadata metadata) {
            Set<String> targets = new LinkedHashSet<>();
            collectStringArrayAttributes(metadata.getAnnotationAttributes(AUTO_CONFIGURE_AFTER, true), targets, "value", "name");
            collectStringArrayAttributes(metadata.getAnnotationAttributes(AUTO_CONFIGURATION, true), targets, "after", "afterName");
            return targets;
        }

        private static Set<String> readBeforeTargets(AnnotationMetadata metadata) {
            Set<String> targets = new LinkedHashSet<>();
            collectStringArrayAttributes(metadata.getAnnotationAttributes(AUTO_CONFIGURE_BEFORE, true), targets, "value", "name");
            collectStringArrayAttributes(metadata.getAnnotationAttributes(AUTO_CONFIGURATION, true), targets, "before", "beforeName");
            return targets;
        }

        private static void collectStringArrayAttributes(
                @Nullable Map<String, Object> attrs,
                Set<String> targets,
                String... keys) {
            if (attrs == null) {
                return;
            }
            for (String key : keys) {
                Object value = attrs.get(key);
                if (value instanceof String[] array) {
                    for (String item : array) {
                        if (item != null && !item.isBlank()) {
                            targets.add(item);
                        }
                    }
                }
            }
        }
    }

    private static final class PluginOrderMetadataReader implements MetadataReader {

        private final MetadataReader delegate;
        private final AnnotationMetadata annotationMetadata;

        PluginOrderMetadataReader(MetadataReader delegate, SiblingOrder order) {
            this.delegate = delegate;
            this.annotationMetadata = new PluginOrderAnnotationMetadata(delegate.getAnnotationMetadata(), order);
        }

        @Override
        public Resource getResource() {
            return delegate.getResource();
        }

        @Override
        public ClassMetadata getClassMetadata() {
            return delegate.getClassMetadata();
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return annotationMetadata;
        }
    }

    private static final class PluginOrderAnnotationMetadata implements AnnotationMetadata {

        private final AnnotationMetadata delegate;
        private final SiblingOrder order;

        PluginOrderAnnotationMetadata(AnnotationMetadata delegate, SiblingOrder order) {
            this.delegate = delegate;
            this.order = order;
        }

        @Override
        public @Nullable Map<String, Object> getAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            Map<String, Object> attrs = delegate.getAnnotationAttributes(annotationName, classValuesAsString);
            if (AUTO_CONFIGURE_AFTER.equals(annotationName) && !order.after().isEmpty()) {
                return mergeNames(attrs, order.after(), classValuesAsString);
            }
            if (AUTO_CONFIGURE_BEFORE.equals(annotationName) && !order.before().isEmpty()) {
                return mergeNames(attrs, order.before(), classValuesAsString);
            }
            return attrs;
        }

        @Override
        public @Nullable Map<String, Object> getAnnotationAttributes(String annotationName) {
            return getAnnotationAttributes(annotationName, false);
        }

        @Override
        public MergedAnnotations getAnnotations() {
            List<MergedAnnotation<?>> merged = new ArrayList<>();
            delegate.getAnnotations().stream()
                    .filter(MergedAnnotation::isDirectlyPresent)
                    .filter(ann -> !shouldReplaceAnnotation(ann.getType().getName()))
                    .forEach(merged::add);
            if (!order.after().isEmpty()) {
                Map<String, Object> afterAttrs = mergeNames(
                        delegate.getAnnotationAttributes(AUTO_CONFIGURE_AFTER, false), order.after(), false);
                merged.add(MergedAnnotation.of(AutoConfigureAfter.class, afterAttrs));
            }
            if (!order.before().isEmpty()) {
                Map<String, Object> beforeAttrs = mergeNames(
                        delegate.getAnnotationAttributes(AUTO_CONFIGURE_BEFORE, false), order.before(), false);
                merged.add(MergedAnnotation.of(AutoConfigureBefore.class, beforeAttrs));
            }
            return MergedAnnotations.of(merged);
        }

        private boolean shouldReplaceAnnotation(String annotationName) {
            return (AUTO_CONFIGURE_AFTER.equals(annotationName) && !order.after().isEmpty()) ||
                    (AUTO_CONFIGURE_BEFORE.equals(annotationName) && !order.before().isEmpty());
        }

        private static Map<String, Object> mergeNames(@Nullable Map<String, Object> existing, Set<String> extraNames,
                boolean classValuesAsString) {
            Map<String, Object> merged = existing != null ? new LinkedHashMap<>(existing) : new LinkedHashMap<>();
            merged.putIfAbsent("value", classValuesAsString ? new String[0] : new Class<?>[0]);
            Set<String> names = new LinkedHashSet<>();
            Object currentNames = merged.get("name");
            if (currentNames instanceof String[] array) {
                Collections.addAll(names, array);
            }
            names.addAll(extraNames);
            merged.put("name", names.toArray(String[]::new));
            return merged;
        }

        @Override
        public Set<String> getAnnotationTypes() {
            Set<String> types = new LinkedHashSet<>(delegate.getAnnotationTypes());
            if (!order.after().isEmpty()) {
                types.add(AUTO_CONFIGURE_AFTER);
            }
            if (!order.before().isEmpty()) {
                types.add(AUTO_CONFIGURE_BEFORE);
            }
            return Collections.unmodifiableSet(types);
        }

        @Override
        public Set<String> getMetaAnnotationTypes(String annotationName) {
            return delegate.getMetaAnnotationTypes(annotationName);
        }

        @Override
        public boolean hasAnnotation(String annotationName) {
            if (shouldReplaceAnnotation(annotationName)) {
                return true;
            }
            return delegate.hasAnnotation(annotationName);
        }

        @Override
        public boolean hasMetaAnnotation(String metaAnnotationName) {
            return delegate.hasMetaAnnotation(metaAnnotationName);
        }

        @Override
        public boolean isAnnotated(String annotationName) {
            if (shouldReplaceAnnotation(annotationName)) {
                return true;
            }
            return delegate.isAnnotated(annotationName);
        }

        @Override
        public @Nullable MultiValueMap<String, Object> getAllAnnotationAttributes(String annotationName, boolean classValuesAsString) {
            if (shouldReplaceAnnotation(annotationName)) {
                Map<String, Object> attrs = getAnnotationAttributes(annotationName, classValuesAsString);
                if (attrs != null) {
                    MultiValueMap<String, Object> map = new LinkedMultiValueMap<>();
                    attrs.forEach(map::add);
                    return map;
                }
            }
            return delegate.getAllAnnotationAttributes(annotationName, classValuesAsString);
        }

        @Override
        public boolean hasAnnotatedMethods(String annotationName) {
            return delegate.hasAnnotatedMethods(annotationName);
        }

        @Override
        public Set<MethodMetadata> getAnnotatedMethods(String annotationName) {
            return delegate.getAnnotatedMethods(annotationName);
        }

        @Override
        public Set<MethodMetadata> getDeclaredMethods() {
            return delegate.getDeclaredMethods();
        }

        @Override
        public String getClassName() {
            return delegate.getClassName();
        }

        @Override
        public boolean isInterface() {
            return delegate.isInterface();
        }

        @Override
        public boolean isAnnotation() {
            return delegate.isAnnotation();
        }

        @Override
        public boolean isAbstract() {
            return delegate.isAbstract();
        }

        @Override
        public boolean isConcrete() {
            return delegate.isConcrete();
        }

        @Override
        public boolean isFinal() {
            return delegate.isFinal();
        }

        @Override
        public boolean isIndependent() {
            return delegate.isIndependent();
        }

        @Override
        public @Nullable String getEnclosingClassName() {
            return delegate.getEnclosingClassName();
        }

        @Override
        public @Nullable String getSuperClassName() {
            return delegate.getSuperClassName();
        }

        @Override
        public String[] getInterfaceNames() {
            return delegate.getInterfaceNames();
        }

        @Override
        public String[] getMemberClassNames() {
            return delegate.getMemberClassNames();
        }
    }
}
