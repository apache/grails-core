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
package grails.plugins;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.jspecify.annotations.Nullable;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.util.ClassUtils;

import grails.plugins.metadata.PluginDefinition;
import org.grails.plugins.DefaultGrailsPlugin;

/**
 * Utility for ordering Spring extension-point beans (such as {@link ObjectProvider} collections
 * contributed by multiple plugins and the application) according to Grails plugin topological load
 * order.
 *
 * <p>Extensions contributed by plugins appear in the plugins' topological order (earliest plugin first),
 * with ties broken by Spring's {@link AnnotationAwareOrderComparator} ({@code @Order} / {@code Ordered}).
 * Extensions contributed by the application itself (not owned by any plugin) appear <em>after</em> all
 * plugin extensions in {@link #ordered(Collection, GrailsPluginManager)}, or <em>first</em> in
 * {@link #reversed(Collection, GrailsPluginManager)} so application overrides win.</p>
 *
 * @since 10.0
 */
public final class PluginExtensionPoints {

    private PluginExtensionPoints() {
    }

    /**
     * Returns all available beans from {@code provider} ordered by owning plugin topological order
     * (earliest plugin first, application beans last).
     */
    public static <T> List<T> ordered(ObjectProvider<T> provider, @Nullable GrailsPluginManager pluginManager) {
        List<T> items = new ArrayList<>();
        provider.orderedStream().forEach(items::add);
        return ordered(items, pluginManager);
    }

    /**
     * Returns {@code extensions} ordered by owning plugin topological order (earliest plugin first,
     * application beans last).
     */
    public static <T> List<T> ordered(Collection<? extends T> extensions, @Nullable GrailsPluginManager pluginManager) {
        if (extensions == null || extensions.isEmpty()) {
            return List.of();
        }
        List<T> sorted = new ArrayList<>(extensions);
        if (pluginManager == null) {
            AnnotationAwareOrderComparator.sort(sorted);
            return Collections.unmodifiableList(sorted);
        }
        List<GrailsPlugin> allPlugins = pluginManager.getPlugins();
        sorted.sort(Comparator
                .comparingInt((T item) -> resolvePluginRank(item, pluginManager, allPlugins))
                .thenComparing(AnnotationAwareOrderComparator.INSTANCE));
        return Collections.unmodifiableList(sorted);
    }

    /**
     * Returns all available beans from {@code provider} in reverse plugin topological order
     * (application beans first, then latest plugin to earliest plugin) for override/fallback chains.
     */
    public static <T> List<T> reversed(ObjectProvider<T> provider, @Nullable GrailsPluginManager pluginManager) {
        List<T> forward = new ArrayList<>(ordered(provider, pluginManager));
        Collections.reverse(forward);
        return Collections.unmodifiableList(forward);
    }

    /**
     * Returns {@code extensions} in reverse plugin topological order (application beans first,
     * then latest plugin to earliest plugin) for override/fallback chains.
     */
    public static <T> List<T> reversed(Collection<? extends T> extensions, @Nullable GrailsPluginManager pluginManager) {
        List<T> forward = new ArrayList<>(ordered(extensions, pluginManager));
        Collections.reverse(forward);
        return Collections.unmodifiableList(forward);
    }

    private static int resolvePluginRank(Object extension, GrailsPluginManager pluginManager, List<GrailsPlugin> allPlugins) {
        if (extension == null) {
            return Integer.MAX_VALUE;
        }
        Class<?> userClass = ClassUtils.getUserClass(extension);
        // 1. Direct artefact ownership lookup
        GrailsPlugin owner = pluginManager.getPluginForClass(userClass);
        if (owner != null) {
            int order = pluginManager.getPluginOrder(owner.getName());
            if (order >= 0) {
                return order;
            }
        }
        // 2. Match by declared basePackages or plugin class package (most specific package wins)
        String className = userClass.getName();
        int bestLength = -1;
        int bestRank = Integer.MAX_VALUE;
        for (int i = 0; i < allPlugins.size(); i++) {
            GrailsPlugin plugin = allPlugins.get(i);
            List<String> candidatePackages = candidatePackagesFor(plugin);
            for (String pkg : candidatePackages) {
                if (matchesPackage(className, pkg) && pkg.length() > bestLength) {
                    bestLength = pkg.length();
                    bestRank = i;
                }
            }
        }
        return bestRank;
    }

    private static List<String> candidatePackagesFor(GrailsPlugin plugin) {
        List<String> packages = new ArrayList<>();
        if (plugin instanceof DefaultGrailsPlugin defaultPlugin) {
            PluginDefinition def = defaultPlugin.getDefinition();
            if (def != null && !def.getBasePackages().isEmpty()) {
                packages.addAll(def.getBasePackages());
                return packages;
            }
        }
        Package pluginPkg = plugin.getPluginClass().getPackage();
        if (pluginPkg != null && !pluginPkg.getName().isEmpty()) {
            packages.add(pluginPkg.getName());
        }
        return packages;
    }

    private static boolean matchesPackage(String className, String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        return className.startsWith(packageName + ".") || className.equals(packageName);
    }
}
